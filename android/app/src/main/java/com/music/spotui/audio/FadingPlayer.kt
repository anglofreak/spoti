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
 * Copied from
 * PixelPlayer (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/service/player/FadingPlayer.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt), with two changes: a play within the fade to a pause rises from
 * the volume it finds, and [FadingPlayer.finish] brings a running fade to its end at once.
 */
package com.music.spotui.audio

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The length of a fade in milliseconds. */
const val DEFAULT_PLAY_PAUSE_FADE_DURATION_MS = 500

/**
 * A running play or pause ramp of [FadingPlayer].
 *
 * @param toPause the ramp goes down and ends in a pause that is already decided.
 * @param settledVolume where the volume belongs, and returns to when the ramp is over.
 */
data class PlayPauseFade(val toPause: Boolean, val settledVolume: Float)

/**
 * Wraps the session-facing player so play/pause ramp the volume over a short fade instead
 * of cutting the audio hard.
 *
 * The fade target is captured from the inner player at fade start: a crossfade sets the volume
 * directly on the engine's players (not through this wrapper), so tracking only wrapper-side
 * [setVolume] calls would lose the level it ended at. [setVolume] during a fade, for example by
 * ReplayGain, moves the target and leaves the ramp alone, and [getVolume] reports that settled
 * volume rather than the transient mid-ramp value.
 *
 * A pause is reported as soon as its fade starts, not when the engine player stops at the
 * end of it. Controllers show a pause optimistically; a session that went on reporting
 * "playing" for the length of the fade overwrote that, so the pause button answered half a
 * second late and a second tap inside the fade paused again instead of resuming.
 *
 * [fadeDurationMsProvider] supplies the length of the fade to a pause or to play from the user's
 * preferences; it is read on every play/pause so a change applies without rebuilding the session
 * player. A duration of 0 disables that fade: the call goes straight to the engine player at the
 * settled volume, with no ramp and no synthetic state reporting. [stop] never fades, whatever the
 * duration: callers clear the media items right after it, so it has to take effect at once,
 * and it cuts short any play/pause fade still running.
 *
 * [onFadeChanged] tells the engine about the ramp, from before its first volume step until
 * after its last one: the raw player still plays then, and holds volumes nobody chose.
 *
 * [onPlaybackParametersRequested] runs before a speed or pitch reaches the inner player, which
 * may refuse it without telling anyone while it plays through audio offload.
 *
 * [onPauseOrStopRequested] runs before a pause/stop reaches the inner player. During a
 * crossfade the session presents only one of the engine's two players, so the engine
 * needs the heads-up to end the crossfade and silence the other player; otherwise
 * the track the session does not present keeps sounding after the pause. It runs first
 * so a volume the engine restores is the one the pause fade then ramps down from.
 *
 * [onPlayRequested] runs before a play ramp picks its target volume, so a crossfade that is
 * still settling can finish first.
 */
