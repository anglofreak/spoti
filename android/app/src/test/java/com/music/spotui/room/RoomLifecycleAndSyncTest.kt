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
 * Lifecycle scenarios adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/desktopTest/kotlin/com/metrolist/shared/listentogether/ListenTogetherManagerLifecycleTest.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end lifecycle, synchronization accuracy, fault-tolerance, and rule tests for RoomLink,
 * Room, RoomHost, RoomGhostPlayback, RoomGuest, and RoomMatch using an in-memory wire server.
 */
class RoomLifecycleAndSyncTest {
    private class MemoryStorage : RoomStorage {
        override var openDoorDefault: Boolean = true
        override var savedSeat: SavedRoomSeat? = null
        override var savedOwnQueueActive: Boolean = false
    }

    /** Controllable simulated audio player that advances position according to speed and clock. */
    private class SimPlayback(
        private val nowMs: () -> Long,
        var fixedSpeed: Boolean = false,
        var startLatencyMs: Long = 0L,
        var seekLatencyMs: Long = 0L,
    ) : RoomPlaybackPort {
        private var currentTrack: TrackInfo? = null
        private var upcoming: MutableList<TrackInfo> = mutableListOf()
        private var playing = false
        private var anchorPos = 0L
        private var anchorAt = nowMs()
        private var speed = 1f
        private var readiness = RoomPlaybackReadiness.IDLE
        var isRepeatOne = false
        var isAdvertisement = false
        var driftSpeedChanges = mutableListOf<Float>()
        var seekCalls = mutableListOf<Long>()
        var playCalls = 0
        var pauseCalls = 0
        var enterCount = 0
        var leaveCount = 0
        var failTrackIds = mutableSetOf<String>()

        private val _snapshot = MutableStateFlow(buildSnapshot())
        override val snapshot: StateFlow<LocalPlaybackSnapshot> = _snapshot.asStateFlow()

        fun loadLocal(track: TrackInfo, queue: List<TrackInfo>, posMs: Long, isPlaying: Boolean) {
            currentTrack = track
            upcoming = queue.toMutableList()
            anchorPos = posMs
            anchorAt = nowMs()
            playing = isPlaying
            readiness = RoomPlaybackReadiness.READY
            emit()
        }

        fun setAd(active: Boolean) {
            isAdvertisement = active
            emit()
        }

        fun setLoading(loading: Boolean) {
            readiness = if (loading) RoomPlaybackReadiness.BUFFERING else RoomPlaybackReadiness.READY
            emit()
        }

        fun forcePosition(posMs: Long) {
            anchorPos = posMs
            anchorAt = nowMs()
            emit()
        }

        fun advanceCheck() {
            val t = currentTrack ?: return
            val pos = currentHeardPositionMs()
            if (playing && t.duration > 0L && pos >= t.duration) {
                if (isRepeatOne) {
                    anchorPos = pos - t.duration
                    anchorAt = nowMs()
                } else if (upcoming.isNotEmpty()) {
                    currentTrack = upcoming.removeAt(0)
                    anchorPos = pos - t.duration
                    anchorAt = nowMs()
                } else {
                    anchorPos = t.duration
                    playing = false
                }
                emit()
            }
        }

        override fun currentHeardPositionMs(): Long {
            val now = nowMs()
            val dt = if (playing) ((now - anchorAt).coerceAtLeast(0L) * speed).toLong() else 0L
            return (anchorPos + dt).coerceAtLeast(0L)
        }

        override fun currentSpeed(): Float = speed
        override fun isFixedSpeedOutput(): Boolean = fixedSpeed

        override suspend fun playRoomTrack(
            track: TrackInfo,
            upcoming: List<TrackInfo>,
            startPositionMs: Long,
            playWhenReady: Boolean,
        ): Boolean {
            if (failTrackIds.contains(track.id)) return false
            currentTrack = track
            this.upcoming = upcoming.toMutableList()
            anchorPos = (startPositionMs - startLatencyMs).coerceAtLeast(0L)
            anchorAt = nowMs()
            playing = playWhenReady
            readiness = RoomPlaybackReadiness.READY
            if (playWhenReady) playCalls++ else pauseCalls++
            emit()
            return true
        }

        override suspend fun replaceUpcomingQueue(upcoming: List<TrackInfo>) {
            this.upcoming = upcoming.toMutableList()
            emit()
        }

        override suspend fun setPlaying(playing: Boolean) {
            anchorPos = currentHeardPositionMs()
            anchorAt = nowMs()
            this.playing = playing
            if (playing) playCalls++ else pauseCalls++
            emit()
        }

        override suspend fun seekTo(positionMs: Long) {
            seekCalls.add(positionMs)
            anchorPos = (positionMs - seekLatencyMs).coerceAtLeast(0L)
            anchorAt = nowMs()
            emit()
        }

        override fun setDriftSpeed(speed: Float) {
            anchorPos = currentHeardPositionMs()
            anchorAt = nowMs()
            this.speed = speed
            driftSpeedChanges.add(speed)
        }

        override suspend fun skipToNext() {
            if (upcoming.isNotEmpty()) {
                currentTrack = upcoming.removeAt(0)
                anchorPos = 0L
                anchorAt = nowMs()
                emit()
            }
        }

        override suspend fun skipToPrevious() {
            anchorPos = 0L
            anchorAt = nowMs()
            emit()
        }

        override suspend fun moveTrackInQueue(trackId: String, beforeId: String?) {
            val from = upcoming.indexOfFirst { it.id == trackId }
            if (from < 0) return
            val item = upcoming.removeAt(from)
            val to = if (beforeId.isNullOrEmpty()) upcoming.size else upcoming.indexOfFirst { it.id == beforeId }.takeIf { it >= 0 } ?: upcoming.size
            upcoming.add(to, item)
            emit()
        }

        override suspend fun removeTrackFromQueue(trackId: String) {
            upcoming.removeAll { it.id == trackId }
            emit()
        }

        override suspend fun insertGuestTrack(track: TrackInfo): Boolean {
            if (track.id in failTrackIds) return false
            val lastGuest = upcoming.indexOfLast { !it.addedBy.isNullOrEmpty() }
            upcoming.add(if (lastGuest >= 0) lastGuest + 1 else 0, track)
            emit()
            return true
        }

        override fun enterRoomMode(isHost: Boolean) { enterCount++ }
        override fun leaveRoomMode(playsOther: Boolean) { leaveCount++ }

        private fun emit() { _snapshot.value = buildSnapshot() }

        private fun buildSnapshot() = LocalPlaybackSnapshot(
            currentTrack = currentTrack,
            isPlaying = playing,
            positionMs = currentHeardPositionMs(),
            durationMs = currentTrack?.duration ?: 0L,
            upcomingQueue = upcoming.toList(),
            readiness = readiness,
            fixedSpeed = fixedSpeed,
            isRepeatOne = isRepeatOne,
            isAdvertisement = isAdvertisement,
        )
    }

