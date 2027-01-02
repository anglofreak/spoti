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
 * Adapted from
 * PixelPlayer (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/abloop/AbLoopController.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.abloop

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.radio.RadioDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the loop needs from the app's player. Main thread. */
interface AbLoopPlayer {
    /** The player whose sound is heard, or null when there is none. */
    val presentedPlayer: Player?

    /** The song that [player] plays and can move in, or null while that is not settled. */
    fun songOf(player: Player): String?

    /** The heard position; a seek that is still being carried out counts already. */
    fun positionOf(player: Player): Long

    /** The length of the song in milliseconds, or [androidx.media3.common.C.TIME_UNSET] / <= 0 when unknown. */
    fun durationOf(player: Player): Long = player.duration

    /** The loop's own jump from B, at [fromMs], back to [positionMs]. */
    fun jump(player: Player, fromMs: Long, positionMs: Long)

    /** The loop was switched on or off. */
    fun setLooping(active: Boolean)

    /** No point is set any more: the song changed, or the loop was ended. */
    fun ended()
}

/**
 * Runs the A-B repeat on the player whose sound is heard. Instead of polling, it schedules one
 * main-thread check for the moment playback should reach B (scaled by speed) and reschedules
 * on every play/pause, seek, speed change and player swap. The loop ends when the song changes.
 *
 * Main-thread only, like the players.
 */
class AbLoopController(
    private val engine: AbLoopPlayer,
    private val scheduleDelayed: (Long, Runnable) -> Unit,
    private val cancelScheduled: (Runnable) -> Unit,
) {
    private val _markers = MutableStateFlow<AbLoopMarkers?>(null)

    /** Markers for seek bars; compare [AbLoopMarkers.mediaId] with the song on screen. */
    val markers: StateFlow<AbLoopMarkers?> = _markers.asStateFlow()

    private val check = Runnable { reschedule() }
    private var observedPlayer: Player? = null
    private var passedB = false
    private var seekingToLoopStart = false
    private var consecutiveNoProgressSeeks = 0
    private var onRestartInterrupted: () -> Unit = {}

    /**
     * True from the loop's own jump back to A until the player goes on from there. The buffering
     * and play-state events in between are part of one uninterrupted play. A seek, another song, a
     * pause or a stall ends it early, which is passed on to the callback of [attach].
     */
    var isRestarting = false
        private set

    /** [isRestarting] just ended; [listener] tells the callback once all events of the change are out. */
    private var restartEnded = false

    private fun endRestart() {
        if (!isRestarting) return
        isRestarting = false
        restartEnded = true
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            endRestart()
            // A song that is started again, for example after a lost connection, has no name yet here.
            val song = observedPlayer?.let(engine::songOf)
            if (song != null && song != _markers.value?.mediaId) clear() else reschedule()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = reschedule()

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = reschedule()

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (seekingToLoopStart) return
            when (reason) {
                Player.DISCONTINUITY_REASON_SEEK,
                Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK && !isLoopSeek(oldPosition, newPosition)) {
                        endRestart()
                    }
                    val end = _markers.value?.endMs
                    passedB = end != null && newPosition.positionMs > end
                }
                // The song repeats from its start, so B lies ahead again.
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> passedB = false
            }
            reschedule()
        }

        // Runs after every listener got the single events of a change, so all of them see the
        // same isRestarting for it.
        override fun onEvents(player: Player, events: Player.Events) {
            val isRebuffering = player.playbackState == Player.STATE_BUFFERING &&
                player.playWhenReady &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (!isRebuffering) endRestart()
            if (!restartEnded) return
            restartEnded = false
            if (!player.isPlaying) onRestartInterrupted()
        }
    }

    /**
     * Starts following the presented player. [onRestartInterrupted] runs when something else (a
     * pause, lost audio focus, an error, a seek, another song) ended [isRestarting] while the
     * player was not playing, which [isRestarting] had hidden until then.
     */
    fun attach(onRestartInterrupted: () -> Unit = {}) {
        this.onRestartInterrupted = onRestartInterrupted
        playerChanged()
    }

    /** Another player may be the presented one now. */
    fun playerChanged() {
        engine.presentedPlayer?.let(::observe)
    }

    fun detach() {
        cancelScheduled(check)
        observedPlayer?.removeListener(listener)
        observedPlayer = null
        isRestarting = false
        restartEnded = false
        onRestartInterrupted = {}
        _markers.value = null
    }

    /**
     * The listener asked for [positionMs]. Some sources load the song again for a seek, which the
     * player then does not report as one.
     */
    fun noteSeek(positionMs: Long) {
        if (seekingToLoopStart) return
        endRestart()
        val end = _markers.value?.endMs
        passedB = end != null && positionMs > end
    }

    /** Whether the song is kept from reaching its end. */
    fun holdsSong(): Boolean = _markers.value?.isLooping == true && !passedB

    /** Whether a seek event is the loop's own jump back to A. */
    fun isLoopSeek(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo): Boolean =
        isRestarting &&
            oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
            newPosition.positionMs == _markers.value?.startMs

    /** Marks A at the current position. False when nothing loopable is playing. */
    fun markA(): Boolean {
        val player = observedPlayer ?: return false
        val mediaId = loopableMediaId(player) ?: return false
        update(AbLoop.markA(_markers.value, mediaId, engine.positionOf(player)))
        return true
    }

    /** Marks B at the current position. False without an A on this song or too close to it. */
    fun markB(): Boolean {
        val player = observedPlayer ?: return false
        val mediaId = loopableMediaId(player) ?: return false
        val next = AbLoop.markB(_markers.value, mediaId, engine.positionOf(player), engine.durationOf(player)) ?: return false
        update(next)
        return true
    }

    /**
     * Jumps back to A when the loop is holding the song and the player reached its end before
     * the scheduled check ran (for example at high speed or with long output latency).
     */
    fun jumpBackIfHolding(): Boolean {
        if (!holdsSong()) return false
        val markers = _markers.value ?: return false
        val endMs = markers.endMs ?: return false
        val player = engine.presentedPlayer ?: return false
        if (player !== observedPlayer) return false
        if (loopableMediaId(player) != markers.mediaId) return false
        cancelScheduled(check)
        isRestarting = true
        seekingToLoopStart = true
        try {
            engine.jump(player, endMs, markers.startMs)
        } finally {
            seekingToLoopStart = false
        }
        scheduleDelayed(MIN_POST_SEEK_CHECK_MS, check)
        return true
    }

    /** Takes B away, so the song goes on; A stays. */
    fun clearB() = update(_markers.value?.copy(endMs = null))

    fun clear() = update(null)

    private fun loopableMediaId(player: Player): String? {
        val mediaId = engine.songOf(player) ?: return null
        if (RadioDirectory.isRadio(mediaId)) return null
        if (player.isCurrentMediaItemLive || !player.isCurrentMediaItemSeekable) return null
        return mediaId
    }

    private fun update(markers: AbLoopMarkers?) {
        _markers.value = markers
        consecutiveNoProgressSeeks = 0
        // Leaving audio offload can seek to where the song is, which after marking B is just past it.
        engine.setLooping(markers?.isLooping == true)
        passedB = false
        reschedule()
        if (markers == null) engine.ended()
    }

    private fun observe(player: Player) {
        if (observedPlayer === player) return
        observedPlayer?.removeListener(listener)
        observedPlayer = player
        isRestarting = false
        restartEnded = false
        player.addListener(listener)
        val song = engine.songOf(player)
        val markers = _markers.value
        if (markers != null && song != null && song != markers.mediaId) clear() else reschedule()
    }

    internal fun reschedule() {
        if (seekingToLoopStart) return
        cancelScheduled(check)
        val markers = _markers.value ?: return
        val player = engine.presentedPlayer ?: return
        if (player !== observedPlayer) {
            observe(player)
            return
        }
        if (!player.isPlaying) return
        // While it is not settled what the player holds, the next event decides.
        if (engine.songOf(player) == null) return
        val mediaId = loopableMediaId(player)
        if (mediaId != markers.mediaId) {
            clear()
            return
        }
        val endMs = markers.endMs
        when (
            val action = AbLoop.decide(
                markers = markers,
                positionMs = engine.positionOf(player),
                speed = player.playbackParameters.speed,
                passedB = passedB,
            )
        ) {
            AbLoopAction.Idle -> {
                consecutiveNoProgressSeeks = 0
            }
            is AbLoopAction.SeekTo -> {
                isRestarting = true
                seekingToLoopStart = true
                try {
                    engine.jump(player, endMs ?: action.positionMs, action.positionMs)
                } finally {
                    seekingToLoopStart = false
                }
                val afterSeekMs = engine.positionOf(player)
                if (endMs != null && afterSeekMs >= endMs - AbLoop.EARLY_FIRE_TOLERANCE_MS) {
                    consecutiveNoProgressSeeks++
                    if (consecutiveNoProgressSeeks >= MAX_NO_PROGRESS_SEEKS) {
                        Log.w(TAG, "A-B loop ended: a seek to ${action.positionMs} ms did not move before B ($endMs ms)")
                        clear()
                    } else {
                        scheduleDelayed(NO_PROGRESS_BACKOFF_MS, check)
                    }
                } else {
                    consecutiveNoProgressSeeks = 0
                    scheduleDelayed(MIN_POST_SEEK_CHECK_MS, check)
                }
            }
            // Skipping silence moves the position faster than the clock, so only then the look
            // comes earlier: playback could be far past B otherwise.
            is AbLoopAction.CheckAfter -> {
                consecutiveNoProgressSeeks = 0
                val skipsSilence = (player as? ExoPlayer)?.skipSilenceEnabled == true
                scheduleDelayed(if (skipsSilence) action.delayMs.coerceAtMost(MAX_CHECK_DELAY_MS) else action.delayMs, check)
            }
        }
    }

    private companion object {
        const val TAG = "AbLoopController"
        const val MAX_CHECK_DELAY_MS = 5_000L
        const val MIN_POST_SEEK_CHECK_MS = 20L
        const val NO_PROGRESS_BACKOFF_MS = 100L
        const val MAX_NO_PROGRESS_SEEKS = 3
    }
}