@OptIn(UnstableApi::class)
class FadingPlayer(
    val innerPlayer: Player,
    private val scope: CoroutineScope,
    private val fadeDurationMsProvider: (toPause: Boolean) -> Int = { DEFAULT_PLAY_PAUSE_FADE_DURATION_MS },
    private val onFadeChanged: (PlayPauseFade?) -> Unit = {},
    private val onPlaybackParametersRequested: (PlaybackParameters) -> Unit = {},
    private val onPauseOrStopRequested: () -> Unit = {},
    private val onPlayRequested: () -> Unit = {},
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) : ForwardingPlayer(innerPlayer) {

    private var fadeJob: Job? = null
    private var fade: PlayPauseFade? = null
    private val listeners = LinkedHashSet<Player.Listener>()

    /** True during the synchronous inner-player pause at the end of a pause fade. */
    var isCompletingPause: Boolean = false
        private set

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
        super.removeListener(listener)
    }

    val isFadingToPause: Boolean get() = fade?.toPause == true

    override fun getPlayWhenReady(): Boolean = !isFadingToPause && super.getPlayWhenReady()

    override fun isPlaying(): Boolean = !isFadingToPause && super.isPlaying()

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady) onPauseOrStopRequested()
        if (playWhenReady && isFadingToPause) {
            // The engine player is still playing, so it would ignore this and the fade
            // would go on to pause it.
            play()
        } else {
            super.setPlayWhenReady(playWhenReady)
        }
    }

    /**
     * Starts, redirects or ends the fade and tells listeners what that changes in the reported
     * state. The engine player emits nothing here: it keeps playing until a pause fade ends, and
     * never stopped if the fade is cut short.
     */
    private fun setFade(newFade: PlayPauseFade?) {
        if (fade == newFade) return
        val playWhenReadyBefore = playWhenReady
        val isPlayingBefore = isPlaying
        fade = newFade
        onFadeChanged(newFade)
        val playWhenReadyNow = playWhenReady
        val isPlayingNow = isPlaying
        if (playWhenReadyBefore == playWhenReadyNow && isPlayingBefore == isPlayingNow) return
        for (listener in listeners.toList()) {
            if (playWhenReadyBefore != playWhenReadyNow) {
                listener.onPlayWhenReadyChanged(
                    playWhenReadyNow,
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                )
            }
            if (isPlayingBefore != isPlayingNow) {
                listener.onIsPlayingChanged(isPlayingNow)
            }
        }
    }

    override fun setVolume(volume: Float) {
        val runningFade = fade
        if (runningFade == null) {
            super.setVolume(volume)
        } else {
            setFade(runningFade.copy(settledVolume = volume))
        }
    }

    override fun getVolume(): Float = fade?.settledVolume ?: super.getVolume()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        onPlaybackParametersRequested(playbackParameters)
        super.setPlaybackParameters(playbackParameters)
    }

    override fun setPlaybackSpeed(speed: Float) = setPlaybackParameters(playbackParameters.withSpeed(speed))

    override fun play() {
        if (playWhenReady) {
            // Playing or about to: a play fade under way goes on, and nothing else needs one.
            super.play()
            return
        }
        onPlayRequested()
        val fadeDurationMs = fadeDurationMsProvider(false).coerceAtLeast(0)
        val settledVolume = volume
        cancelJob()
        if (fadeDurationMs == 0 || !scope.isActive) {
            // A pause fade cut short here has left the volume partway down, and with the
            // fade disabled there is no ramp to bring it back up.
            runCatching { super.setVolume(settledVolume) }
            setFade(null)
            super.play()
            return
        }

        // A pause fade that is turned round goes up again from where it is.
        val startVolume = if (innerPlayer.isPlaying) innerPlayer.volume.coerceAtMost(settledVolume) else 0f
        setFade(PlayPauseFade(toPause = false, settledVolume = settledVolume))
        super.setVolume(startVolume)
        super.play()

        val startedAt = nowMs()
        fadeJob = scope.launch(Dispatchers.Main) {
            val job = coroutineContext[Job]
            try {
                val stepTime = fadeDurationMs.toLong() / FADE_STEPS
                for (i in 1..FADE_STEPS) {
                    val elapsed = (nowMs() - startedAt).coerceAtLeast(0L)
                    val progress = maxOf(i.toFloat() / FADE_STEPS, (elapsed.toFloat() / fadeDurationMs).coerceAtMost(1f))
                    super.setVolume(startVolume + progress * (volume - startVolume))
                    if (progress >= 1f) break
                    delay(stepTime)
                }
                super.setVolume(volume)
                if (fadeJob === job) fadeJob = null
                setFade(null)
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                if (fadeJob === job) fadeJob = null
                setFade(null)
            } finally {
                if (fadeJob === job) {
                    fadeJob = null
                    val running = fade
                    if (running != null) {
                        runCatching { super.setVolume(running.settledVolume) }
                        setFade(null)
                    }
                }
            }
        }
    }

    override fun pause() {
        onPauseOrStopRequested()
        val fadeDurationMs = fadeDurationMsProvider(true).coerceAtLeast(0)
        val settledVolume = volume
        cancelJob()
        if (!innerPlayer.isPlaying || fadeDurationMs == 0 || !scope.isActive) {
            // A play fade cut short while buffering has left the volume partway up, and
            // with the fade disabled the engine player stops at whatever volume it holds.
            completePause(settledVolume)
            return
        }

        // Ramp down from where the volume is now, which is below the settled level when
        // this cuts a play fade short.
        val startVolume = innerPlayer.volume
        setFade(PlayPauseFade(toPause = true, settledVolume = settledVolume))

        val startedAt = nowMs()
        fadeJob = scope.launch(Dispatchers.Main) {
            val job = coroutineContext[Job]
            try {
                val stepTime = fadeDurationMs.toLong() / FADE_STEPS
                for (i in 1..FADE_STEPS) {
                    val elapsed = (nowMs() - startedAt).coerceAtLeast(0L)
                    val progress = maxOf(i.toFloat() / FADE_STEPS, (elapsed.toFloat() / fadeDurationMs).coerceAtMost(1f))
                    super.setVolume((1f - progress) * startVolume)
                    if (progress >= 1f) break
                    delay(stepTime)
                }
                super.setVolume(0f)
                if (fadeJob === job) fadeJob = null
                completePause(volume)
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                if (fadeJob === job) fadeJob = null
                completePause(volume)
            } finally {
                if (fadeJob === job) {
                    fadeJob = null
                    val running = fade
                    if (running != null) completePause(running.settledVolume)
                }
            }
        }
    }

    override fun stop() {
        onPauseOrStopRequested()
        // No fade here at any duration; see the class doc.
        val settledVolume = volume
        cancelJob()
        super.stop()
        // A fade cut short by the stop would have restored this at its end; leaving the
        // mid-ramp volume behind would make the next play fade end near silence.
        runCatching { super.setVolume(settledVolume) }
        setFade(null)
    }

    /**
     * Calls off a pause that is still fading out and puts the volume back, without a fade in. For
     * an item that is about to start on [innerPlayer] itself, which the pause was not meant for.
     */
    fun cancelPauseFade() {
        if (!isFadingToPause) return
        val settledVolume = volume
        cancelJob()
        try {
            runCatching { super.setVolume(settledVolume) }
        } finally {
            setFade(null)
        }
    }

    /**
     * Drops a running fade where it is. For a player the session no longer presents: the engine
     * replaced it, or fades it out itself.
     */
    fun abandonFade() {
        cancelJob()
        setFade(null)
    }

    /**
     * Brings a running fade to its end at once: the pause it leads to happens now, and the volume
     * is the settled one again. The player is then as it would be without a fade.
     */
    fun finish() {
        val running = fade ?: return
        cancelJob()
        if (running.toPause) {
            completePause(running.settledVolume)
        } else {
            try {
                runCatching { super.setVolume(running.settledVolume) }
            } finally {
                setFade(null)
            }
        }
    }

    private fun cancelJob() {
        val old = fadeJob
        fadeJob = null
        old?.cancel()
    }

    private fun completePause(settledVolume: Float) {
        isCompletingPause = true
        try {
            runCatching { super.pause() }
            runCatching { super.setVolume(settledVolume) }
        } finally {
            isCompletingPause = false
            setFade(null)
        }
    }

    private companion object {
        const val FADE_STEPS = 25
    }
}