    /** Minimal in-memory wire server speaking exact protobuf frames over RoomTransport. */
    internal class InMemoryRoomServer(
        private val serverClockMs: () -> Long,
    ) {
        val codec = RoomCodec()
        var roomCode = "K7QM2XWP"
        var hostId = ""
        var ownerId: String? = null
        var settings = RoomSettings()
        var currentTrack: TrackInfo? = null
        var isPlaying = false
        var position = 0L
        var lastUpdate = 0L
        var queue = mutableListOf<TrackInfo>()
        var revision = 0L
        var nextUserNum = 0
        var nextSugNum = 0
        var maxUsers = 100
        val removedUsers = mutableSetOf<String>()

        /** The host's actions with their answers, kept back while this is a list: a slow server. */
        var slowAnswers: MutableList<Pair<String, () -> Unit>>? = null

        inner class ClientConn : RoomTransport {
            var listener: RoomTransport.Listener? = null
            var userId: String = ""
            var username: String = ""
            var token: String = ""
            var inRoom: Boolean = false
            var open: Boolean = false

            override fun connect(url: String, listener: RoomTransport.Listener) {
                this.listener = listener
                open = true
                connections.add(this)
                listener.onOpen()
            }

            override fun send(bytes: ByteArray): Boolean {
                if (!open) return false
                handleClientFrame(this, bytes)
                return true
            }

            override fun close(code: Int, reason: String) {
                if (!open) return
                open = false
                connections.remove(this)
                listener?.onClosed(code, reason)
            }

            fun deliver(type: String, payload: Any?, reqId: Long = 0L) {
                if (!open) return
                listener?.onMessage(codec.encode(type, payload, reqId))
            }

            fun deliverRaw(bytes: ByteArray) {
                if (!open) return
                listener?.onMessage(bytes)
            }

            fun drop(code: Int = 1006) {
                open = false
                connections.remove(this)
                listener?.onClosed(code, "")
            }
        }

        val connections = mutableListOf<ClientConn>()
        val pendingJoins = linkedMapOf<String, ClientConn>()
        val sessions = linkedMapOf<String, Pair<String, String>>()

        fun newTransport(): ClientConn = ClientConn()

        private fun snapshotState(): RoomState {
            val users = connections.filter { it.inRoom }.map {
                UserInfo(it.userId, it.username, isHost = it.userId == hostId, isConnected = true)
            }
            return RoomState(
                roomCode = roomCode,
                hostId = hostId,
                users = users,
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                position = position,
                lastUpdate = lastUpdate,
                volume = 1f,
                queue = queue.toList(),
                revision = revision,
                settings = settings,
                ownerId = ownerId,
            )
        }

        private fun broadcast(type: String, payload: Any?) {
            for (c in connections.toList()) {
                if (c.inRoom) c.deliver(type, payload, 0L)
            }
        }

        private fun hostConn(): ClientConn? = connections.firstOrNull { it.inRoom && it.userId == hostId }

        private fun handleClientFrame(conn: ClientConn, bytes: ByteArray) {
            val env = codec.decodeEnvelope(bytes)
            val payload = codec.decodePayload(env.type, env.payload)
            val now = serverClockMs()
            when (env.type) {
                MessageTypes.CLIENT_CAPABILITIES -> {
                    conn.deliver(
                        MessageTypes.SERVER_CAPABILITIES,
                        ServerCapabilities(true, true, "test-1", ProtocolFeatures.supported, canHost = true),
                        env.requestId,
                    )
                }

                MessageTypes.PING -> {
                    val p = payload as PingPayload
                    conn.deliver(
                        MessageTypes.PONG,
                        PongPayload(p.clientTime, now, now, p.sequence, false, 0L, false),
                        env.requestId,
                    )
                }

                MessageTypes.CREATE_ROOM -> {
                    val p = payload as CreateRoomPayload
                    conn.userId = "u${++nextUserNum}"
                    conn.username = p.username
                    conn.token = "tok_${conn.userId}"
                    conn.inRoom = true
                    hostId = conn.userId
                    sessions[conn.token] = conn.userId to conn.username
                    conn.deliver(MessageTypes.ROOM_CREATED, RoomCreatedPayload(roomCode, conn.userId, conn.token), env.requestId)
                }

                MessageTypes.JOIN_ROOM -> {
                    val p = payload as JoinRoomPayload
                    if (p.roomCode != roomCode) {
                        conn.deliver(MessageTypes.ERROR, ErrorPayload("room_not_found", "not found"), env.requestId)
                        return
                    }
                    conn.userId = "u${++nextUserNum}"
                    conn.username = p.username
                    conn.token = "tok_${conn.userId}"
                    pendingJoins[conn.userId] = conn
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                    hostConn()?.deliver(
                        MessageTypes.JOIN_REQUEST,
                        JoinRequestPayload(conn.userId, conn.username, removedBefore = removedUsers.contains(conn.username)),
                    )
                }

                MessageTypes.APPROVE_JOIN -> {
                    val p = payload as ApproveJoinPayload
                    val guest = pendingJoins[p.userId]
                    if (guest == null) {
                        conn.deliver(MessageTypes.ERROR, ErrorPayload("join_request_not_found", ""), env.requestId)
                        return
                    }
                    if (connections.count { it.inRoom } >= maxUsers) {
                        conn.deliver(MessageTypes.ERROR, ErrorPayload("room_full", "full"), env.requestId)
                        return
                    }
                    pendingJoins.remove(p.userId)
                    guest.inRoom = true
                    sessions[guest.token] = guest.userId to guest.username
                    guest.deliver(MessageTypes.JOIN_APPROVED, JoinApprovedPayload(roomCode, guest.userId, guest.token, snapshotState()))
                    broadcast(MessageTypes.USER_JOINED, UserJoinedPayload(guest.userId, guest.username))
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.REJECT_JOIN -> {
                    val p = payload as RejectJoinPayload
                    val guest = pendingJoins.remove(p.userId)
                    guest?.deliver(MessageTypes.JOIN_REJECTED, JoinRejectedPayload("declined", "declined"))
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.KICK_USER -> {
                    val p = payload as KickUserPayload
                    val target = connections.firstOrNull { it.userId == p.userId }
                    if (target != null) {
                        removedUsers.add(target.username)
                        target.inRoom = false
                        target.deliver(MessageTypes.KICKED, KickedPayload("removed", "removed"))
                        broadcast(MessageTypes.USER_LEFT, UserLeftPayload(target.userId, target.username))
                    }
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.ROOM_SETTINGS -> {
                    val p = payload as RoomSettingsPayload
                    settings = p.settings ?: RoomSettings()
                    broadcast(MessageTypes.ROOM_SETTINGS, RoomSettingsPayload(settings))
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.LEAVE_ROOM -> {
                    val p = payload as? LeaveRoomPayload
                    if (p?.endForAll == true && conn.userId == hostId) {
                        broadcast(MessageTypes.KICKED, KickedPayload("ended", "ended"))
                        connections.forEach { it.inRoom = false }
                    } else {
                        conn.inRoom = false
                        broadcast(MessageTypes.USER_LEFT, UserLeftPayload(conn.userId, conn.username))
                    }
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.RECONNECT -> {
                    val p = payload as ReconnectPayload
                    val saved = sessions[p.sessionToken]
                    if (saved == null) {
                        conn.deliver(MessageTypes.ERROR, ErrorPayload("session_not_found", ""), env.requestId)
                        return
                    }
                    conn.userId = saved.first
                    conn.username = saved.second
                    conn.token = p.sessionToken
                    conn.inRoom = true
                    conn.deliver(
                        MessageTypes.RECONNECTED,
                        ReconnectedPayload(roomCode, conn.userId, snapshotState(), isHost = conn.userId == hostId),
                        env.requestId,
                    )
                }

                MessageTypes.PLAYBACK_ACTION -> {
                    val p = payload as PlaybackActionPayload
                    revision++
                    when (p.action) {
                        PlaybackActions.CHANGE_TRACK -> {
                            currentTrack = p.trackInfo
                            position = 0L
                            isPlaying = false
                            lastUpdate = now
                            if (p.replaceQueue || !p.queue.isNullOrEmpty()) {
                                queue = p.queue.orEmpty().toMutableList()
                            }
                        }

                        PlaybackActions.PLAY -> {
                            isPlaying = true
                            val base = p.position ?: position
                            val captured = p.capturedAtServerTime ?: now
                            position = base + (now - captured).coerceIn(0L, 30_000L)
                            lastUpdate = now
                        }

                        PlaybackActions.PAUSE -> {
                            isPlaying = false
                            position = p.position ?: position
                            lastUpdate = now
                        }

                        PlaybackActions.SEEK -> {
                            val base = p.position ?: position
                            val captured = p.capturedAtServerTime ?: now
                            position = base + if (isPlaying) (now - captured).coerceIn(0L, 30_000L) else 0L
                            lastUpdate = now
                        }

                        PlaybackActions.SYNC_QUEUE -> {
                            queue = p.queue.orEmpty().toMutableList()
                        }

                        PlaybackActions.UPDATE_TRACK -> {
                            currentTrack = p.trackInfo
                        }
                    }
                    val broadcastPayload = p.copy(
                        position = position,
                        serverTime = lastUpdate,
                        revision = revision,
                        queue = if (p.action in setOf(PlaybackActions.CHANGE_TRACK, PlaybackActions.SYNC_QUEUE)) queue.toList() else emptyList(),
                        originUserId = conn.userId,
                    )
                    broadcast(MessageTypes.SYNC_PLAYBACK, broadcastPayload)
                    val answer = { conn.deliver(MessageTypes.ACK, null, env.requestId) }
                    slowAnswers?.add(p.action to answer) ?: answer()
                }

                MessageTypes.SUGGEST_TRACK -> {
                    val p = payload as SuggestTrackPayload
                    val sugId = "sug_${++nextSugNum}"
                    val attributed = p.trackInfo.copy(suggestedBy = conn.username, addedBy = conn.userId)
                    conn.deliver(MessageTypes.SUGGESTION_SUBMITTED, SuggestionSubmittedPayload(sugId, attributed), env.requestId)
                    hostConn()?.deliver(MessageTypes.SUGGESTION_RECEIVED, SuggestionReceivedPayload(sugId, conn.userId, conn.username, attributed))
                }

                MessageTypes.APPROVE_SUGGESTION -> {
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.GUEST_ACTION -> {
                    val p = payload as GuestActionPayload
                    val isOwnRemove = p.action == GuestActions.REMOVE && queue.any { it.id == p.trackId && it.addedBy == conn.userId }
                    if (!settings.guestsControl && !isOwnRemove) {
                        conn.deliver(MessageTypes.ERROR, ErrorPayload("not_allowed", ""), env.requestId)
                        return
                    }
                    hostConn()?.deliver(MessageTypes.GUEST_ACTION, p.copy(userId = conn.userId, username = conn.username))
                    conn.deliver(MessageTypes.ACK, null, env.requestId)
                }

                MessageTypes.REQUEST_SYNC -> {
                    conn.deliver(
                        MessageTypes.SYNC_STATE,
                        SyncStatePayload(currentTrack, isPlaying, position, lastUpdate, queue.toList(), 1f, revision, null),
                        env.requestId,
                    )
                }
            }
        }
    }

    @Test
    fun `ten minute host and guest sync stays within fifty ms across changes seeks pauses and reconnect`() = runBlocking {
        var simTime = 1_798_632_000_000L
        var hostMono = 10_000L
        var guestMono = 310_000L

        val server = InMemoryRoomServer { simTime }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val hostStorage = MemoryStorage()
        val guestStorage = MemoryStorage()
        val hostPlayer = SimPlayback({ hostMono })
        val guestPlayer = SimPlayback({ guestMono }, startLatencyMs = 180L, seekLatencyMs = 70L)

        var hostCtrl: RoomHost? = null
        var guestCtrl: RoomGuest? = null

        val hostRoom = Room(
            address = "ws://127.0.0.1:18250/ws",
            scope = scope,
            hooks = object : RoomHooks {
                override fun onPlaybackBroadcast(action: String) = Unit
                override fun onRoleOrStateEntered() = Unit
                override fun onSuggestionReceived(suggestion: RoomSuggestion) { hostCtrl?.onSuggestion(suggestion) }
                override fun onGuestActionReceived(action: GuestActionPayload) { hostCtrl?.onGuestAction(action) }
                override fun onSuggestionRejected(track: TrackInfo?) = Unit
                override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
                override fun onRoomEnded(code: String) = Unit
            },
            storage = hostStorage,
            transportFactory = { server.newTransport() },
            nowMs = { hostMono },
            wallClockMs = { simTime },
            random = { 0.0 },
        )

        var guestConn: InMemoryRoomServer.ClientConn? = null
        val guestRoom = Room(
            address = "ws://127.0.0.1:18250/ws",
            scope = scope,
            hooks = object : RoomHooks {
                override fun onPlaybackBroadcast(action: String) { guestCtrl?.onPlaybackBroadcast(action) }
                override fun onRoleOrStateEntered() = Unit
                override fun onSuggestionReceived(suggestion: RoomSuggestion) = Unit
                override fun onGuestActionReceived(action: GuestActionPayload) = Unit
                override fun onSuggestionRejected(track: TrackInfo?) = Unit
                override fun readGuestPlaybackPosition(): Pair<String, Long>? = guestCtrl?.positionForPing()
                override fun onRoomEnded(code: String) = Unit
            },
            storage = guestStorage,
            transportFactory = { server.newTransport().also { guestConn = it } },
            nowMs = { guestMono },
            wallClockMs = { simTime },
            random = { 0.0 },
        )

        val tracks = List(6) { i ->
            TrackInfo(
                id = "spotify:track:000000000000000000000$i",
                title = "Track $i",
                artist = "Artist $i",
                duration = 150_000L,
            )
        }
        hostPlayer.loadLocal(tracks[0], tracks.drop(1), posMs = 5_000L, isPlaying = true)

        assertEquals("", hostRoom.create("Anna", openDoor = true))
        hostCtrl = RoomHost(hostRoom, hostPlayer, scope, nowMs = { hostMono })
        hostCtrl.start()
        hostCtrl.step()

        assertEquals("", guestRoom.join("K7QM2XWP", "Bo"))
        delay(20)
        assertEquals(RoomStage.IN_ROOM, guestRoom.stage.value)
        assertTrue(hostRoom.clock!!.isReady)
        assertTrue(guestRoom.clock!!.isReady)

        guestCtrl = RoomGuest(guestRoom, guestPlayer, RoomTrackResolver { it }, scope, nowMs = { guestMono })
        guestCtrl.start()

        val offsetsAfterWarmup = ArrayList<Long>(600)
        for (sec in 0 until 600) {
            simTime += 1_000L
            hostMono += 1_000L
            guestMono += 1_000L

            when (sec) {
                60 -> hostPlayer.seekTo(40_000L)
                120 -> hostPlayer.setPlaying(false)
                130 -> hostPlayer.setPlaying(true)
                200 -> hostPlayer.skipToNext()
                300 -> guestConn?.drop()
                302 -> guestRoom.hurry()
                420 -> hostPlayer.seekTo(90_000L)
                480 -> hostPlayer.skipToNext()
            }

            hostPlayer.advanceCheck()
            guestPlayer.advanceCheck()
            hostCtrl.step()
            guestCtrl.step()

            val settled = sec >= 4 &&
                sec !in 60..63 &&
                sec !in 120..133 &&
                sec !in 200..203 &&
                sec !in 300..305 &&
                sec !in 420..423 &&
                sec !in 480..483
            if (settled && hostPlayer.snapshot.value.isPlaying && guestRoom.isConnected) {
                val diff = abs(guestPlayer.currentHeardPositionMs() - hostPlayer.currentHeardPositionMs())
                offsetsAfterWarmup.add(diff)
            }
        }

        offsetsAfterWarmup.sort()
        assertTrue("Expected >500 samples, got ${offsetsAfterWarmup.size}", offsetsAfterWarmup.size > 500)
        val median = offsetsAfterWarmup[offsetsAfterWarmup.size / 2]
        val p95 = offsetsAfterWarmup[(offsetsAfterWarmup.size * 95) / 100]
        val max = offsetsAfterWarmup.last()
        val under50Pct = offsetsAfterWarmup.count { it <= 50L } * 100.0 / offsetsAfterWarmup.size

        assertTrue("p95=$p95 ms must be <= 50 ms (median=$median, max=$max, <=50ms=$under50Pct%)", p95 <= 50L)
        assertTrue("max=$max ms must never exceed 750 ms", max <= 750L)

        hostCtrl.stop()
        guestCtrl.stop()
        hostRoom.leave(endForAll = true)
        scope.cancel()
    }

    @Test
    fun `open door auto approves normal guests prompts removed guests and handles room full`() = runBlocking {
        var now = 1_000_000L
        val server = InMemoryRoomServer { now }
        server.maxUsers = 2
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val events = mutableListOf<RoomEvent>()

        val hostRoom = Room(
            address = "ws://127.0.0.1:18250/ws",
            scope = scope,
            hooks = noopHooks(),
            storage = MemoryStorage(),
            transportFactory = { server.newTransport() },
            nowMs = { now },
            wallClockMs = { now },
        )
        val evJob = scope.launch { hostRoom.events.collect { events.add(it) } }
        assertEquals("", hostRoom.create("Anna", openDoor = true))

        val g1 = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now }, wallClockMs = { now })
        assertEquals("", g1.join("K7QM2XWP", "Bo"))
        delay(20)
        assertEquals(RoomStage.IN_ROOM, g1.stage.value)
        assertTrue(events.none { it is RoomEvent.JoinRequestArrived })

        val boId = g1.myUserId
        hostRoom.kickUser(boId)
        delay(20)
        assertEquals(RoomStage.IDLE, g1.stage.value)

        val g1Again = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now }, wallClockMs = { now })
        assertEquals("", g1Again.join("K7QM2XWP", "Bo"))
        delay(20)
        assertEquals(RoomStage.ASKING, g1Again.stage.value)
        assertEquals(1, hostRoom.knocks.value.size)
        assertTrue(hostRoom.knocks.value.first().removedBefore)
        assertTrue(events.any { it is RoomEvent.JoinRequestArrived && it.request.removedBefore })

        assertEquals("", hostRoom.approveJoin(hostRoom.knocks.value.first().userId))
        assertEquals(RoomStage.IN_ROOM, g1Again.stage.value)

        val g2 = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now }, wallClockMs = { now })
        assertEquals("", g2.join("K7QM2XWP", "Cara"))
        delay(70)
        assertEquals(RoomStage.ASKING, g2.stage.value)
        assertTrue(events.any { it is RoomEvent.HostRoomFull })

        g1Again.leave()
        delay(70)
        assertEquals(RoomStage.IN_ROOM, g2.stage.value)

        evJob.cancel()
        hostRoom.leave(endForAll = true)
        scope.cancel()
    }

