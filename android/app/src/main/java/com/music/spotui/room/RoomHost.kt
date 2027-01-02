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
 * Host publishing and temporary-host rules aligned with desktop/src/room/host.ts
 * and desktop/src/room/ghost.ts.
 */

package com.music.spotui.room

import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Observes the host's [RoomPlaybackPort] and reports track changes, play/pause, seeks, duration
 * updates, and queue updates to [Room]. Also batches incoming guest suggestions and executes
 * guest playback actions on the host player.
 */
class RoomHost(
    private val room: Room,
    private val playback: RoomPlaybackPort,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Reported(
        val trackId: String,
        val baseId: String,
        val durationMs: Long,
        val isPlaying: Boolean,
        val positionMs: Long,
        val reportedAtMs: Long,
    )

    private var active = false

    /** One look at a time: another one can come while the server still answers, and would tell the same song again. */
    private val oneStep = Mutex()
    private var watchJob: Job? = null
    private var pollJob: Job? = null
    private var suggestBatchJob: Job? = null
    private var reported: Reported? = null
    private var sentQueueIds: List<String> = emptyList()
    private var lastDriftSign: Int = 0
    private var startWaitBeganMs: Long = 0L
    private var stalledSinceMs: Long = 0L
    private var rateLimitUntilMs: Long = 0L
    private var repeatRound: Int = 0
    private var lastSeenTrackId: String = ""
    private var lastSeenPositionMs: Long = 0L
    private val pendingSuggestions = ArrayDeque<RoomSuggestion>()
    private val guestAttributionByBase = LinkedHashMap<String, Pair<String?, String?>>()

    val isRunning: Boolean get() = active

    /** Starts (or restarts after reconnect) publishing host playback state. */
    fun start() {
        reported = null
        sentQueueIds = emptyList()
        lastDriftSign = 0
        startWaitBeganMs = 0L
        stalledSinceMs = 0L
        if (!active) {
            active = true
            watchJob = scope.launch {
                playback.snapshot.collect {
                    if (active) step()
                }
            }
            pollJob = scope.launch {
                while (active) {
                    delay(POLL_MS)
                    if (active) {
                        playback.refreshSnapshot()
                        step()
                    }
                }
            }
        } else {
            scope.launch {
                if (active) {
                    playback.refreshSnapshot()
                    step()
                }
            }
        }
    }

    /** Stops observing and publishing. */
    fun stop() {
        active = false
        watchJob?.cancel()
        watchJob = null
        pollJob?.cancel()
        pollJob = null
        suggestBatchJob?.cancel()
        suggestBatchJob = null
        reported = null
        sentQueueIds = emptyList()
        pendingSuggestions.clear()
        guestAttributionByBase.clear()
    }

    /** Queues an incoming guest track suggestion and inserts batched arrivals behind earlier guest tracks. */
    fun onSuggestion(suggestion: RoomSuggestion) {
        if (!active) return
        pendingSuggestions.addLast(suggestion)
        if (suggestBatchJob?.isActive == true) return
        suggestBatchJob = scope.launch {
            delay(SUGGEST_BATCH_MS)
            flushSuggestions()
        }
    }

    /** Executes a server-verified guest_action on the host's player. */
    fun onGuestAction(action: GuestActionPayload) {
        if (!active) return
        val currentId = reported?.trackId
        val matchesCurrent = action.trackId.isNullOrEmpty() || action.trackId == currentId
        scope.launch {
            when (action.action) {
                GuestActions.PLAY -> if (matchesCurrent) playback.setPlaying(true)
                GuestActions.PAUSE -> if (matchesCurrent) playback.setPlaying(false)
                GuestActions.SEEK -> if (matchesCurrent) playback.seekTo(action.position.coerceAtLeast(0L))
                GuestActions.NEXT -> if (matchesCurrent) playback.skipToNext()
                GuestActions.PREVIOUS -> if (matchesCurrent) playback.skipToPrevious()
                GuestActions.REMOVE -> {
                    val target = action.trackId?.takeIf { it.isNotEmpty() && it != currentId } ?: return@launch
                    playback.removeTrackFromQueue(target)
                }

                GuestActions.MOVE -> {
                    val target = action.trackId?.takeIf { it.isNotEmpty() && it != currentId } ?: return@launch
                    playback.moveTrackInQueue(target, action.beforeId?.takeIf { it.isNotEmpty() })
                }
            }
        }
    }

    /** Runs one reconciliation tick against the local player snapshot. */
    suspend fun step() = oneStep.withLock { look() }

    private suspend fun look() {
        if (!active || !room.isHost || !room.isConnected) return
        val now = nowMs()
        if (now < rateLimitUntilMs) return

        val snap = playback.snapshot.value
        val rawTrack = snap.currentTrack

        // Advertisement or unavailable local content pauses the room until normal playback resumes.
        if (rawTrack == null || snap.isAdvertisement) {
            val prev = reported
            if (prev != null && prev.isPlaying) {
                sendPositionAction(PlaybackActions.PAUSE, prev.copy(isPlaying = false, positionMs = expectedPos(prev, now), reportedAtMs = now))
            }
            return
        }

        val heardPos = playback.currentHeardPositionMs().coerceAtLeast(0L)
        val effectiveTrackId = resolveTrackIdWithRepeat(rawTrack, heardPos, snap.isPlaying, snap.isRepeatOne)
        val prev = reported

        // New track (or repeat-one round rollover).
        if (prev == null || prev.trackId != effectiveTrackId) {
            val loading = snap.isPlaying && snap.readiness == RoomPlaybackReadiness.BUFFERING
            if (loading) {
                if (startWaitBeganMs == 0L) {
                    startWaitBeganMs = now
                    scope.launch {
                        delay(RoomRules.HOST_PLAY_WAIT_MS)
                        step()
                    }
                }
                if (now - startWaitBeganMs < RoomRules.HOST_PLAY_WAIT_MS) return
            }
            startWaitBeganMs = 0L
            publishTrackChange(rawTrack, effectiveTrackId, snap, heardPos, now)
            return
        }

        // Loading, as after every seek, is no pause: the others only stop when it takes long.
        val stalled = snap.readiness == RoomPlaybackReadiness.BUFFERING
        if (stalled) {
            if (stalledSinceMs == 0L) stalledSinceMs = now
            if (!prev.isPlaying || now - stalledSinceMs < RoomRules.HOST_STALL_MS) return
        } else {
            stalledSinceMs = 0L
        }

        val isPlayingNow = snap.isPlaying && !stalled
        if (isPlayingNow != prev.isPlaying) {
            val next = prev.copy(isPlaying = isPlayingNow, positionMs = heardPos, reportedAtMs = now)
            lastDriftSign = 0
            sendPositionAction(if (isPlayingNow) PlaybackActions.PLAY else PlaybackActions.PAUSE, next)
            syncQueueIfNeeded(snap, effectiveTrackId)
            return
        }

        // Position drift check (immediate past 300 ms, or two ticks past 40 ms).
        val drift = heardPos - expectedPos(prev, now)
        val absDrift = abs(drift)
        val driftSign = drift.sign
        val twoConsecutive = absDrift > RoomRules.HOST_DRIFT_REPORT_MS && driftSign == lastDriftSign && driftSign != 0
        lastDriftSign = if (absDrift > RoomRules.HOST_DRIFT_REPORT_MS) driftSign else 0

        if (absDrift > IMMEDIATE_SEEK_REPORT_MS || twoConsecutive) {
            lastDriftSign = 0
            sendPositionAction(PlaybackActions.SEEK, prev.copy(positionMs = heardPos, reportedAtMs = now))
            syncQueueIfNeeded(snap, effectiveTrackId)
            return
        }

        // Periodic 30 s heartbeat.
        if (now - prev.reportedAtMs >= RoomRules.HOST_HEARTBEAT_MS) {
            sendPositionAction(
                if (isPlayingNow) PlaybackActions.PLAY else PlaybackActions.PAUSE,
                prev.copy(isPlaying = isPlayingNow, positionMs = heardPos, reportedAtMs = now),
            )
        }

        // Actual audio duration update (> 400 ms different from catalog duration).
        val liveDuration = snap.durationMs.takeIf { it > 0L } ?: rawTrack.duration
        if (liveDuration > 0L && prev.durationMs > 0L && abs(liveDuration - prev.durationMs) > RoomRules.DURATION_UPDATE_THRESHOLD_MS) {
            val updated = rawTrack.copy(id = effectiveTrackId, duration = liveDuration)
            reported = prev.copy(durationMs = liveDuration)
            val err = room.sendHostPlaybackAction { seq ->
                PlaybackActionPayload(
                    action = PlaybackActions.UPDATE_TRACK,
                    trackId = effectiveTrackId,
                    trackInfo = updated,
                    hostSequence = seq,
                )
            }
            handleSendError(err)
        }

        syncQueueIfNeeded(snap, effectiveTrackId)
    }

    private suspend fun publishTrackChange(
        rawTrack: TrackInfo,
        effectiveTrackId: String,
        snap: LocalPlaybackSnapshot,
        heardPos: Long,
        now: Long,
    ) {
        val currentWithId = rawTrack.copy(
            id = effectiveTrackId,
            duration = snap.durationMs.takeIf { it > 0L } ?: rawTrack.duration,
        )
        val queueToSend = buildUpcomingQueue(snap, effectiveTrackId, currentWithId)
        val sendable = RoomRules.publishableQueue(queueToSend, RoomRules.MAX_SENT_QUEUE_TRACKS)
        val sendIds = sendable.map { it.id }

        // Check whether the server's already-known queue continues cleanly from this track.
        val at = sentQueueIds.indexOf(effectiveTrackId)
        val remaining = if (at >= 0) sentQueueIds.subList(at + 1, sentQueueIds.size) else null
        val continuesCleanly = remaining != null &&
            remaining.size >= sendIds.size / 2 &&
            remaining.size >= minOf(sendIds.size, RoomRules.REFILL_QUEUE_THRESHOLD) &&
            remaining.indices.all { i -> i < sendIds.size && sendIds[i] == remaining[i] }

        sentQueueIds = if (continuesCleanly && remaining != null) remaining else sendIds
        val changeErr = room.sendHostPlaybackAction { seq ->
            PlaybackActionPayload(
                action = PlaybackActions.CHANGE_TRACK,
                trackId = effectiveTrackId,
                trackInfo = currentWithId,
                queue = if (continuesCleanly) null else sendable,
                queueTitle = null, // Host playlist name stays private per shared.md.
                replaceQueue = !continuesCleanly,
                hostSequence = seq,
            )
        }
        if (handleSendError(changeErr)) return

        val playingNow = snap.isPlaying && snap.readiness != RoomPlaybackReadiness.BUFFERING
        val next = Reported(
            trackId = effectiveTrackId,
            baseId = RoomRules.bareId(rawTrack.id),
            durationMs = currentWithId.duration,
            isPlaying = playingNow,
            positionMs = heardPos,
            reportedAtMs = now,
        )
        reported = next
        lastDriftSign = 0
        sendPositionAction(if (playingNow) PlaybackActions.PLAY else PlaybackActions.PAUSE, next)
    }

    private suspend fun syncQueueIfNeeded(snap: LocalPlaybackSnapshot, currentTrackId: String) {
        val current = snap.currentTrack ?: return
        val upcoming = buildUpcomingQueue(snap, currentTrackId, current.copy(id = currentTrackId))
        val sendable = RoomRules.publishableQueue(upcoming, RoomRules.MAX_SENT_QUEUE_TRACKS)
        val ids = sendable.map { it.id }
        val samePrefix = sentQueueIds.size >= ids.size / 2 &&
            sentQueueIds.size == ids.size &&
            sentQueueIds.indices.all { i -> sentQueueIds[i] == ids[i] }
        if (samePrefix) return
        sentQueueIds = ids
        val err = room.sendHostPlaybackAction { seq ->
            PlaybackActionPayload(
                action = PlaybackActions.SYNC_QUEUE,
                queue = sendable,
                queueTitle = null,
                hostSequence = seq,
            )
        }
        handleSendError(err)
    }

    private suspend fun sendPositionAction(action: String, state: Reported) {
        reported = state
        val serverNow = room.clock?.takeIf { it.isReady }?.serverTimeNow()
        val capturedAt = serverNow?.let { it - (nowMs() - state.reportedAtMs).coerceAtLeast(0L) }
        val err = room.sendHostPlaybackAction { seq ->
            PlaybackActionPayload(
                action = action,
                trackId = state.trackId,
                position = state.positionMs.coerceAtLeast(0L),
                capturedAtServerTime = capturedAt?.takeIf { it > 0L },
                hostSequence = seq,
            )
        }
        handleSendError(err)
    }

    private suspend fun flushSuggestions() {
        val batch = ArrayList<RoomSuggestion>()
        while (pendingSuggestions.isNotEmpty()) batch.add(pendingSuggestions.removeFirst())
        if (batch.isEmpty() || !active) return
        val placed = HashSet<String>()
        for (suggestion in batch) {
            if (!playback.insertGuestTrack(suggestion.trackInfo)) continue
            placed.add(suggestion.id)
            val base = RoomRules.bareId(suggestion.trackInfo.id)
            guestAttributionByBase[base] = suggestion.trackInfo.suggestedBy to suggestion.trackInfo.addedBy
        }
        val snap = playback.snapshot.value
        val cur = reported?.trackId ?: snap.currentTrack?.id
        if (cur != null && snap.currentTrack != null) {
            val upcoming = buildUpcomingQueue(snap, cur, snap.currentTrack.copy(id = cur))
            val sendable = RoomRules.publishableQueue(upcoming, RoomRules.MAX_SENT_QUEUE_TRACKS)
            sentQueueIds = sendable.map { it.id }
            room.sendHostPlaybackAction { seq ->
                PlaybackActionPayload(
                    action = PlaybackActions.SYNC_QUEUE,
                    queue = sendable,
                    queueTitle = null,
                    hostSequence = seq,
                )
            }
        }
        for (suggestion in batch) {
            // A song this device added itself has no number: nobody waits for an answer.
            if (suggestion.id.isEmpty()) continue
            if (suggestion.id in placed) room.approveSuggestion(suggestion.id, placed = true) else room.rejectSuggestion(suggestion.id)
        }
    }

    private fun resolveTrackIdWithRepeat(
        track: TrackInfo,
        positionMs: Long,
        playing: Boolean,
        isRepeatOne: Boolean,
    ): String {
        val base = RoomRules.bareId(track.id)
        val duration = track.duration
        val restarted = base == lastSeenTrackId && playing && isRepeatOne &&
            positionMs < REPEAT_EDGE_MS && duration > REPEAT_EDGE_MS &&
            (duration - lastSeenPositionMs) < REPEAT_EDGE_MS
        if (base != lastSeenTrackId) {
            repeatRound = 0
        } else if (restarted) {
            repeatRound = (repeatRound + 1) and 1
        }
        lastSeenTrackId = base
        lastSeenPositionMs = positionMs
        return if (repeatRound == 1) "$base#2" else base
    }

    private fun buildUpcomingQueue(
        snap: LocalPlaybackSnapshot,
        currentTrackId: String,
        currentTrack: TrackInfo,
    ): List<TrackInfo> {
        val used = hashSetOf(currentTrackId)
        val result = ArrayList<TrackInfo>(snap.upcomingQueue.size + 1)
        // Repeat-one: place the same song first in the queue with an alternating copy ID.
        if (snap.isRepeatOne) {
            val nextCopyId = RoomRules.freeTrackId(currentTrack.id, used)
            result.add(currentTrack.copy(id = nextCopyId))
        }
        for (raw in snap.upcomingQueue) {
            val id = RoomRules.freeTrackId(raw.id, used)
            val base = RoomRules.bareId(raw.id)
            val attr = guestAttributionByBase[base]
            result.add(
                raw.copy(
                    id = id,
                    suggestedBy = raw.suggestedBy ?: attr?.first,
                    addedBy = raw.addedBy ?: attr?.second,
                ),
            )
        }
        return result
    }

    private fun expectedPos(prev: Reported, now: Long): Long =
        prev.positionMs + if (prev.isPlaying) (now - prev.reportedAtMs).coerceAtLeast(0L) else 0L

    private fun handleSendError(errorCode: String): Boolean {
        if (errorCode.isEmpty()) return false
        if (errorCode == "rate_limited") {
            reported = null
            sentQueueIds = emptyList()
            rateLimitUntilMs = nowMs() + RATE_LIMIT_COOLDOWN_MS
            return true
        }
        // What did not arrive is told again once the connection is back.
        if (errorCode == "not_connected" || errorCode == "no_track" || errorCode == "queue_too_large" || errorCode == "queue_full") {
            reported = null
            sentQueueIds = emptyList()
            return true
        }
        return false
    }

    private companion object {
        const val POLL_MS = 1_000L
        const val IMMEDIATE_SEEK_REPORT_MS = 300L
        const val SUGGEST_BATCH_MS = 150L
        const val RATE_LIMIT_COOLDOWN_MS = 2_000L
        const val REPEAT_EDGE_MS = 3_000L
    }
}

