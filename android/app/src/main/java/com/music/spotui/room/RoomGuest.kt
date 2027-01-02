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
 * Guest synchronization rules adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/ListenTogetherManager.kt)
 * and aligned with desktop/src/room/guest.ts.
 */

package com.music.spotui.room

import kotlin.math.abs
import kotlin.math.roundToLong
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

/** Whether this guest is currently following the room or paused/missing locally. */
enum class GuestAside {
    FOLLOWING,
    AWAY,
    MISSING,
}

/**
 * Keeps a guest's [RoomPlaybackPort] aligned with [Room]: resolves non-Spotify tracks, prepares
 * upcoming songs, applies learned seek lead times, smoothly corrects 12..750 ms drift with
 * +/-1.5% pitch-preserved speed nudges (or capped jumps past 250 ms for bit-perfect / USB DAC),
 * plays the host's own file where it is shared, keeps a new song silent until it is in time,
 * and pauses locally when the user pauses, a call arrives, or a track is unavailable.
 */
class RoomGuest(
    private val room: Room,
    private val playback: RoomPlaybackPort,
    private val resolver: RoomTrackResolver,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sound: RoomSharedSound? = null,
    private val onSyncSample: ((offsetMs: Long, heardMs: Long, roomMs: Long, speed: Float, rttMs: Long) -> Unit)? = null,
) {
    private enum class MoveKind { NONE, START, NEXT, SEEK, NEAR }

    private val _aside = MutableStateFlow(GuestAside.FOLLOWING)
    val aside: StateFlow<GuestAside> = _aside.asStateFlow()

    private val _missingIds = MutableStateFlow<Set<String>>(emptySet())
    val missingIds: StateFlow<Set<String>> = _missingIds.asStateFlow()

    /** Signed offset in ms (local heard position minus room canonical position), or null. */
    @Volatile
    var lastOffsetMs: Long? = null
        private set

    private var active = false

    /** One pass at a time: a broadcast can arrive while an earlier pass still looks a song up. */
    private val oneStep = Mutex()

    /** The listener picked other music and is asked whether to leave; the player is left alone meanwhile. */
    private var held = false
    private var pollJob: Job? = null
    private var endStopJob: Job? = null
    private var activeTrackId: String = ""
    private var activeResolvedId: String = ""
    private var heardTrackId: String = ""
    private var triedAgainId: String = ""
    private var lastTrackChangeAtMs: Long = Long.MIN_VALUE / 4
    private var lastMoveAtMs: Long = Long.MIN_VALUE / 4
    private var lastMoveKind: MoveKind = MoveKind.NONE
    private var lastCompareAtMs: Long = Long.MIN_VALUE / 4
    private var lastDriftSign: Int = 0
    private var currentSpeed: Float = 1f
    private var speedDirection: Int = 0
    private var fixedJumpKey: String = ""
    private var fixedJumpCount: Int = 0
    private var secondJumpDone: Boolean = false
    private var lastNearMissSign: Int = 0
    private var startLeadMs: Double = 220.0
    private var seekLeadMs: Double = 90.0
    private var nearLeadMs: Double = 45.0
    private val learnedKinds = HashSet<MoveKind>()
    private val resolvedCache = HashMap<String, TrackInfo?>()
    private val failedTrackIds = HashSet<String>()
    /** The rows that the player was given last, or null when another list may have taken their place. */
    private var lastSubmittedQueueIds: List<String>? = null
    private var naturalEndWaitTrackId: String = ""
    private var naturalEndWaitUntilMs: Long = Long.MIN_VALUE / 4

    /** The song plays silently until it is in time. [silentSinceMs] is when it began to run, or 0. */
    private var silent = false
    private var silentSinceMs = 0L
    private var soundWaitTrackId: String = ""
    private var soundWaitUntilMs = 0L
    private var stuckSinceMs = 0L

    val isRunning: Boolean get() = active

    /** Starts following the room. When [startAway] is true, stays silent until [rejoin]. */
    fun start(startAway: Boolean = false) {
        if (active) return
        active = true
        _aside.value = if (startAway) GuestAside.AWAY else GuestAside.FOLLOWING
        pollJob = scope.launch {
            while (active) {
                step()
                var waited = 0L
                do {
                    delay(CLOSE_POLL_MS)
                    waited += CLOSE_POLL_MS
                } while (waited < POLL_MS && !looksClosely())
            }
        }
    }

    /** Something is being corrected or waited for, so a second would be too long until the next look. */
    private fun looksClosely(): Boolean =
        silent || currentSpeed != 1f || lastDriftSign != 0 || soundWaitUntilMs != 0L

    /** Looks at the room now: the host has said something that the song may have waited for. */
    fun wake() {
        scope.launch { if (active) step() }
    }

    /** Stops following and resets drift speed back to 1.0x. */
    fun stop() {
        active = false
        pollJob?.cancel()
        pollJob = null
        endStopJob?.cancel()
        endStopJob = null
        resetSpeed()
        letHear()
        soundWaitUntilMs = 0L
        held = false
        activeTrackId = ""
        activeResolvedId = ""
        heardTrackId = ""
        triedAgainId = ""
        lastOffsetMs = null
        lastSubmittedQueueIds = null
        naturalEndWaitTrackId = ""
        naturalEndWaitUntilMs = Long.MIN_VALUE / 4
        resolvedCache.clear()
        failedTrackIds.clear()
        _missingIds.value = emptySet()
        _aside.value = GuestAside.FOLLOWING
    }

    /** Called by [Room] whenever a playback broadcast or sync_state arrives. */
    fun onPlaybackBroadcast(action: String) {
        if (!active) return
        lastCompareAtMs = Long.MIN_VALUE / 4
        if (action == PlaybackActions.CHANGE_TRACK) {
            lastTrackChangeAtMs = nowMs()
            val newId = room.state.value?.currentTrack?.id
            if (newId != null && failedTrackIds.remove(newId)) {
                publishMissing()
            }
        }
        scope.launch { if (active) step() }
    }

    /** Pauses the room for this guest alone (pause tap, call, headset unplugged, other device). */
    fun pauseLocally() {
        if (!active || _aside.value == GuestAside.AWAY) return
        _aside.value = GuestAside.AWAY
        resetSpeed()
        letHear()
        lastOffsetMs = null
        endStopJob?.cancel()
        scope.launch { playback.setPlaying(false) }
    }

    /** Rejoins the live room position after being paused locally, or tries a song again that could not play. */
    fun rejoin() {
        if (!active) return
        held = false
        activeTrackId = ""
        triedAgainId = ""
        lastSubmittedQueueIds = null
        room.state.value?.currentTrack?.let { if (failedTrackIds.remove(it.id)) publishMissing() }
        _aside.value = GuestAside.FOLLOWING
        lastCompareAtMs = Long.MIN_VALUE / 4
        scope.launch { if (active) step() }
    }

    /** Leaves the player alone until [release] or [rejoin]: the listener is asked whether to leave. */
    fun hold() {
        held = active
        letHear()
    }

    /** The listener stays. The list they had picked took the room's place in the queue, so that is put back. */
    fun release() {
        if (!active || !held) return
        held = false
        activeTrackId = ""
        scope.launch { if (_aside.value == GuestAside.AWAY) showPaused() else step() }
    }

    private suspend fun showPaused() = oneStep.withLock {
        val state = room.state.value ?: return@withLock
        val resolved = state.currentTrack?.let { resolveTrack(it) } ?: return@withLock
        val upcoming = resolveUpcoming(state.queue)
        if (!active || held || _aside.value != GuestAside.AWAY) return@withLock
        playback.playRoomTrack(resolved, upcoming, room.livePositionMs(state), playWhenReady = false)
    }

    /** Whether the player is where the room is, so that it can lead from here without anybody noticing. */
    fun isWithRoom(): Boolean {
        if (!active || held || _aside.value != GuestAside.FOLLOWING) return false
        val state = room.state.value ?: return false
        val track = state.currentTrack ?: return true
        val snap = playback.snapshot.value
        if (!isOn(snap, track.id, activeResolvedId) || snap.isPlaying != state.isPlaying || snap.isAdvertisement) return false
        return snap.readiness == RoomPlaybackReadiness.READY &&
            abs(playback.currentHeardPositionMs() - room.livePositionMs(state)) <= RoomRules.DRIFT_MAX_NUDGE_MS
    }

    /** Current heard position for ping drift reporting, or null when not actively following. */
    fun positionForPing(): Pair<String, Long>? {
        if (!active || _aside.value != GuestAside.FOLLOWING) return null
        val snap = playback.snapshot.value
        val trackId = room.state.value?.currentTrack?.id ?: return null
        if (!snap.isPlaying || snap.readiness != RoomPlaybackReadiness.READY || !isOn(snap, trackId, activeResolvedId)) return null
        return trackId to playback.currentHeardPositionMs().coerceAtLeast(0L)
    }

    /** Runs one reconciliation pass comparing the local player to the room state. */
    suspend fun step() = oneStep.withLock { follow() }

    private suspend fun follow() {
        if (!active || held || _aside.value == GuestAside.AWAY) return
        val asked = room.state.value ?: return
        // Looking a song up can take a while, so it comes before the player and the room are read.
        val resolved = asked.currentTrack?.takeUnless { it.id in failedTrackIds }?.let { resolveTrack(it) }
        val upcomingResolved = if (resolved != null) resolveUpcoming(asked.queue) else emptyList()
        playback.refreshSnapshot()
        val snap = playback.snapshot.value
        val state = room.state.value ?: return
        // Whatever changed meanwhile has asked for a step of its own.
        if (!active || held || _aside.value == GuestAside.AWAY ||
            state.currentTrack?.id != asked.currentTrack?.id || state.queue !== asked.queue
        ) {
            return
        }

        // During a local ad, let the ad finish and rejoin automatically afterwards.
        if (snap.isAdvertisement) return

        // While disconnected from the server, keep playing from the known queue without nudging.
        if (!room.isConnected) {
            resetSpeed()
            letHear()
            endStopJob?.cancel()
            return
        }

        val track = state.currentTrack
        if (track == null) {
            silence(snap)
            return
        }

        val now = nowMs()
        // Wait up to 500 ms for the immediate 'play' following 'change_track' so gapless playback never stutters.
        if (!state.isPlaying && (now - lastTrackChangeAtMs) < RoomRules.GAPLESS_PLAY_WAIT_MS) {
            return
        }

        if (resolved == null) {
            miss(snap)
            return
        }

        val onRightTrack = isOn(snap, track.id, resolved.id)
        // A stream that broke off while the song was paused is opened again by the first Play.
        val gaveUp = onRightTrack && snap.readiness == RoomPlaybackReadiness.FAILED && triedAgainId == track.id
        if (gaveUp ||
            !onRightTrack && activeTrackId == track.id && heardTrackId != track.id && !isAhead(state, snap)
        ) {
            // The player gave the song up, or went past it without a sound. Asking again would repeat that every second.
            failedTrackIds.add(track.id)
            publishMissing()
            miss(snap)
            return
        }
        if (_aside.value == GuestAside.MISSING) {
            _aside.value = GuestAside.FOLLOWING
            // A listener who now leads the room is no guest any more.
            if (!active) return
        }

        // The rows after another song are not the room's, so they are only replaced behind the right one.
        if (onRightTrack && !playback.isTransitioningBetweenTracks()) pushUpcomingIfChanged(upcomingResolved, snap)

        if (!state.isPlaying) {
            handlePausedRoom(state, track, resolved, upcomingResolved, snap, onRightTrack, now)
            return
        }

        if (!onRightTrack) {
            if (isAhead(state, snap)) return
            startTrack(state, track, resolved, upcomingResolved, snap, now)
            return
        }
        if (snap.isPlaying && snap.readiness == RoomPlaybackReadiness.READY) heardTrackId = track.id

        // Player reached the new track on its own (e.g., natural end of previous track).
        naturalEndWaitTrackId = ""
        if (activeTrackId != track.id) {
            val wasFollowingAnother = activeTrackId.isNotEmpty()
            activeTrackId = track.id
            activeResolvedId = resolved.id
            if (wasFollowingAnother) markMove(MoveKind.NEXT, now)
        }

        // The same song goes over to the host's file; what its new player says means nothing until then.
        if (playback.isTransitioningBetweenTracks()) {
            markMove(MoveKind.NEAR, now)
            return
        }
        giveUpWhenStuck(track, snap, now)

        // Right track is loaded: ensure playing unless waiting at the end of a shorter copy.
        if (!snap.isPlaying && snap.readiness != RoomPlaybackReadiness.BUFFERING) {
            val roomPos = room.livePositionMs(state)
            val localDur = snap.durationMs.takeIf { it > 0L } ?: resolved.duration
            val localPos = playback.currentHeardPositionMs()
            val waitingAtShorterEnd = localDur > 0L &&
                (localDur - localPos) < (RoomRules.GUEST_END_WAIT_MARGIN_MS + STOP_EARLY_MS) &&
                roomPos > localPos
            if (waitingAtShorterEnd) return
            if (snap.readiness == RoomPlaybackReadiness.FAILED) triedAgainId = track.id
            if (abs(roomPos - localPos) > RESUME_SEEK_THRESHOLD_MS) {
                markMove(MoveKind.SEEK, now)
                keepSilent()
                playback.seekTo((roomPos + seekLeadMs.roundToLong()).coerceAtLeast(0L))
            }
            playback.setPlaying(true)
            return
        }

        // Schedule end-of-track wait if our copy ends earlier than the host's or next track is missing.
        scheduleShorterEndStop(state, snap, upcomingResolved)

        if (snap.readiness != RoomPlaybackReadiness.READY) return
        if (silent) {
            // A way in which a song starts can have set the volume itself.
            playback.setSilent(true)
            if (silentSinceMs == 0L) silentSinceMs = now
            if (now - silentSinceMs < SHORT_SETTLE_MS) return
            if (now - silentSinceMs > SILENT_MS) letHear()
        } else if (playback.takeSharedSound()) {
            markMove(MoveKind.NEAR, now)
            return
        }
        val settleMs = if (lastMoveKind == MoveKind.NEXT || lastMoveKind == MoveKind.NEAR) SHORT_SETTLE_MS else FULL_SETTLE_MS
        if ((now - lastMoveAtMs) < settleMs) return
        if (room.clock?.isReady != true) return
        if ((now - lastCompareAtMs) < (if (looksClosely()) CLOSE_POLL_MS else POLL_MS) - 50L) return
        lastCompareAtMs = now

        val targetPos = room.livePositionMs(state)
        val heardPos = playback.currentHeardPositionMs().coerceAtLeast(0L)
        val off = heardPos - targetPos
        lastOffsetMs = off
        if (silent && abs(off) <= HEARD_WITHIN_MS) letHear()
        onSyncSample?.invoke(off, heardPos, targetPos, currentSpeed, room.clock?.bestRoundTripMs ?: 0L)

        val effectiveEnd = minOf(
            track.duration.takeIf { it > 0L } ?: Long.MAX_VALUE,
            snap.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE,
        )
        if (effectiveEnd != Long.MAX_VALUE && (effectiveEnd - targetPos < END_GUARD_MS || effectiveEnd - heardPos < END_GUARD_MS)) {
            return
        }

        val fixedSpeed = playback.isFixedSpeedOutput()
        val moveKind = lastMoveKind
        // A jump past what is loaded makes the source start again, and the song falls behind once more.
        val justMoved = moveKind != MoveKind.NONE && (now - lastMoveAtMs) < LOAD_WAIT_MS
        if (justMoved && off < -RoomRules.START_JUMP_THRESHOLD_MS && -off < NEAR_JUMP_THRESHOLD_MS &&
            playback.loadedAheadMs() < -off + LOAD_SPARE_MS
        ) {
            return
        }
        val firstLearned = learnFromLanding(moveKind, off)

        // Reset per-host-action jump counters whenever track or host timestamp changes.
        val actionKey = "${track.id}:${state.lastUpdate}"
        if (fixedJumpKey != actionKey) {
            fixedJumpKey = actionKey
            fixedJumpCount = 0
            secondJumpDone = false
        }

        // Right after a start or skip, correct > 60 ms immediately with one jump (and a second if > 150 ms).
        val postStartJump = (moveKind == MoveKind.START || moveKind == MoveKind.NEXT || moveKind == MoveKind.SEEK) &&
            abs(off) > RoomRules.START_JUMP_THRESHOLD_MS
        val missedNearJump = moveKind == MoveKind.NEAR &&
            abs(off) > RoomRules.SECOND_JUMP_THRESHOLD_MS && !secondJumpDone
        if (missedNearJump) secondJumpDone = true

        if ((postStartJump || missedNearJump || silent || (firstLearned && abs(off) > RoomRules.START_JUMP_THRESHOLD_MS)) &&
            (!fixedSpeed || fixedJumpCount < RoomRules.MAX_FIXED_SPEED_JUMPS_PER_ACTION)
        ) {
            performJump(state, off, fixedSpeed, now)
            return
        }

        // Active speed nudge: stop once within 5 ms or crossed zero; otherwise update speed smoothly.
        if (!fixedSpeed && currentSpeed != 1f) {
            if (abs(off) < RoomRules.DRIFT_STOP_NUDGE_MS || off.sign != speedDirection) {
                resetSpeed()
            } else if (abs(off) <= RoomRules.DRIFT_MAX_NUDGE_MS) {
                val delta = (-off / RoomRules.DRIFT_NUDGE_HORIZON_MS)
                    .coerceIn(-RoomRules.DRIFT_MAX_SPEED_DELTA, RoomRules.DRIFT_MAX_SPEED_DELTA)
                applySpeed(1f + delta)
                return
            }
        }

        val decision = driftCorrection(
            currentPositionMs = heardPos,
            targetPositionMs = targetPos,
            isPlaying = true,
            clockSynchronized = true,
            fixedSpeed = fixedSpeed,
            currentlyAdjusting = currentSpeed != 1f,
        )

        // Require two consecutive readings in the same direction for small drifts to ignore player jitter.
        val isSmallDrift = abs(off) in RoomRules.DRIFT_START_NUDGE_MS..RoomRules.DRIFT_MAX_NUDGE_MS
        val driftSign = off.sign
        val firstReading = isSmallDrift && driftSign != lastDriftSign
        lastDriftSign = if (abs(off) >= RoomRules.DRIFT_START_NUDGE_MS) driftSign else 0
        if (firstReading && decision is DriftCorrection.Soft) return

        when (decision) {
            DriftCorrection.None -> resetSpeed()
            is DriftCorrection.Soft -> {
                speedDirection = driftSign
                applySpeed(decision.speed)
            }

            is DriftCorrection.Seek -> {
                if (!fixedSpeed || fixedJumpCount < RoomRules.MAX_FIXED_SPEED_JUMPS_PER_ACTION) {
                    performJump(state, off, fixedSpeed, now)
                }
            }
        }
    }

    private suspend fun handlePausedRoom(
        state: RoomState,
        track: TrackInfo,
        resolved: TrackInfo,
        upcoming: List<TrackInfo>,
        snap: LocalPlaybackSnapshot,
        onRightTrack: Boolean,
        now: Long,
    ) {
        silence(snap)
        if (!onRightTrack) {
            begin(track, resolved, upcoming, snap, state.position, plays = false, now)
        } else if (abs(playback.currentHeardPositionMs() - state.position) > RoomRules.DRIFT_MAX_NUDGE_MS &&
            (now - lastMoveAtMs) > FULL_SETTLE_MS
        ) {
            markMove(MoveKind.SEEK, now)
            playback.seekTo(state.position)
        }
    }

    private suspend fun startTrack(
        state: RoomState,
        track: TrackInfo,
        resolved: TrackInfo,
        upcoming: List<TrackInfo>,
        snap: LocalPlaybackSnapshot,
        now: Long,
    ) {
        endStopJob?.cancel()
        val livePos = room.livePositionMs(state)
        val prepared = playback.hasPreparedNextTrack(resolved.id) && livePos < NEXT_GAPLESS_WINDOW_MS
        // If this track is already prepared as the next gapless track and room just started it, skip smoothly.
        if (prepared) {
            // When the current song is already at or past its natural end, wait briefly for the
            // player's own track transition so we do not skip a second time and jump one song too far.
            val localDur = snap.durationMs
            val localPos = playback.currentHeardPositionMs()
            val left = localDur - localPos
            val atNaturalEnd = snap.isPlaying && localDur > 0L && left <= NATURAL_END_WAIT_MS
            if (atNaturalEnd) {
                if (naturalEndWaitTrackId != track.id) {
                    naturalEndWaitTrackId = track.id
                    val waitMs = (left.coerceAtLeast(0L) + NATURAL_END_GRACE_MS).coerceAtMost(NATURAL_END_MAX_WAIT_MS)
                    naturalEndWaitUntilMs = now + waitMs
                    scope.launch {
                        delay(waitMs)
                        if (active) step()
                    }
                    return
                }
                if (now < naturalEndWaitUntilMs) {
                    return
                }
            }
        }
        if (waitsForSound(track, now)) {
            silence(snap)
            return
        }
        if (prepared) {
            naturalEndWaitTrackId = ""
            activeTrackId = track.id
            activeResolvedId = resolved.id
            heardTrackId = ""
            markMove(MoveKind.NEXT, now)
            playback.skipToNext()
            if (isOn(playback.snapshot.value, track.id, resolved.id)) return
        }
        naturalEndWaitTrackId = ""
        begin(track, resolved, upcoming, snap, livePos + startLeadMs.roundToLong(), plays = true, now)
    }

    /** Whether the host has still to say if its file can be played, and the song waits for that. */
    private fun waitsForSound(track: TrackInfo, now: Long): Boolean {
        val asked = sound?.takeIf { it.undecided(track.id) }
        if (asked == null) {
            soundWaitUntilMs = 0L
            return false
        }
        if (soundWaitTrackId != track.id || soundWaitUntilMs == 0L) {
            soundWaitTrackId = track.id
            soundWaitUntilMs = now + SOUND_WAIT_MS
        }
        if (now < soundWaitUntilMs) return true
        soundWaitUntilMs = 0L
        asked.goOnWithout(track.id)
        return false
    }

    /** A file of the host that does not arrive is left for the own sources. */
    private fun giveUpWhenStuck(track: TrackInfo, snap: LocalPlaybackSnapshot, now: Long) {
        if (snap.readiness != RoomPlaybackReadiness.BUFFERING) {
            stuckSinceMs = 0L
        } else if (stuckSinceMs == 0L) {
            stuckSinceMs = now
        } else if (now - stuckSinceMs > STUCK_MS) {
            stuckSinceMs = now
            sound?.giveUp(track.id)
        }
    }

    private fun keepSilent() {
        // An output that takes the sound as it is has no volume to turn down.
        if (playback.isFixedSpeedOutput()) return
        silent = true
        silentSinceMs = 0L
        playback.setSilent(true)
    }

    private fun letHear() {
        if (!silent) return
        silent = false
        playback.setSilent(false)
    }

    private suspend fun begin(
        track: TrackInfo,
        resolved: TrackInfo,
        upcoming: List<TrackInfo>,
        snap: LocalPlaybackSnapshot,
        positionMs: Long,
        plays: Boolean,
        now: Long,
    ) {
        activeTrackId = track.id
        activeResolvedId = resolved.id
        heardTrackId = ""
        stuckSinceMs = 0L
        markMove(MoveKind.START, now)
        if (plays) keepSilent()
        lastSubmittedQueueIds = upcoming.map { it.id }
        if (playback.playRoomTrack(resolved, upcoming, positionMs.coerceAtLeast(0L), playWhenReady = plays)) return
        failedTrackIds.add(track.id)
        publishMissing()
        miss(snap)
    }

    /** The room's song cannot play here: silence until its next one. */
    private suspend fun miss(snap: LocalPlaybackSnapshot) {
        _aside.value = GuestAside.MISSING
        silence(snap)
    }

    private suspend fun silence(snap: LocalPlaybackSnapshot) {
        resetSpeed()
        lastOffsetMs = null
        if (snap.isPlaying || snap.readiness == RoomPlaybackReadiness.BUFFERING) playback.setPlaying(false)
        letHear()
    }

    private fun isOn(snap: LocalPlaybackSnapshot, trackId: String, resolvedId: String): Boolean {
        val current = snap.currentTrack?.id ?: return false
        return RoomRules.bareId(current) == RoomRules.bareId(resolvedId) || activeTrackId == trackId && activeResolvedId == current
    }

    /** The player reached the end of the song a moment before the host and plays the room's next one already. */
    private fun isAhead(state: RoomState, snap: LocalPlaybackSnapshot): Boolean {
        val next = state.queue.firstOrNull() ?: return false
        val duration = state.currentTrack?.duration ?: 0L
        if (!snap.isPlaying || duration <= 0L || RoomRules.bareId(snap.currentTrack?.id.orEmpty()) != RoomRules.bareId(next.id)) return false
        val left = duration - room.livePositionMs(state)
        return left <= 0L || left < AHEAD_MS && playback.currentHeardPositionMs() < AHEAD_MS
    }

    private suspend fun performJump(state: RoomState, off: Long, fixedSpeed: Boolean, now: Long) {
        if (fixedSpeed) fixedJumpCount++
        val kind = if (abs(off) < NEAR_JUMP_THRESHOLD_MS) MoveKind.NEAR else MoveKind.SEEK
        val lead = if (kind == MoveKind.NEAR) nearLeadMs else seekLeadMs
        markMove(kind, now)
        val target = (room.livePositionMs(state) + lead.roundToLong()).coerceAtLeast(0L)
        playback.seekTo(target)
    }

    private fun learnFromLanding(kind: MoveKind, off: Long): Boolean {
        lastMoveKind = MoveKind.NONE
        if (kind == MoveKind.NONE || kind == MoveKind.NEXT || abs(off) > MAX_LEAD_MS) return false
        // One short jump that missed is chance; one that missed by far has a slow source.
        if (kind == MoveKind.NEAR && abs(off) in RoomRules.SECOND_JUMP_THRESHOLD_MS + 1..RoomRules.DRIFT_MAX_NUDGE_MS) {
            val s = off.sign
            val firstOutlier = s != lastNearMissSign
            lastNearMissSign = s
            if (firstOutlier) return false
        } else {
            lastNearMissSign = 0
        }
        val first = learnedKinds.add(kind)
        val weight = if (first) 1.0 else 0.5
        when (kind) {
            MoveKind.START -> startLeadMs = (startLeadMs - off * weight).coerceIn(0.0, MAX_LEAD_MS.toDouble())
            MoveKind.SEEK -> seekLeadMs = (seekLeadMs - off * weight).coerceIn(0.0, MAX_LEAD_MS.toDouble())
            MoveKind.NEAR -> nearLeadMs = (nearLeadMs - off * weight).coerceIn(0.0, MAX_LEAD_MS.toDouble())
            MoveKind.NONE, MoveKind.NEXT -> Unit
        }
        return first
    }

    private fun scheduleShorterEndStop(state: RoomState, snap: LocalPlaybackSnapshot, upcoming: List<TrackInfo>) {
        endStopJob?.cancel()
        val roomDur = state.currentTrack?.duration ?: 0L
        val localDur = snap.durationMs.takeIf { it > 0L } ?: 0L
        val nextMissing = state.queue.isNotEmpty() && upcoming.firstOrNull()?.let {
            RoomRules.bareId(it.id) != RoomRules.bareId(state.queue.first().id)
        } != false
        val shorterCopy = localDur > 0L && roomDur > 0L && (roomDur - localDur) > RoomRules.GUEST_END_WAIT_MARGIN_MS
        if (!shorterCopy && !nextMissing) return
        if (!snap.isPlaying || localDur <= 0L) return
        val remaining = localDur - playback.currentHeardPositionMs() - STOP_EARLY_MS
        if (remaining > 2 * POLL_MS) return
        val expectedTrackId = state.currentTrack?.id
        endStopJob = scope.launch {
            if (remaining > 0L) delay(remaining)
            if (active && _aside.value == GuestAside.FOLLOWING && room.state.value?.currentTrack?.id == expectedTrackId) {
                playback.setPlaying(false)
            }
        }
    }

    private fun markMove(kind: MoveKind, now: Long) {
        resetSpeed()
        lastDriftSign = 0
        lastCompareAtMs = Long.MIN_VALUE / 4
        lastMoveKind = kind
        lastMoveAtMs = now
    }

    private fun applySpeed(speed: Float) {
        // Quantize to 0.001 steps to avoid noisy playback parameter churn.
        val delta = (abs(speed - 1f) * 1000f).roundToLong().coerceAtLeast(1L) / 1000f
        val quantized = if (speed < 1f) 1f - delta else 1f + delta
        if (quantized != currentSpeed) {
            currentSpeed = quantized
            playback.setDriftSpeed(quantized)
        }
    }

    private fun resetSpeed() {
        if (currentSpeed != 1f) {
            currentSpeed = 1f
            speedDirection = 0
            playback.setDriftSpeed(1f)
        }
    }

    private suspend fun resolveTrack(track: TrackInfo): TrackInfo? {
        if (RoomRules.spotifyAddressOf(track.id) != null) return track
        val key = RoomRules.bareId(track.id)
        if (resolvedCache.containsKey(key)) return resolvedCache[key]
        val found = try {
            resolver.resolve(track)
        } catch (_: Exception) {
            null
        }
        resolvedCache[key] = found
        publishMissing()
        return found
    }

    private suspend fun resolveUpcoming(queue: List<TrackInfo>): List<TrackInfo> {
        // Look up the first 6 non-Spotify entries ahead so gapless transitions stay ready.
        var lookups = 0
        for (item in queue) {
            if (lookups >= LOOKAHEAD_RESOLVES) break
            if (RoomRules.spotifyAddressOf(item.id) == null) {
                resolveTrack(item)
                lookups++
            }
        }
        val out = ArrayList<TrackInfo>(minOf(queue.size, RoomRules.MAX_SENT_QUEUE_TRACKS))
        for (item in queue.take(RoomRules.MAX_SENT_QUEUE_TRACKS)) {
            if (failedTrackIds.contains(item.id)) continue
            val resolved = if (RoomRules.spotifyAddressOf(item.id) != null) {
                item
            } else {
                val key = RoomRules.bareId(item.id)
                if (!resolvedCache.containsKey(key)) break
                resolvedCache[key]
            }
            if (resolved != null) out.add(resolved)
        }
        return out
    }

    private suspend fun pushUpcomingIfChanged(upcoming: List<TrackInfo>, snap: LocalPlaybackSnapshot) {
        val ids = upcoming.map { it.id }
        if (ids == lastSubmittedQueueIds) return
        lastSubmittedQueueIds = ids
        // After its own step to the next song the player has the right rows already.
        if (snap.upcomingQueue.map { RoomRules.bareId(it.id) } == ids.map(RoomRules::bareId)) return
        playback.replaceUpcomingQueue(upcoming)
    }

    private fun publishMissing() {
        val next = HashSet<String>()
        for ((key, value) in resolvedCache) {
            if (value == null) next.add(key)
        }
        for (id in failedTrackIds) next.add(RoomRules.bareId(id))
        if (next != _missingIds.value) _missingIds.value = next
    }

    private companion object {
        const val POLL_MS = 1_000L

        /** How often the distance is looked at while it is being corrected. */
        const val CLOSE_POLL_MS = 250L

        /** A new song is heard once it is this close, or after [SILENT_MS]. */
        const val HEARD_WITHIN_MS = 30L
        const val SILENT_MS = 2_500L

        /** How long a song waits for the host's word about its file. */
        const val SOUND_WAIT_MS = 3_000L
        const val STUCK_MS = 5_000L
        const val FULL_SETTLE_MS = 700L
        const val SHORT_SETTLE_MS = 300L
        const val RESUME_SEEK_THRESHOLD_MS = 50L
        const val NEXT_GAPLESS_WINDOW_MS = 1_500L
        const val NEAR_JUMP_THRESHOLD_MS = 5_000L
        const val END_GUARD_MS = 400L
        const val AHEAD_MS = 3_000L
        const val LOAD_WAIT_MS = 8_000L
        const val LOAD_SPARE_MS = 1_000L
        const val NATURAL_END_WAIT_MS = 400L
        const val NATURAL_END_GRACE_MS = 350L
        const val NATURAL_END_MAX_WAIT_MS = 750L
        const val STOP_EARLY_MS = 120L
        const val MAX_LEAD_MS = 2_000L
        const val LOOKAHEAD_RESOLVES = 6
    }
}