    @Test
    fun `fixed speed bit perfect output never alters speed and caps jumps at two per host action`() = runBlocking {
        var now = 1_000_000L
        val server = InMemoryRoomServer { now }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val hostPlayer = SimPlayback({ now })
        val dacGuestPlayer = SimPlayback({ now }, fixedSpeed = true)

        val hostRoom = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now })
        var guestCtrl: RoomGuest? = null
        val guestRoom = Room(
            "ws://127.0.0.1:18250/ws",
            scope,
            object : RoomHooks by noopHooks() {
                override fun onPlaybackBroadcast(action: String) { guestCtrl?.onPlaybackBroadcast(action) }
            },
            MemoryStorage(),
            { server.newTransport() },
            nowMs = { now },
        )

        val track = TrackInfo("spotify:track:4cOdK2wGLETKBW3PvgPWqT", "Song", "Artist", duration = 200_000L)
        hostPlayer.loadLocal(track, emptyList(), posMs = 10_000L, isPlaying = true)
        assertEquals("", hostRoom.create("Anna", openDoor = true))
        val hostCtrl = RoomHost(hostRoom, hostPlayer, scope, nowMs = { now })
        hostCtrl.start()
        hostCtrl.step()

        assertEquals("", guestRoom.join("K7QM2XWP", "Bo"))
        delay(20)
        guestCtrl = RoomGuest(guestRoom, dacGuestPlayer, RoomTrackResolver { it }, scope, nowMs = { now })
        guestCtrl.start()
        guestCtrl.step()

        dacGuestPlayer.seekCalls.clear()
        dacGuestPlayer.driftSpeedChanges.clear()
        repeat(3) {
            now += 2_000L
            dacGuestPlayer.forcePosition(hostPlayer.currentHeardPositionMs() - 400L)
            guestCtrl.step()
        }
        assertTrue("Fixed-speed output must never change playback speed", dacGuestPlayer.driftSpeedChanges.all { it == 1f })
        assertTrue("Fixed-speed output caps jumps at 2 per host action, got ${dacGuestPlayer.seekCalls.size}", dacGuestPlayer.seekCalls.size <= 2)

        hostCtrl.stop()
        guestCtrl.stop()
        hostRoom.leave(endForAll = true)
        scope.cancel()
    }

    /** The look of every second can come while the server has not answered yet. */
    @Test
    fun `a new song is told once also when the server answers late`() = runBlocking {
        val now = 1_000_000L
        val server = InMemoryRoomServer { now }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val player = SimPlayback({ now })
        val room = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now })
        val one = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val two = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 180_000L)
        player.loadLocal(one, listOf(two), posMs = 1_000L, isPlaying = true)
        assertEquals("", room.create("Anna"))
        val host = RoomHost(room, player, scope, nowMs = { now })
        host.start()

        val slow = mutableListOf<Pair<String, () -> Unit>>()
        server.slowAnswers = slow
        player.loadLocal(two, emptyList(), posMs = 0L, isPlaying = true)
        scope.launch { host.step() }
        var answered = 0
        while (answered < slow.size) slow[answered++].second()
        assertEquals(listOf(PlaybackActions.CHANGE_TRACK, PlaybackActions.PLAY), slow.map { it.first })

        host.stop()
        scope.cancel()
    }

    @Test
    fun `guest suggestions controls local pause ad pause missing track and ghost host work`() = runBlocking {
        var now = 1_000_000L
        val server = InMemoryRoomServer { now }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val hostPlayer = SimPlayback({ now })
        val guestPlayer = SimPlayback({ now })

        var hostCtrl: RoomHost? = null
        var guestCtrl: RoomGuest? = null

        val hostRoom = Room(
            "ws://127.0.0.1:18250/ws",
            scope,
            object : RoomHooks by noopHooks() {
                override fun onSuggestionReceived(suggestion: RoomSuggestion) { hostCtrl?.onSuggestion(suggestion) }
                override fun onGuestActionReceived(action: GuestActionPayload) { hostCtrl?.onGuestAction(action) }
            },
            MemoryStorage(),
            { server.newTransport() },
            nowMs = { now },
        )
        val guestRoom = Room(
            "ws://127.0.0.1:18250/ws",
            scope,
            object : RoomHooks by noopHooks() {
                override fun onPlaybackBroadcast(action: String) { guestCtrl?.onPlaybackBroadcast(action) }
            },
            MemoryStorage(),
            { server.newTransport() },
            nowMs = { now },
        )

        val t1 = TrackInfo("spotify:track:1111111111111111111111", "One", "A", duration = 180_000L)
        val t2 = TrackInfo("spotify:track:2222222222222222222222", "Two", "B", duration = 180_000L)
        val t3 = TrackInfo("spotify:track:3333333333333333333333", "Guest Song", "C", duration = 180_000L)
        hostPlayer.loadLocal(t1, listOf(t2), posMs = 1_000L, isPlaying = true)

        assertEquals("", hostRoom.create("Anna", openDoor = true))
        hostCtrl = RoomHost(hostRoom, hostPlayer, scope, nowMs = { now })
        hostCtrl.start()
        hostCtrl.step()

        assertEquals("", guestRoom.join("K7QM2XWP", "Bo"))
        delay(20)
        guestCtrl = RoomGuest(guestRoom, guestPlayer, RoomTrackResolver { it }, scope, nowMs = { now })
        guestCtrl.start()
        guestCtrl.step()

        assertEquals("", guestRoom.suggestTrack(t3))
        delay(200)
        assertTrue(hostRoom.state.value!!.queue.any { it.id == t3.id && it.suggestedBy == "Bo" })

        // A song that cannot play at the host is refused, not taken without a word.
        val unplayable = TrackInfo("spotify:track:4444444444444444444444", "Nowhere", "D", duration = 180_000L)
        hostPlayer.failTrackIds.add(unplayable.id)
        assertEquals("", guestRoom.suggestTrack(unplayable))
        delay(200)
        assertFalse(hostRoom.state.value!!.queue.any { it.id == unplayable.id })

        // The host's song loads for a moment, as after a seek: nobody stops for that, only for a long wait.
        hostPlayer.setLoading(true)
        hostCtrl.step()
        assertTrue(hostRoom.state.value!!.isPlaying)
        now += RoomRules.HOST_STALL_MS
        hostCtrl.step()
        assertFalse(hostRoom.state.value!!.isPlaying)
        hostPlayer.setLoading(false)
        hostCtrl.step()
        assertTrue(hostRoom.state.value!!.isPlaying)

        assertEquals("not_allowed", guestRoom.sendGuestAction(GuestActions.SEEK, t1.id, 30_000L))

        hostRoom.updateSettings(guestsControl = true)
        delay(20)
        assertEquals("", guestRoom.sendGuestAction(GuestActions.SEEK, t1.id, 30_000L))
        delay(20)
        assertEquals(30_000L, hostPlayer.currentHeardPositionMs())

        guestCtrl.pauseLocally()
        assertEquals(GuestAside.AWAY, guestCtrl.aside.value)
        assertFalse(guestPlayer.snapshot.value.isPlaying)
        assertTrue(hostPlayer.snapshot.value.isPlaying)
        now += 5_000L
        guestCtrl.rejoin()
        delay(20)
        assertEquals(GuestAside.FOLLOWING, guestCtrl.aside.value)
        assertTrue(guestPlayer.snapshot.value.isPlaying)

        hostPlayer.setAd(true)
        hostCtrl.step()
        assertFalse(hostRoom.state.value!!.isPlaying)
        hostPlayer.setAd(false)
        hostCtrl.step()
        assertTrue(hostRoom.state.value!!.isPlaying)

        val ghost = RoomGhostPlayback(
            RoomState("K7QM2XWP", "u2", currentTrack = t1.copy(duration = 5_000L), isPlaying = true, position = 4_000L, queue = listOf(t2)),
            initialPositionMs = 4_000L,
            nowMs = { now },
        )
        now += 2_000L
        ghost.tick()
        assertEquals(t2.id, ghost.snapshot.value.currentTrack?.id)

        hostCtrl.stop()
        guestCtrl.stop()
        hostRoom.leave(endForAll = true)
        scope.cancel()
    }

    @Test
    fun `damaged frames trigger sync and fatal close codes do not reconnect`() = runBlocking {
        var now = 1_000_000L
        val server = InMemoryRoomServer { now }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var endedCode: String? = null
        var guestConn: InMemoryRoomServer.ClientConn? = null

        val hostRoom = Room("ws://127.0.0.1:18250/ws", scope, noopHooks(), MemoryStorage(), { server.newTransport() }, nowMs = { now })
        val guestRoom = Room(
            "ws://127.0.0.1:18250/ws",
            scope,
            object : RoomHooks by noopHooks() {
                override fun onRoomEnded(code: String) { endedCode = code }
            },
            MemoryStorage(),
            { server.newTransport().also { guestConn = it } },
            nowMs = { now },
        )

        assertEquals("", hostRoom.create("Anna", openDoor = true))
        assertEquals("", guestRoom.join("K7QM2XWP", "Bo"))
        delay(20)
        assertEquals(RoomStage.IN_ROOM, guestRoom.stage.value)

        guestConn!!.deliverRaw(byteArrayOf(0x00, 0x01, 0xFF.toByte()))
        delay(20)
        assertEquals(RoomStage.IN_ROOM, guestRoom.stage.value)

        guestConn!!.drop(4001)
        delay(20)
        assertEquals("replaced", endedCode)
        assertEquals(RoomStage.IDLE, guestRoom.stage.value)

        hostRoom.leave(endForAll = true)
        scope.cancel()
    }

    @Test
    fun `room match preserves spotify uris computes hash without leaking paths and checks recording identity`() {
        val spotifySong = com.music.spotui.data.entity.SongsModel(
            id = 1,
            title = "Never Gonna Give You Up",
            album = "Whenever You Need Somebody",
            singer = "Rick Astley",
            coverUri = "https://i.scdn.co/image/ab67616d0000b273000000000000000000000001",
            url = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            spotifyTrackId = "4cOdK2wGLETKBW3PvgPWqT",
            explicit = false,
            durationMs = 213_573,
        )
        val wireSpotify = RoomMatch.toTrackInfo(spotifySong)
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT", wireSpotify.id)
        assertEquals(spotifySong.coverUri, wireSpotify.thumbnail)

        val localSong = com.music.spotui.data.entity.SongsModel(
            id = 2,
            title = "My Track",
            album = "My Album",
            singer = "My Artist",
            coverUri = "content://media/external/audio/albumart/99",
            url = "content://media/external/audio/media/12345",
            durationMs = 195_000,
        )
        val wireLocal = RoomMatch.toTrackInfo(localSong)
        assertTrue(wireLocal.id.startsWith("x:"))
        assertFalse(wireLocal.id.contains("content://"))
        assertNull(wireLocal.thumbnail)

        // An episode has the address that the app itself plays, there and back.
        val episode = TrackInfo("spotify:episode:4cOdK2wGLETKBW3PvgPWqT", "Episode", "Show", duration = 1_800_000L)
        val played = RoomMatch.toSongsModel(null, episode)!!
        assertEquals("episode:4cOdK2wGLETKBW3PvgPWqT", played.url)
        assertEquals(episode.id, RoomMatch.idOf(played))

        // A song without an address is described to the sources that can search.
        val described = RoomMatch.toSongsModel(null, wireLocal)!!
        assertTrue(com.music.spotui.additions.EngineSongs.isDescribed(described.url))
        assertNull(RoomMatch.toSongsModel(null, wireLocal.copy(artist = "")))

        val studio = TrackInfo("x:1", "Hello", "Adele", "25", duration = 295_000L, explicit = 1)
        val sameStudio = TrackInfo("x:2", "Hello", "Adele", "25", duration = 296_000L, explicit = 1)
        val liveVersion = TrackInfo("x:3", "Hello (Live)", "Adele", "Live", duration = 295_000L, explicit = 1)
        val wrongDuration = TrackInfo("x:4", "Hello", "Adele", "25", duration = 310_000L, explicit = 1)
        assertTrue(RoomMatch.isSameRecording(studio, sameStudio))
        assertFalse(RoomMatch.isSameRecording(studio, liveVersion))
        assertFalse(RoomMatch.isSameRecording(studio, wrongDuration))
    }

    private fun noopHooks(): RoomHooks = object : RoomHooks {
        override fun onPlaybackBroadcast(action: String) = Unit
        override fun onRoleOrStateEntered() = Unit
        override fun onSuggestionReceived(suggestion: RoomSuggestion) = Unit
        override fun onGuestActionReceived(action: GuestActionPayload) = Unit
        override fun onSuggestionRejected(track: TrackInfo?) = Unit
        override fun readGuestPlaybackPosition(): Pair<String, Long>? = null
        override fun onRoomEnded(code: String) = Unit
    }
}