/**
 * Headless playback stand used when this device leads temporarily for an absent host (or while a
 * promoted host is paused/away). Advances the room queue strictly by clock and track durations
 * without touching the listener's own audio player, matching desktop/src/room/ghost.ts.
 */
class RoomGhostPlayback(
    initialState: RoomState,
    initialPositionMs: Long,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : RoomPlaybackPort {
    private val tracks = ArrayList<TrackInfo>().apply {
        initialState.currentTrack?.let(::add)
        addAll(initialState.queue)
    }
    private val history = ArrayDeque<TrackInfo>()
    private var playing: Boolean = initialState.isPlaying && tracks.isNotEmpty()
    private var anchorPosMs: Long = initialPositionMs.coerceAtLeast(0L)
    private var anchorAtMs: Long = nowMs()

    private val _snapshot = MutableStateFlow(buildSnapshot())
    override val snapshot: StateFlow<LocalPlaybackSnapshot> = _snapshot.asStateFlow()

    override fun currentHeardPositionMs(): Long {
        advanceIfDue()
        return currentPos()
    }

    override fun currentSpeed(): Float = 1f

    override suspend fun playRoomTrack(
        track: TrackInfo,
        upcoming: List<TrackInfo>,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        tracks.clear()
        tracks.add(track)
        tracks.addAll(upcoming)
        put(startPositionMs, playWhenReady)
        emit()
        return true
    }

    override suspend fun replaceUpcomingQueue(upcoming: List<TrackInfo>) {
        if (tracks.isEmpty()) return
        val first = tracks.first()
        tracks.clear()
        tracks.add(first)
        tracks.addAll(upcoming)
        emit()
    }

    override suspend fun setPlaying(playing: Boolean) {
        advanceIfDue()
        put(currentPos(), playing && tracks.isNotEmpty())
        emit()
    }

    override suspend fun seekTo(positionMs: Long) {
        advanceIfDue()
        put(positionMs, playing)
        emit()
    }

    override fun setDriftSpeed(speed: Float) = Unit

    override suspend fun skipToNext() {
        advanceIfDue()
        if (tracks.size > 1) stepForward(0L)
        emit()
    }

    override suspend fun skipToPrevious() {
        advanceIfDue()
        if (currentPos() < PREVIOUS_RESTART_MS && history.isNotEmpty()) {
            tracks.add(0, history.removeLast())
        }
        put(0L, playing)
        emit()
    }

    override suspend fun moveTrackInQueue(trackId: String, beforeId: String?) {
        val fromIndex = tracks.indexOfFirst { it.id == trackId }
        if (fromIndex <= 0) return
        val moving = tracks.removeAt(fromIndex)
        val insertAt = if (beforeId.isNullOrEmpty()) {
            tracks.size
        } else {
            tracks.indexOfFirst { it.id == beforeId }.takeIf { it > 0 } ?: tracks.size
        }
        tracks.add(insertAt, moving)
        emit()
    }

    override suspend fun removeTrackFromQueue(trackId: String) {
        val idx = tracks.indexOfFirst { it.id == trackId }
        if (idx > 0) {
            tracks.removeAt(idx)
            emit()
        }
    }

    override suspend fun insertGuestTrack(track: TrackInfo): Boolean {
        val used = tracks.mapTo(HashSet()) { it.id }
        val unique = track.copy(id = RoomRules.freeTrackId(track.id, used))
        val lastGuest = tracks.indexOfLast { !it.addedBy.isNullOrEmpty() }
        val insertAt = if (lastGuest >= 1) lastGuest + 1 else minOf(1, tracks.size)
        tracks.add(insertAt, unique)
        emit()
        return true
    }

    override fun enterRoomMode(isHost: Boolean) = Unit
    override fun leaveRoomMode(playsOther: Boolean) = Unit

    fun tick() {
        if (advanceIfDue()) emit()
    }

    private fun currentPos(): Long =
        anchorPosMs + if (playing) (nowMs() - anchorAtMs).coerceAtLeast(0L) else 0L

    private fun put(pos: Long, isPlaying: Boolean) {
        anchorPosMs = pos.coerceAtLeast(0L)
        playing = isPlaying
        anchorAtMs = nowMs()
    }

    private fun advanceIfDue(): Boolean {
        var changed = false
        while (playing && tracks.isNotEmpty()) {
            val dur = tracks.first().duration.takeIf { it > 0L } ?: DEFAULT_DURATION_MS
            val over = currentPos() - dur
            if (over < 0L) break
            changed = true
            if (tracks.size < 2) {
                put(dur, false)
                break
            }
            stepForward(over)
        }
        return changed
    }

    private fun stepForward(startPos: Long) {
        if (tracks.isEmpty()) return
        history.addLast(tracks.removeAt(0))
        while (history.size > MAX_HISTORY) history.removeFirst()
        put(startPos, playing)
    }

    private fun emit() {
        _snapshot.value = buildSnapshot()
    }

    private fun buildSnapshot(): LocalPlaybackSnapshot {
        val cur = tracks.firstOrNull()
        return LocalPlaybackSnapshot(
            currentTrack = cur,
            isPlaying = playing,
            positionMs = currentPos(),
            durationMs = cur?.duration ?: 0L,
            upcomingQueue = if (tracks.size > 1) tracks.subList(1, tracks.size).toList() else emptyList(),
            readiness = RoomPlaybackReadiness.READY,
        )
    }

    private companion object {
        const val DEFAULT_DURATION_MS = 240_000L
        const val PREVIOUS_RESTART_MS = 3_000L
        const val MAX_HISTORY = 50
    }
}
