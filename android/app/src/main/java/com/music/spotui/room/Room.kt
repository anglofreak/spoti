/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Room lifecycle adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/ListenTogetherManager.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt), and aligned with desktop/src/room/room.ts.
 */

package com.music.spotui.room

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Lifecycle stage of a room session. */
enum class RoomStage {
    IDLE,
    OPENING,
    ASKING,
    IN_ROOM,
}

/** Hooks connecting [Room] to host/guest playback controllers. */
interface RoomHooks {
    fun onPlaybackBroadcast(action: String)
    fun onRoleOrStateEntered()
    fun onSuggestionReceived(suggestion: RoomSuggestion)
    fun onGuestActionReceived(action: GuestActionPayload)
    fun onSuggestionRejected(track: TrackInfo?)
    fun readGuestPlaybackPosition(): Pair<String, Long>?
    fun onRoomEnded(code: String)

    /** The host shares another file, or none any more. */
    fun onSoundsChanged() {}
}

/**
 * Pure state machine for one Listen together room: creates, joins, resumes, and leaves rooms,
 * manages participants, open-door auto-approvals, suggestions, guest actions, and reconnects.
 * Independent of Android playback or UI so lifecycle tests run directly on JVM.
 */
class Room(
    val address: String,
    private val scope: CoroutineScope,
    private val hooks: RoomHooks,
    private val storage: RoomStorage,
    private val transportFactory: () -> RoomTransport = { OkHttpRoomTransport() },
    private val clientVersion: String = "spotishit",
    private val guestOnly: Boolean = false,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val random: () -> Double = { Math.random() },
) {
    private val _stage = MutableStateFlow(RoomStage.IDLE)
    val stage: StateFlow<RoomStage> = _stage.asStateFlow()

    private val _state = MutableStateFlow<RoomState?>(null)
    val state: StateFlow<RoomState?> = _state.asStateFlow()

    private val _knocks = MutableStateFlow<List<RoomJoinRequest>>(emptyList())
    val knocks: StateFlow<List<RoomJoinRequest>> = _knocks.asStateFlow()

    private val _lostAtMs = MutableStateFlow(0L)
    val lostAtMs: StateFlow<Long> = _lostAtMs.asStateFlow()

    /** True only after 1 s without approval while waiting to join (per shared.md). */
    private val _waitingForApproval = MutableStateFlow(false)
    val waitingForApproval: StateFlow<Boolean> = _waitingForApproval.asStateFlow()

    private val _events = MutableSharedFlow<RoomEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<RoomEvent> = _events.asSharedFlow()

    @Volatile
    var myUserId: String = ""
        private set

    @Volatile
    var myName: String = ""
        private set

    @Volatile
    var lastServerDriftMs: Long? = null
        private set

    private var link: RoomLink? = null
    private var sessionToken: String = ""
    private var pendingJoinCode: String = ""
    private var myPicture: String? = null
    private var lastPlaybackChangeAtMs: Long = 0L
    private var hostSequence: Long = 0L
    private val revisionFilter = PlaybackRevisionFilter()
    private val seenSuggestions = HashSet<String>()
    private var unsentSettings: RoomSettings? = null
    private var turn: Long = 0L
    private var keepAliveExpiryJob: Job? = null
    private var waitingBannerJob: Job? = null
    private val autoApproveMutex = Mutex()
    private var rateLimitJob: Job? = null
    private var syncRetryJob: Job? = null

    val isHost: Boolean
        get() {
            val s = _state.value ?: return false
            return myUserId.isNotEmpty() && s.hostId == myUserId
        }

    /** True while someone leads temporarily for the absent owner. */
    val isTemporaryHost: Boolean
        get() {
            val s = _state.value ?: return false
            return !s.ownerId.isNullOrEmpty()
        }

    val role: RoomRole
        get() = when {
            _stage.value != RoomStage.IN_ROOM -> RoomRole.NONE
            isHost -> RoomRole.HOST
            else -> RoomRole.GUEST
        }

    val hostUser: UserInfo?
        get() {
            val s = _state.value ?: return null
            return s.users.firstOrNull { it.userId == s.hostId }
        }

    val clock: RoomClock?
        get() = link?.clock

    val isConnected: Boolean
        get() = link?.isOpen == true

    /** Where the room's song is now, by the clock of the server. */
    fun livePositionMs(state: RoomState? = _state.value): Long {
        if (state == null) return 0L
        return clock?.positionAt(
            position = state.position,
            effectiveAtServerTime = state.lastUpdate,
            isPlaying = state.isPlaying,
            duration = state.currentTrack?.duration,
        ) ?: state.position
    }

    fun supports(feature: String): Boolean = link?.features?.contains(feature) == true

    /** Starts a new room as host. Returns "" on success or a server/local error code. */
    suspend fun create(name: String, openDoor: Boolean = storage.openDoorDefault, picture: String? = null): String {
        val mine = ++turn
        val clean = RoomRules.cleanName(name)
        if (clean.isEmpty()) return "invalid_username"
        myName = clean
        _stage.value = RoomStage.OPENING
        var why = openLink()
        if (why.isEmpty() && mine == turn) {
            val answer = sendEnter(MessageTypes.CREATE_ROOM, CreateRoomPayload(clean, RoomRules.pictureOf(picture)))
            why = RoomLink.errorCodeOf(answer)
            if (why.isEmpty() && mine == turn && answer.payload is RoomCreatedPayload) {
                val created = answer.payload
                val code = RoomRules.cleanText(created.roomCode)
                val uid = RoomRules.cleanText(created.userId)
                val token = RoomRules.cleanText(created.sessionToken)
                if (code.isEmpty() || !RoomRules.isValidId(uid) || token.isEmpty()) {
                    why = "failed"
                } else {
                    myUserId = uid
                    val opens = openDoor && supports(ProtocolFeatures.ROOM_SETTINGS)
                    val initialSettings = RoomSettings(guestsControl = false, openDoor = opens)
                    val initial = RoomState(
                        roomCode = code,
                        hostId = uid,
                        users = listOf(UserInfo(uid, clean, isHost = true, isConnected = true, picture = RoomRules.pictureOf(picture))),
                        settings = initialSettings,
                    )
                    if (opens) unsentSettings = initialSettings
                    enterRoom(initial, token)
                }
            } else if (why.isEmpty()) {
                why = "failed"
            }
        }
        if (mine != turn) return "given_up"
        if (why.isNotEmpty()) clearRoom(forgetSeat = true, closeLink = true)
        return why
    }

    /** Whose room [code] leads to, or the code of an error. */
    suspend fun preview(code: String): Pair<RoomPreviewPayload?, String> {
        val normalized = RoomRules.normalizeRoomCode(code) ?: return null to "invalid_room_code"
        try {
            val why = openLink()
            if (why.isNotEmpty()) return null to why
            if (!supports(ProtocolFeatures.ROOM_PREVIEW)) return null to ""
            val answer = askActive(MessageTypes.PREVIEW_ROOM, PreviewRoomPayload(normalized))
            val found = answer.payload as? RoomPreviewPayload ?: return null to RoomLink.errorCodeOf(answer).ifEmpty { "failed" }
            return found.copy(hostName = RoomRules.cleanName(found.hostName), hostPicture = RoomRules.pictureOf(found.hostPicture)) to ""
        } finally {
            clearRoom(forgetSeat = false, closeLink = true)
        }
    }

    /** Sends a join request for [code]. Returns "" once accepted or waiting, or an error code. */
    suspend fun join(code: String, name: String, picture: String? = null): String {
        val mine = ++turn
        val normalized = RoomRules.normalizeRoomCode(code) ?: return "invalid_room_code"
        val clean = RoomRules.cleanName(name)
        if (clean.isEmpty()) return "invalid_username"
        myName = clean
        myPicture = RoomRules.pictureOf(picture)
        _stage.value = RoomStage.OPENING
        val openErr = openLink()
        val why = if (openErr.isNotEmpty()) {
            openErr
        } else if (mine == turn) {
            sendKnock(normalized)
        } else {
            "given_up"
        }
        if (mine != turn) return "given_up"
        if (why.isNotEmpty()) clearRoom(forgetSeat = true, closeLink = true)
        return why
    }

    /** Resumes a previously saved seat (e.g. after process restart). Returns "" on success or an error code. */
    suspend fun resume(seat: SavedRoomSeat): String {
        val mine = ++turn
        sessionToken = seat.sessionToken
        _stage.value = RoomStage.OPENING
        val openErr = openLink()
        val why = if (openErr.isNotEmpty()) {
            openErr
        } else if (mine == turn) {
            sendReconnect()
        } else {
            "given_up"
        }
        if (mine != turn) return "given_up"
        if (why.isEmpty()) return ""
        val forget = why.startsWith("session_") || why.startsWith("missing_session") ||
            why.startsWith("client_") || why.startsWith("blocked_")
        clearRoom(forgetSeat = forget, closeLink = true)
        return why
    }

    /** Leaves the room (or withdraws a pending join). With [endForAll], ends the room for everyone. */
    suspend fun leave(endForAll: Boolean = false) {
        val activeLink = link
        val sendEnd = endForAll && supports(ProtocolFeatures.END_ROOM) && isHost && !isTemporaryHost
        turn++
        clearRoom(forgetSeat = true, closeLink = false)
        if (activeLink != null) {
            activeLink.ask(MessageTypes.LEAVE_ROOM, LeaveRoomPayload(endForAll = sendEnd))
            activeLink.close()
        }
    }

    /** Releases the socket while keeping the seat persisted (simulates process end). */
    fun disconnectKeepingSeat() {
        clearRoom(forgetSeat = false, closeLink = true)
    }

    /** Triggers an immediate reconnect or clock refresh when connectivity returns. */
    fun hurry() {
        link?.checkNow()
    }

    // ---- Host moderation and settings ----

    /** Accepts a pending guest. Returns "" on success or an error code (e.g. "room_full"). */
    suspend fun approveJoin(userId: String): String {
        val answer = askActive(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId))
        val why = RoomLink.errorCodeOf(answer)
        if (why == "room_full") {
            _events.tryEmit(RoomEvent.HostRoomFull)
        } else if (why != "not_connected" && why != "no_answer") {
            removeKnock(userId)
        }
        return why
    }

    /** Declines a pending guest. */
    fun rejectJoin(userId: String) {
        removeKnock(userId)
        scope.launch { askActive(MessageTypes.REJECT_JOIN, RejectJoinPayload(userId)) }
    }

    /** Removes a guest from the room. */
    fun kickUser(userId: String) {
        scope.launch { askActive(MessageTypes.KICK_USER, KickUserPayload(userId)) }
    }

    /** Transfers permanent host role to another participant. */
    fun transferHost(newHostId: String) {
        scope.launch { askActive(MessageTypes.TRANSFER_HOST, TransferHostPayload(newHostId)) }
    }

    /** Updates host room settings (`guests_control` and/or `open_door`). */
    fun updateSettings(guestsControl: Boolean? = null, openDoor: Boolean? = null) {
        val current = unsentSettings ?: _state.value?.settings ?: RoomSettings()
        val next = RoomSettings(
            guestsControl = guestsControl ?: current.guestsControl,
            openDoor = openDoor ?: current.openDoor,
        )
        unsentSettings = next
        // Reflect locally so the UI toggle does not jump while the request is in flight.
        _state.value?.let { s ->
            _state.value = s.copy(settings = next)
        }
        if (next.openDoor) admitAllPending()
        scope.launch { flushUnsentSettings() }
    }

    // ---- Playback actions, suggestions, guest controls ----

    /** Sends a host playback_action with monotonically increasing host_sequence. */
    suspend fun sendHostPlaybackAction(builder: (hostSequence: Long) -> PlaybackActionPayload): String {
        if (!isHost) return "not_host"
        val seq = ++hostSequence
        val payload = builder(seq)
        val answer = askActive(MessageTypes.PLAYBACK_ACTION, payload)
        return RoomLink.errorCodeOf(answer)
    }

    /** Suggests a track as a guest, retrying transient rate limits cleanly. */
    suspend fun suggestTrack(track: TrackInfo): String {
        val cleanTrack = track.copy(suggestedBy = null, addedBy = null)
        for (attempt in 0 until 30) {
            val answer = askActive(MessageTypes.SUGGEST_TRACK, SuggestTrackPayload(cleanTrack))
            val why = RoomLink.errorCodeOf(answer)
            if (why != "rate_limited" && why != "too_many_suggestions" && why != "suggestions_full") {
                return why
            }
            val waitMs = maxOf(1_000L, RoomLink.retryAfterOf(answer))
            delay(waitMs)
            if (_stage.value != RoomStage.IN_ROOM) return "not_connected"
        }
        return "rate_limited"
    }

    fun approveSuggestion(suggestionId: String, placed: Boolean = true) {
        scope.launch {
            askActive(MessageTypes.APPROVE_SUGGESTION, ApproveSuggestionPayload(suggestionId, placed))
        }
    }

    fun rejectSuggestion(suggestionId: String) {
        scope.launch {
            askActive(MessageTypes.REJECT_SUGGESTION, RejectSuggestionPayload(suggestionId))
        }
    }

    /** Sends a guest_action to the host (play/pause/seek/next/previous/move/remove). */
    suspend fun sendGuestAction(
        action: String,
        trackId: String? = null,
        position: Long = 0L,
        beforeId: String? = null,
    ): String {
        val answer = askActive(
            MessageTypes.GUEST_ACTION,
            GuestActionPayload(
                action = action,
                trackId = trackId,
                position = position.coerceAtLeast(0L),
                beforeId = beforeId,
            ),
        )
        return RoomLink.errorCodeOf(answer)
    }

    /** Tells which file the host plays for [trackId]; a [size] of 0 says that it is not shared. Returns what its pieces need. */
    suspend fun offerSound(trackId: String, size: Long, mime: String): SoundOfferedPayload? =
        askActive(MessageTypes.OFFER_SOUND, OfferSoundPayload(trackId, size, mime)).payload as? SoundOfferedPayload

    /** Requests full room sync from the server (respecting 5-second rate limit). */
    fun requestSync() {
        scope.launch {
            val answer = askActive(MessageTypes.REQUEST_SYNC, null)
            val waitMs = RoomLink.retryAfterOf(answer)
            if (waitMs > 0L) {
                syncRetryJob?.cancel()
                syncRetryJob = scope.launch {
                    delay(waitMs)
                    if (_stage.value == RoomStage.IN_ROOM && !isHost) requestSync()
                }
            }
        }
    }

    // ---- Internal connection & message handling ----

    private suspend fun openLink(): String {
        val existing = link
        if (existing != null && existing.isOpen) return ""
        existing?.close()
        val created = RoomLink(
            address = address,
            scope = scope,
            callbacks = object : RoomLinkCallbacks {
                override fun onMessage(message: RoomMessage) = handleMessage(message)
                override fun onLost() = handleConnectionLost()
                override suspend fun onReconnected(): Boolean = handleReconnectedSocket()
                override fun onFatalClose(code: String) = endRoom(code)
                override fun onMissedFrame() {
                    if (_stage.value == RoomStage.IN_ROOM && !isHost) requestSync()
                }

                override fun buildPingExtras(): PingExtras = makePingExtras()
                override fun onPong(pong: PongPayload) = handlePong(pong)
            },
            transportFactory = transportFactory,
            clientVersion = clientVersion,
            guestOnly = guestOnly,
            nowMs = nowMs,
            random = random,
        )
        link = created
        val why = created.connect()
        return if (link === created) why else "given_up"
    }

    private suspend fun sendEnter(msgType: String, payload: Any): RoomMessage {
        val currentLink = link ?: return RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
        for (attempt in 1..ENTER_RETRIES) {
            val answer = currentLink.ask(msgType, payload)
            val why = RoomLink.errorCodeOf(answer)
            val alreadyIn = why == "already_in_room" || why == "already_pending"
            val retryWait = if (why == "too_many_pending" || why == "host_busy" || why == "rate_limited") {
                RoomLink.retryAfterOf(answer)
            } else {
                0L
            }
            if (attempt >= ENTER_RETRIES || (!alreadyIn && retryWait !in 1L..10_000L) || link !== currentLink) {
                return answer
            }
            if (alreadyIn) {
                currentLink.ask(MessageTypes.LEAVE_ROOM, LeaveRoomPayload(false))
            } else {
                delay(retryWait)
            }
        }
        return RoomMessage(MessageTypes.ERROR, ErrorPayload("failed", ""))
    }

    private suspend fun sendKnock(code: String): String {
        val answer = sendEnter(MessageTypes.JOIN_ROOM, JoinRoomPayload(code, myName, myPicture))
        val why = RoomLink.errorCodeOf(answer)
        if (why.isNotEmpty() || _stage.value != RoomStage.OPENING) return why
        pendingJoinCode = code
        link?.keepAlive = true
        _stage.value = RoomStage.ASKING
        _waitingForApproval.value = false
        waitingBannerJob?.cancel()
        waitingBannerJob = scope.launch {
            delay(RoomRules.WAITING_ACCEPT_BANNER_DELAY_MS)
            if (_stage.value == RoomStage.ASKING) {
                _waitingForApproval.value = true
            }
        }
        return ""
    }

    private suspend fun sendReconnect(): String {
        val currentLink = link ?: return "not_connected"
        val answer = currentLink.ask(MessageTypes.RECONNECT, ReconnectPayload(sessionToken))
        if (answer.type != MessageTypes.RECONNECTED || answer.payload !is ReconnectedPayload) {
            return RoomLink.errorCodeOf(answer).ifEmpty { "failed" }
        }
        val rec = answer.payload
        val cleanState = RoomRules.sanitizeRoomState(rec.state) ?: return "failed"
        if (!RoomRules.isValidId(rec.userId) || cleanState.roomCode != RoomRules.cleanText(rec.roomCode)) {
            return "failed"
        }
        myUserId = rec.userId
        enterRoom(cleanState, sessionToken)
        return ""
    }

    private fun enterRoom(state: RoomState, token: String) {
        sessionToken = token
        pendingJoinCode = ""
        hostSequence = 0L
        lastPlaybackChangeAtMs = 0L
        revisionFilter.reset(state.revision)
        waitingBannerJob?.cancel()
        _waitingForApproval.value = false
        link?.keepAlive = true
        state.users.firstOrNull { it.userId == myUserId }?.username?.takeIf { it.isNotEmpty() }?.let {
            myName = it
        }
        _state.value = state
        persistSeat(state)
        _lostAtMs.value = 0L
        keepAliveExpiryJob?.cancel()
        _stage.value = RoomStage.IN_ROOM
        if (isHost && !isTemporaryHost) {
            scope.launch { flushUnsentSettings() }
        }
        hooks.onRoleOrStateEntered()
    }

    private fun persistSeat(state: RoomState) {
        if (sessionToken.isEmpty() || state.roomCode.isEmpty()) return
        val hostName = state.owner?.username.orEmpty()
        storage.savedSeat = SavedRoomSeat(
            roomCode = state.roomCode,
            userId = myUserId,
            sessionToken = sessionToken,
            isHost = state.hostId == myUserId,
            hostName = hostName,
            savedAtMs = wallClockMs(),
        )
    }

    private fun clearRoom(forgetSeat: Boolean, closeLink: Boolean) {
        turn++
        val active = link
        link = null
        active?.keepAlive = false
        if (closeLink) active?.close()
        keepAliveExpiryJob?.cancel()
        keepAliveExpiryJob = null
        waitingBannerJob?.cancel()
        waitingBannerJob = null
        rateLimitJob?.cancel()
        rateLimitJob = null
        syncRetryJob?.cancel()
        syncRetryJob = null
        if (forgetSeat) storage.savedSeat = null
        sessionToken = ""
        myUserId = ""
        pendingJoinCode = ""
        lastServerDriftMs = null
        unsentSettings = null
        seenSuggestions.clear()
        _knocks.value = emptyList()
        _lostAtMs.value = 0L
        _waitingForApproval.value = false
        _state.value = null
        _stage.value = RoomStage.IDLE
    }

    private fun endRoom(code: String) {
        if (_stage.value == RoomStage.IDLE) return
        clearRoom(forgetSeat = true, closeLink = true)
        _events.tryEmit(RoomEvent.Ended(code))
        hooks.onRoomEnded(code)
    }

    private fun handleConnectionLost() {
        if (_stage.value != RoomStage.IN_ROOM) return
        val now = nowMs().coerceAtLeast(1L)
        _lostAtMs.value = now
        keepAliveExpiryJob?.cancel()
        keepAliveExpiryJob = scope.launch {
            delay(RoomRules.ROOM_KEEP_ALIVE_MS)
            if (_stage.value == RoomStage.IN_ROOM && _lostAtMs.value != 0L) {
                endRoom("lost")
            }
        }
    }

    private suspend fun handleReconnectedSocket(): Boolean {
        if (_stage.value == RoomStage.ASKING) {
            val why = sendKnock(pendingJoinCode)
            if (why.isEmpty()) return true
            if (why == "no_answer" || why == "not_connected" || why == "rate_limited") return false
            endRoom(why)
            return true
        }
        val why = sendReconnect()
        if (why == "session_not_found" || why == "session_expired" || why == "missing_session_token") {
            endRoom("closed")
            return true
        }
        return why.isEmpty()
    }

    private fun handleMessage(message: RoomMessage) {
        when (val payload = message.payload) {
            is JoinApprovedPayload -> {
                if (_stage.value != RoomStage.OPENING && _stage.value != RoomStage.ASKING) return
                val cleanState = RoomRules.sanitizeRoomState(payload.state) ?: return
                if (!RoomRules.isValidId(payload.userId) || cleanState.roomCode != RoomRules.cleanText(payload.roomCode)) return
                val token = RoomRules.cleanText(payload.sessionToken)
                if (token.isEmpty()) return
                myUserId = payload.userId
                enterRoom(cleanState, token)
                return
            }

            is JoinRejectedPayload -> {
                if (_stage.value == RoomStage.OPENING || _stage.value == RoomStage.ASKING) {
                    val code = RoomRules.cleanText(payload.code).ifEmpty { "declined" }
                    endRoom(code)
                }
                return
            }

            is KickedPayload -> {
                val code = RoomRules.cleanText(payload.code).ifEmpty { "closed" }
                endRoom(code)
                return
            }

            is ErrorPayload -> {
                if (message.requestId == 0L) handleUnsolicitedError(payload)
                return
            }
        }
        val current = _state.value ?: return
        when (val payload = message.payload) {
            is PlaybackActionPayload -> {
                if (message.type != MessageTypes.SYNC_PLAYBACK) return
                if (!revisionFilter.accept(payload.revision)) return
                lastPlaybackChangeAtMs = nowMs()
                val next = RoomProtocolReducer.reduce(current, payload)
                _state.value = next
                hooks.onPlaybackBroadcast(payload.action)
            }

            is SyncStatePayload -> {
                revisionFilter.reset(payload.revision)
                lastPlaybackChangeAtMs = nowMs()
                val track = RoomRules.sanitizeTrack(payload.currentTrack)
                val next = current.copy(
                    currentTrack = track,
                    isPlaying = track != null && payload.isPlaying,
                    position = payload.position.coerceIn(0L, RoomRules.MAX_DURATION_MS),
                    lastUpdate = payload.lastUpdate.coerceAtLeast(0L),
                    queue = RoomRules.sanitizeQueue(payload.queue, track?.id),
                    revision = payload.revision.coerceAtLeast(0L),
                    queueTitle = RoomRules.cleanText(payload.queueTitle).takeIf { it.isNotEmpty() },
                )
                _state.value = next
                hooks.onPlaybackBroadcast("state")
            }

            is UserJoinedPayload -> upsertUser(current, payload.userId, payload.username, connected = true, payload.picture)
            is UserReconnectedPayload -> upsertUser(current, payload.userId, payload.username, connected = true)
            is UserDisconnectedPayload -> upsertUser(current, payload.userId, payload.username, connected = false)

            is UserLeftPayload -> {
                val uid = RoomRules.cleanText(payload.userId)
                val nextOwner = if (current.ownerId == uid) null else current.ownerId
                _state.value = current.copy(
                    users = current.users.filterNot { it.userId == uid },
                    ownerId = nextOwner,
                )
                removeKnock(uid)
                admitAllPending()
            }

            is HostChangedPayload -> {
                val newHostId = RoomRules.cleanText(payload.newHostId)
                if (!RoomRules.isValidId(newHostId)) return
                hostSequence = 0L
                val nextOwner = if (payload.temporary) {
                    current.ownerId?.takeIf { it.isNotEmpty() } ?: current.hostId
                } else {
                    null
                }
                val updatedUsers = current.users.map { u -> u.copy(isHost = u.userId == newHostId) }
                _state.value = current.copy(
                    hostId = newHostId,
                    users = updatedUsers,
                    ownerId = nextOwner,
                )
                if (!isHost) {
                    _knocks.value = emptyList()
                    seenSuggestions.clear()
                }
                hooks.onRoleOrStateEntered()
            }

            is SoundsPayload -> {
                _state.value = current.copy(sounds = RoomRules.sanitizeSounds(payload.sounds))
                hooks.onSoundsChanged()
            }

            is RoomSettingsPayload -> {
                val s = payload.settings ?: RoomSettings()
                _state.value = current.copy(settings = s)
                if (s.openDoor) admitAllPending()
            }

            is JoinRequestPayload -> handleJoinRequest(payload)

            is SuggestionReceivedPayload -> {
                if (!isHost) return
                val sugId = RoomRules.cleanText(payload.suggestionId)
                if (!RoomRules.isValidId(sugId) || !seenSuggestions.add(sugId)) return
                val track = RoomRules.sanitizeTrack(payload.trackInfo)
                if (track == null) {
                    rejectSuggestion(sugId)
                    return
                }
                val fromName = RoomRules.cleanName(payload.fromUsername)
                val fromId = RoomRules.cleanText(payload.fromUserId)
                val attributed = track.copy(
                    suggestedBy = track.suggestedBy ?: fromName.takeIf { it.isNotEmpty() },
                    addedBy = track.addedBy ?: fromId.takeIf { it.isNotEmpty() },
                )
                hooks.onSuggestionReceived(RoomSuggestion(sugId, fromId, fromName, attributed))
            }

            is SuggestionRejectedPayload -> {
                hooks.onSuggestionRejected(null)
            }

            is GuestActionPayload -> {
                if (!isHost) return
                hooks.onGuestActionReceived(payload)
            }
        }
    }

    private fun upsertUser(current: RoomState, rawId: String, rawName: String, connected: Boolean, rawPicture: String? = null) {
        val uid = RoomRules.cleanText(rawId)
        if (!RoomRules.isValidId(uid)) return
        val name = RoomRules.cleanName(rawName)
        removeKnock(uid)
        val exists = current.users.any { it.userId == uid }
        val updated = if (exists) {
            current.users.map { u ->
                if (u.userId == uid) {
                    u.copy(username = name.ifEmpty { u.username }, isConnected = connected, picture = RoomRules.pictureOf(rawPicture) ?: u.picture)
                } else {
                    u
                }
            }
        } else {
            current.users + UserInfo(uid, name, isHost = uid == current.hostId, isConnected = connected, picture = RoomRules.pictureOf(rawPicture))
        }
        _state.value = current.copy(users = updated)
    }

    private fun handleJoinRequest(payload: JoinRequestPayload) {
        if (!isHost) return
        val uid = RoomRules.cleanText(payload.userId)
        val name = RoomRules.cleanName(payload.username)
        if (!RoomRules.isValidId(uid) || name.isEmpty()) return
        val req = RoomJoinRequest(uid, name, payload.removedBefore, RoomRules.pictureOf(payload.picture))
        val openDoor = _state.value?.settings?.openDoor == true
        val existing = _knocks.value.firstOrNull { it.userId == uid }
        if (openDoor && !req.removedBefore) {
            // Auto-approved guests are never surfaced as prompts or notifications.
            if (existing == null && _knocks.value.size < MAX_PENDING_KNOCKS) {
                _knocks.value = _knocks.value + req
            }
            scheduleAutoApprove(req)
            return
        }
        if (existing == null) {
            if (_knocks.value.size >= MAX_PENDING_KNOCKS) return
            _knocks.value = _knocks.value + req
            _events.tryEmit(RoomEvent.JoinRequestArrived(req))
        }
    }

    private fun admitAllPending() {
        if (!isHost || _state.value?.settings?.openDoor != true) return
        for (req in _knocks.value) {
            if (!req.removedBefore) scheduleAutoApprove(req)
        }
    }

    private fun scheduleAutoApprove(req: RoomJoinRequest) {
        scope.launch {
            autoApproveMutex.withLock {
                if (!isHost || _state.value?.settings?.openDoor != true) return@withLock
                if (_knocks.value.none { it.userId == req.userId }) return@withLock
                approveJoin(req.userId)
                delay(RoomRules.AUTO_APPROVE_PACE_MS)
            }
        }
    }

    private fun removeKnock(userId: String) {
        val current = _knocks.value
        if (current.any { it.userId == userId }) {
            _knocks.value = current.filterNot { it.userId == userId }
            _events.tryEmit(RoomEvent.JoinRequestCleared(userId))
        }
    }

    private suspend fun flushUnsentSettings() {
        val pendingSettings = unsentSettings ?: return
        if (!isHost || isTemporaryHost || !supports(ProtocolFeatures.ROOM_SETTINGS)) return
        val answer = askActive(MessageTypes.ROOM_SETTINGS, RoomSettingsPayload(pendingSettings))
        val why = RoomLink.errorCodeOf(answer)
        if (unsentSettings == pendingSettings && why != "not_connected" && why != "no_answer") {
            unsentSettings = null
        }
    }

    private fun handleUnsolicitedError(error: ErrorPayload) {
        val code = RoomRules.cleanText(error.code)
        if (code == "rate_limited") {
            val waitMs = maxOf(1_000L, error.retryAfterMs.coerceIn(0L, RoomRules.MAX_RETRY_AFTER_MS))
            rateLimitJob?.cancel()
            rateLimitJob = scope.launch {
                delay(waitMs)
                if (_stage.value == RoomStage.IN_ROOM) {
                    if (isHost) hooks.onRoleOrStateEntered() else requestSync()
                }
            }
        } else if (code == "not_in_room") {
            endRoom("closed")
        }
    }

    private suspend fun askActive(msgType: String, payload: Any?): RoomMessage =
        link?.ask(msgType, payload) ?: RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))

    private fun makePingExtras(): PingExtras {
        val current = _state.value ?: return PingExtras()
        val sendHash = supports(ProtocolFeatures.DESYNC_CANARY) &&
            (nowMs() - lastPlaybackChangeAtMs) > RoomRules.STATE_HASH_SETTLE_MS
        val hash = if (sendHash) roomStateHashTracks(current.currentTrack?.id, current.queue) else 0L
        val currentClock = link?.clock
        val place = if (supports(ProtocolFeatures.DRIFT_REPORT) && !isHost && currentClock?.isFresh == true) {
            hooks.readGuestPlaybackPosition()
        } else {
            null
        }
        val serverNow = if (place != null) currentClock?.serverTimeNow() ?: 0L else 0L
        return PingExtras(
            hasPosition = place != null && serverNow > 0L,
            trackId = place?.first,
            position = place?.second ?: 0L,
            capturedAtServerTime = serverNow,
            hasStateHash = sendHash,
            stateHash = hash,
        )
    }

    private fun handlePong(pong: PongPayload) {
        if (pong.driftValid) lastServerDriftMs = pong.driftMs
    }

    private companion object {
        const val ENTER_RETRIES = 3
        const val MAX_PENDING_KNOCKS = 100
    }
}
