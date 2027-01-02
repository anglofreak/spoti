/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.room

import android.content.Context
import android.os.SystemClock
import com.music.spotui.BuildConfig
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.stream.CrossfadeStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-level coordinator for Listen together on the phone.
 *
 * Allocated lazily only when the listener opens Listen together (or when a crash recovery file
 * exists on disk from a prior room). Coordinates [Room], [RoomHost], [RoomGhostPlayback],
 * [RoomGuest], [RoomPlayer], and [RoomGate].
 */
class RoomSession private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val storage = AndroidRoomStorage(appContext)
    private val player = RoomPlayer(appContext, storage)

    private val _stage = MutableStateFlow(RoomStage.IDLE)
    val stage: StateFlow<RoomStage> = _stage.asStateFlow()

    private val _state = MutableStateFlow<RoomState?>(null)
    val state: StateFlow<RoomState?> = _state.asStateFlow()

    private val _knocks = MutableStateFlow<List<RoomJoinRequest>>(emptyList())
    val knocks: StateFlow<List<RoomJoinRequest>> = _knocks.asStateFlow()

    private val _aside = MutableStateFlow(GuestAside.FOLLOWING)
    val aside: StateFlow<GuestAside> = _aside.asStateFlow()

    private val _missingIds = MutableStateFlow<Set<String>>(emptySet())
    val missingIds: StateFlow<Set<String>> = _missingIds.asStateFlow()

    private val _waitingForApproval = MutableStateFlow(false)
    val waitingForApproval: StateFlow<Boolean> = _waitingForApproval.asStateFlow()

    private val _lostAtMs = MutableStateFlow(0L)
    val lostAtMs: StateFlow<Long> = _lostAtMs.asStateFlow()

    private val _events = MutableSharedFlow<RoomEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<RoomEvent> = _events.asSharedFlow()

    private var room: Room? = null
    private var host: RoomHost? = null
    private var ghost: RoomGhostPlayback? = null
    private var ghostTickJob: Job? = null
    private var guest: RoomGuest? = null
    private var soundHost: RoomSoundHost? = null
    private var mirrorJobs: List<Job> = emptyList()
    private var restarted = false

    val currentRoom: Room? get() = room
    val isInRoom: Boolean get() = _stage.value == RoomStage.IN_ROOM
    val isHost: Boolean get() = room?.isHost == true
    val isTemporaryHost: Boolean get() = room?.isTemporaryHost == true

    /**
     * Starts a new Jam as host. Returns "" on success or a protocol error code. It goes on when the
     * page that asked for it closes, as [joinJam] does: half a room would keep its connection.
     */
    suspend fun startJam(): String = scope.async { start() }.await()

    private suspend fun start(): String {
        refreshConfigAsync()
        val address = RoomAddress.serverUrl()
        if (address.isEmpty()) return "unavailable"
        RoomProfile.load(appContext)
        val active = prepareRoom(address)
        val err = active.create(RoomProfile.name(), storage.openDoorDefault, RoomProfile.picture())
        if (err.isNotEmpty() && room === active) teardown()
        return err
    }

    /** Joins an existing Jam by code or link. Returns "" once admitted/waiting, or an error code. */
    suspend fun joinJam(codeOrLink: String): String = scope.async { join(codeOrLink) }.await()

    private suspend fun join(codeOrLink: String): String {
        refreshConfigAsync()
        val address = RoomAddress.serverUrl()
        if (address.isEmpty()) return "unavailable"
        val code = RoomAddress.parseInvitation(codeOrLink) ?: return "invalid_room_code"
        if (room?.state?.value?.roomCode == code) return ""
        RoomProfile.load(appContext)
        val active = prepareRoom(address, joins = true)
        val err = active.join(code, RoomProfile.name(), RoomProfile.picture())
        if (err.isNotEmpty() && room === active) teardown()
        return err
    }

    /**
     * Whose Jam an invitation leads to, or an error code. Nobody there hears of it, and the Jam that
     * this listener is in goes on. An older server does not know the question and gives neither.
     */
    suspend fun preview(codeOrLink: String): Pair<RoomPreviewPayload?, String> {
        refreshConfigAsync()
        val address = RoomAddress.serverUrl()
        if (address.isEmpty()) return null to "unavailable"
        val code = RoomAddress.parseInvitation(codeOrLink) ?: return null to "invalid_room_code"
        return Room(
            address = address,
            scope = scope,
            hooks = object : RoomHooks {
                override fun onPlaybackBroadcast(action: String) = Unit
                override fun onRoleOrStateEntered() = Unit
                override fun onSuggestionReceived(suggestion: RoomSuggestion) = Unit
                override fun onGuestActionReceived(action: GuestActionPayload) = Unit
                override fun onSuggestionRejected(track: TrackInfo?) = Unit
                override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
                override fun onRoomEnded(code: String) = Unit
            },
            storage = storage,
            clientVersion = "spotishit ${BuildConfig.VERSION_NAME}",
            guestOnly = BuildConfig.IS_TV,
            nowMs = { SystemClock.elapsedRealtime() },
        ).preview(code)
    }

    /** The paired phone sends this TV into a Jam. */
    fun joinFromPhone(code: String) {
        scope.launch {
            val err = join(code)
            if (err.isNotEmpty()) _events.tryEmit(RoomEvent.Error(err))
        }
    }

    /** Refreshes together.json at most once an hour on IO, only when the user opens Listen together. */
    suspend fun refreshConfigAsync() {
        withContext(Dispatchers.IO) {
            RoomAddress.refreshConfigIfDue(SystemClock.elapsedRealtime())
        }
    }

    /** Leaves the Jam (or ends it for everyone when [endForAll] is true). */
    fun leaveJam(endForAll: Boolean = false) {
        val current = room
        teardown()
        scope.launch { current?.leave(endForAll) }
    }

    /** Attempts to resume a persisted room seat after app restart (staying paused locally). */
    suspend fun resumeSavedSeatIfFresh(): Boolean {
        val seat = storage.savedSeat ?: return false
        val age = System.currentTimeMillis() - seat.savedAtMs
        if (age < 0L || age >= SEAT_KEPT_MS) {
            storage.savedSeat = null
            return false
        }
        refreshConfigAsync()
        // Another room can have been opened meanwhile.
        if (room != null) return false
        val address = RoomAddress.serverUrl()
        if (address.isEmpty()) return false
        restarted = true
        val active = prepareRoom(address)
        val err = active.resume(seat)
        if (err.isNotEmpty()) {
            restarted = false
            if (room === active) teardown()
            return false
        }
        return true
    }

    fun approveJoin(userId: String) {
        scope.launch { room?.approveJoin(userId) }
    }

    fun rejectJoin(userId: String) {
        room?.rejectJoin(userId)
    }

    fun kickUser(userId: String) {
        room?.kickUser(userId)
    }

    fun updateSettings(guestsControl: Boolean? = null, openDoor: Boolean? = null) {
        if (openDoor != null) storage.openDoorDefault = openDoor
        room?.updateSettings(guestsControl = guestsControl, openDoor = openDoor)
    }

    fun rejoin() {
        guest?.rejoin()
    }

    fun pauseForMe() {
        guest?.pauseLocally()
    }

    /** Songs are offered one after the other, so that several keep their order. */
    private val suggesting = Mutex()

    fun suggestSong(song: SongsModel) {
        val active = room ?: return
        val track = RoomMatch.toTrackInfo(song)
        scope.launch {
            if (active.isHost) {
                // Nobody else puts the name on a song that this phone adds while it leads by the clock.
                val named = track.copy(suggestedBy = active.myName, addedBy = active.myUserId)
                host?.onSuggestion(RoomSuggestion("", active.myUserId, active.myName, named))
            } else suggesting.withLock {
                if (room !== active) return@launch
                val err = active.suggestTrack(track)
                if (err.isNotEmpty() && err != "duplicate_suggestion") {
                    _events.tryEmit(RoomEvent.Error(err))
                }
            }
        }
    }

    fun pressGuestAction(action: String, positionMs: Long = 0L, trackId: String? = null, beforeId: String? = null) {
        val active = room ?: return
        scope.launch { act(active, action, positionMs, trackId ?: active.state.value?.currentTrack?.id, beforeId) }
    }

    private suspend fun act(active: Room, action: String, positionMs: Long, trackId: String?, beforeId: String?) {
        if (active.isHost) {
            host?.onGuestAction(GuestActionPayload(action, trackId, positionMs, beforeId, active.myUserId, active.myName))
        } else {
            active.sendGuestAction(action, trackId, positionMs, beforeId)
        }
    }

    /** Whether this guest moves the music of everybody: the host allows it, and they hear it. */
    private fun steers(): Boolean = RoomGate.guestCanControl && guest?.aside?.value == GuestAside.FOLLOWING

    /**
     * The guest picked the song [query], or a part of the app starts it by itself (not [chosen]).
     * A song of the room is played by the room, where the host allows that; for anything else they
     * would leave, which is asked first. Returns whether the song must not start.
     */
    private fun onGuestChoice(query: String, chosen: Boolean): Boolean {
        val active = room ?: return false
        val state = active.state.value ?: return false
        val wanted = player.idOf(query)
        val row = state.queue.firstOrNull { RoomRules.bareId(it.id) == wanted }
        if (row != null || wanted != null && RoomRules.bareId(state.currentTrack?.id.orEmpty()) == wanted) {
            if (!chosen) return false
            val steers = steers()
            // Until the host's player answers, the room's song stays the one that is shown.
            guest?.rejoin()
            if (row != null && steers) scope.launch {
                val first = state.queue.first().id
                if (row.id != first) act(active, GuestActions.MOVE, 0L, row.id, first)
                act(active, GuestActions.NEXT, 0L, state.currentTrack?.id, null)
            }
            return true
        }
        guest?.hold()
        val leave = {
            if (room === active) {
                teardown(playsOther = true)
                scope.launch { active.leave() }
            }
            SongPlayer.playChosen(query, appContext)
        }
        when {
            SpicyPerformance.inFront() -> RoomUi.askToLeave(leave) { guest?.release() }
            // In a car, on a watch or from a widget nobody could answer.
            chosen -> leave()
            else -> guest?.release()
        }
        return true
    }

    fun hurry() {
        room?.hurry()
    }

    /** Snapshot of current sync offset for measurements and diagnostics (no PII). */
    fun syncTelemetry(): SyncTelemetry? {
        val active = room ?: return null
        val serverTime = active.clock?.serverTimeNow() ?: return null
        val trackId = active.state.value?.currentTrack?.id ?: ""
        return SyncTelemetry(
            role = active.role,
            trackId = trackId,
            heardPositionMs = player.currentHeardPositionMs(),
            roomPositionMs = if (guest != null) active.livePositionMs() else player.currentHeardPositionMs(),
            serverTimeMs = serverTime,
            offsetMs = guest?.lastOffsetMs ?: 0L,
            rttMs = active.clock?.bestRoundTripMs ?: 0L,
        )
    }

    data class SyncTelemetry(
        val role: RoomRole,
        val trackId: String,
        val heardPositionMs: Long,
        val roomPositionMs: Long,
        val serverTimeMs: Long,
        val offsetMs: Long,
        val rttMs: Long,
    )

    private fun prepareRoom(address: String, joins: Boolean = false): Room {
        // The former room is left: only dropped, it would stay connected and write its seat over the new one.
        val former = room
        teardown(toNextRoom = joins && former != null)
        if (former != null) scope.launch { former.leave() }
        val created = Room(
            address = address,
            scope = scope,
            hooks = object : RoomHooks {
                override fun onPlaybackBroadcast(action: String) {
                    guest?.onPlaybackBroadcast(action)
                }

                override fun onRoleOrStateEntered() {
                    scope.launch { syncRole() }
                }

                override fun onSuggestionReceived(suggestion: RoomSuggestion) {
                    host?.onSuggestion(suggestion)
                }

                override fun onGuestActionReceived(action: GuestActionPayload) {
                    host?.onGuestAction(action)
                }

                override fun onSuggestionRejected(track: TrackInfo?) {
                    _events.tryEmit(RoomEvent.HostCannotPlayTrack)
                }

                override fun readGuestPlaybackPosition(): Pair<String, Long>? =
                    guest?.positionForPing()

                override fun onSoundsChanged() = takeSounds()

                override fun onRoomEnded(code: String) {
                    teardown()
                    _events.tryEmit(RoomEvent.Ended(code))
                }
            },
            storage = storage,
            clientVersion = "spotishit ${BuildConfig.VERSION_NAME}",
            guestOnly = BuildConfig.IS_TV,
            nowMs = { SystemClock.elapsedRealtime() },
        )
        room = created
        mirrorJobs = listOf(
            scope.launch {
                created.stage.collect { st ->
                    _stage.value = st
                    RoomUi.sessionActive = st != RoomStage.IDLE
                }
            },
            scope.launch {
                created.state.collect { s ->
                    _state.value = s
                    RoomGate.guestCanControl = s?.settings?.guestsControl == true &&
                        created.supports(ProtocolFeatures.GUEST_ACTIONS)
                }
            },
            scope.launch {
                created.knocks.collect { waiting ->
                    _knocks.value = waiting
                    RoomNotification.keepOnly(appContext, waiting.map { it.userId })
                }
            },
            scope.launch { created.waitingForApproval.collect { _waitingForApproval.value = it } },
            scope.launch { created.lostAtMs.collect { _lostAtMs.value = it } },
            scope.launch {
                created.events.collect { event ->
                    // Whoever has the Jam open sees the request there.
                    if (event is RoomEvent.JoinRequestArrived && !(RoomUi.open && SpicyPerformance.inFront())) {
                        RoomNotification.showJoinRequest(appContext, event.request)
                    }
                    // The end is told by onRoomEnded, once everything is put back.
                    if (event !is RoomEvent.Ended) _events.tryEmit(event)
                }
            },
        )
        installGateHooks()
        return created
    }

    /** The host shares other files now: what comes next is prepared from them, and a song that waits for its file begins. */
    private fun takeSounds() {
        val sounds = room?.state?.value?.sounds ?: return
        if (guest == null || !RoomSound.set(sounds)) return
        CrossfadeStart.watch()
        guest?.wake()
    }

    private fun syncRole() {
        val active = room ?: return
        val s = active.state.value ?: return
        val ownHost = active.isHost && !active.isTemporaryHost
        val startAway = restarted
        restarted = false

        // The own player leads once it is where the room is. Until then, and after a restart, the others go on without it.
        val othersHear = s.currentTrack != null && s.users.any { it.isConnected && it.userId != active.myUserId }
        if (ownHost && (guest?.isWithRoom() ?: !(startAway && othersHear))) {
            stopGuest()
            stopGhost()
            player.enterRoomMode(isHost = true)
            (host ?: RoomHost(active, player, scope, nowMs = { SystemClock.elapsedRealtime() }).also { host = it }).start()
            (soundHost ?: RoomSoundHost(appContext, active, player::idOf, scope).also { soundHost = it }).start()
            return
        }

        // Guest (or a host whose room is led headlessly while they go on as a guest).
        if (guest == null) {
            player.roomPlaysOwnList = startAway && ownHost && !ownQueueWasHeld
            player.enterRoomMode(isHost = false)
            // Whoever leads the room for an absent host plays by the clock and has no file to share.
            if (active.supports(ProtocolFeatures.SOUND) && !active.isHost) RoomSound.follow(active.address, player::idOf)
            val createdGuest = RoomGuest(
                room = active,
                playback = player,
                resolver = RoomTrackResolver { t -> t.takeIf { player.canPlay(it) } },
                scope = scope,
                nowMs = { SystemClock.elapsedRealtime() },
                sound = RoomSound,
                onSyncSample = { off, heard, roomPos, speed, rtt ->
                    if (android.util.Log.isLoggable(SYNC_LOG_TAG, android.util.Log.VERBOSE)) {
                        android.util.Log.v(SYNC_LOG_TAG, "sync offset=$off heard=$heard room=$roomPos speed=$speed rtt=$rtt")
                    }
                },
            )
            guest = createdGuest
            mirrorJobs = mirrorJobs + listOf(
                scope.launch {
                    createdGuest.aside.collect { a ->
                        _aside.value = a
                        RoomGate.guestFollowing = a == GuestAside.FOLLOWING
                    }
                },
                scope.launch { createdGuest.missingIds.collect { _missingIds.value = it } },
            )
            createdGuest.start(startAway = startAway)
            // Play can have been pressed before the room was back, where nothing is heard until Play.
            if (startAway && SongPlayer.playsOrWaits()) RoomGate.asInternal { SongPlayer.pause() }
        }
        takeSounds()

        if (!active.isHost) {
            stopHost()
            stopGhost()
        } else if (ghost == null) {
            stopHost()
            val g = RoomGhostPlayback(s, active.livePositionMs(s), nowMs = { SystemClock.elapsedRealtime() })
            ghost = g
            val ghostHost = RoomHost(active, g, scope, nowMs = { SystemClock.elapsedRealtime() })
            host = ghostHost
            ghostHost.start()
            ghostTickJob = scope.launch {
                while (ghost === g) {
                    delay(1_000L)
                    g.tick()
                    // The server says nothing when the host's seat has run out and this listener leads for good.
                    if (!active.isTemporaryHost && guest?.isWithRoom() == true) syncRole()
                }
            }
        }
    }

    private fun installGateHooks() {
        RoomGate.onGuestChoice = ::onGuestChoice
        val hold = {
            val follows = guest?.aside?.value.let { it != null && it != GuestAside.AWAY }
            if (follows) pauseForMe()
            follows
        }
        RoomGate.onGuestHold = hold
        RoomGate.onGuestGoOn = {
            when (guest?.aside?.value) {
                GuestAside.AWAY -> true.also { rejoin() }
                GuestAside.MISSING -> true
                else -> _state.value?.isPlaying != true
            }
        }
        RoomGate.onPlayerStateChanged = { player.refreshSnapshotAsync() }
        RoomGate.onGuestInterrupted = { guest?.pauseLocally() }
        RoomGate.onGuestAddToQueue = { song ->
            suggestSong(song)
            true
        }
        RoomGate.onGuestPlay = {
            if (guest?.aside?.value != GuestAside.FOLLOWING) rejoin() else if (steers()) pressGuestAction(GuestActions.PLAY)
            true
        }
        RoomGate.onGuestPause = {
            if (steers()) true.also { pressGuestAction(GuestActions.PAUSE) } else hold()
        }
        RoomGate.onGuestSeek = { pos ->
            if (steers()) pressGuestAction(GuestActions.SEEK, positionMs = InsertedAds.toCatalogMs(pos))
            true
        }
        RoomGate.onGuestNext = {
            if (steers()) pressGuestAction(GuestActions.NEXT)
            true
        }
        RoomGate.onGuestPrevious = {
            if (steers()) pressGuestAction(GuestActions.PREVIOUS)
            true
        }
    }

    private fun stopHost() {
        host?.stop()
        host = null
        soundHost?.stop()
        soundHost = null
    }

    private fun stopGhost() {
        if (ghost == null) return
        stopHost()
        ghostTickJob?.cancel()
        ghostTickJob = null
        ghost = null
    }

    private fun stopGuest() {
        guest?.stop()
        guest = null
        RoomSound.leave()
        _aside.value = GuestAside.FOLLOWING
        _missingIds.value = emptySet()
    }

    private fun teardown(playsOther: Boolean = false, toNextRoom: Boolean = false) {
        stopHost()
        stopGhost()
        stopGuest()
        mirrorJobs.forEach { it.cancel() }
        mirrorJobs = emptyList()
        room = null
        if (toNextRoom) player.leaveForNextRoom() else player.leaveRoomMode(playsOther)
        RoomNotification.keepOnly(appContext, emptyList())
        RoomGate.reset()
        RoomUi.clearLeave()
        RoomUi.sessionActive = false
        _stage.value = RoomStage.IDLE
        _state.value = null
        _knocks.value = emptyList()
        _waitingForApproval.value = false
        _lostAtMs.value = 0L
    }

    companion object {
        private const val SYNC_LOG_TAG = "SpotishitRoomSync"

        /** How long a seat is asked for again; the server itself forgets it earlier when nobody is left. */
        private const val SEAT_KEPT_MS = 24L * 60 * 60 * 1000

        /** The place of the last song is read when the app opens; a room that is entered before would be mixed up with it. */
        private const val RESTORE_WAIT_MS = 5_000L

        @Volatile
        private var instance: RoomSession? = null

        /** Returns the active instance if one has already been created, without allocating anything. */
        fun peek(): RoomSession? = instance

        /** Returns (or lazily creates) the process-wide [RoomSession]. */
        fun get(context: Context): RoomSession =
            instance ?: synchronized(this) {
                instance ?: RoomSession(context.applicationContext).also { instance = it }
            }

        private var returned = false

        /**
         * The app came to the front. A room that it was ended in is entered again, silent until the
         * listener presses Play. Without one this looks for a file, once.
         */
        fun opened(context: Context) {
            instance?.takeIf { it.room != null }?.let { return it.hurry() }
            if (returned) return
            returned = true
            val app = context.applicationContext
            if (!File(app.applicationInfo.dataDir, "shared_prefs/${AndroidRoomStorage.PREFS_NAME}.xml").isFile) return
            CoroutineScope(Dispatchers.Main.immediate).launch {
                if (withContext(Dispatchers.IO) { AndroidRoomStorage(app).savedSeat } == null) return@launch
                var waited = 0L
                while (SongPlayer.currentState()?.title?.value.isNullOrBlank() && waited < RESTORE_WAIT_MS) {
                    delay(250L)
                    waited += 250L
                }
                val session = get(app)
                if (session.room != null) return@launch
                // The listener hears their own music by now. The seat is kept for the next look at the app.
                if (SongPlayer.playsOrWaits()) {
                    returned = false
                    return@launch
                }
                // Without a connection the seat is kept, and the next look at the app tries again.
                if (!session.resumeSavedSeatIfFresh() && session.storage.savedSeat != null) returned = false
            }
        }

        /**
         * Restores the listener's own queue on startup ONLY if the app previously ended while in a
         * room. Does not instantiate [RoomSession] or load room networking when unused.
         */
        @JvmStatic
        fun recoverOwnQueueIfNeeded(context: Context, state: CurrentSongState) {
            if (!RoomOwnState.isHeld(context)) return
            ownQueueWasHeld = RoomOwnState.giveBack(context, state, AndroidRoomStorage(context))
        }

        /** Whether the app was ended while another queue than the listener's own played: they were a guest, or had become the host. */
        private var ownQueueWasHeld = false
    }
}
