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
package com.music.spotui.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.audio.dac.DacOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * The short fade when the listener pauses and resumes the phone's own player, a choice under
 * Crossfade and transitions that is off at first.
 *
 * Only [com.music.spotui.di.SongPlayer] starts one, for a pause or play the listener asked for.
 * Every other change of what plays calls [finish] first, so it meets the player as it would be
 * without a fade. A [FadingPlayer] exists only while a fade runs; at all other times the questions
 * asked here are answered by a look at one field. Main thread.
 */
object PauseFade {
    const val PREF = "pause_fade"

    /** A pause closer than this to the end of the song is not faded, so the song cannot end within the fade. */
    private const val END_GUARD_MS = 1_000L

    /** Whether the listener chose the fade. */
    @Volatile
    @JvmStatic
    var on = false
        private set

    @Volatile
    private var fading: FadingPlayer? = null

    /** Told when a pause is decided, or taken back, while the player still plays. */
    @Volatile
    var onPauseReported: (() -> Unit)? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Reads the choice from the sound settings. */
    @JvmStatic
    fun load(context: Context) {
        on = context.getSharedPreferences("spotishit_sound", 0).getBoolean(PREF, false)
    }

    /** Whether [player] still plays, but fades to a pause that is already decided. */
    @JvmStatic
    fun toPause(player: Player?): Boolean = fading?.let { it.innerPlayer === player && it.isFadingToPause } == true

    /** Whether [player] currently has a fade in or fade out running. */
    @JvmStatic
    fun isFading(player: Player?): Boolean = fading?.innerPlayer === player

    /** Whether [player] is executing the inner-player pause at the end of a pause fade. */
    @JvmStatic
    fun isCompletingPause(player: Player?): Boolean =
        fading?.let { it.innerPlayer === player && it.isCompletingPause } == true

    /**
     * Fades [player] out and pauses it. Returns false when this pause is not faded and the caller
     * pauses at once. [lengthMs] is the catalog's length of the song, for a stream that does not
     * tell its own.
     */
    fun pause(player: ExoPlayer?, lengthMs: Long): Boolean {
        if (!on || player == null || !player.isPlaying || !fits(player, lengthMs)) return false
        (running(player) ?: start(player)).pause()
        return true
    }

    /** Resumes [player] and fades it in, from where a fade to a pause stands. Returns false when the caller resumes at once. */
    fun play(player: ExoPlayer?, lengthMs: Long): Boolean {
        if (!on || player == null || !fits(player, lengthMs)) return false
        val running = running(player)
        if (running == null && (player.playWhenReady || player.playbackState != Player.STATE_READY)) return false
        (running ?: start(player)).play()
        return true
    }

    /** Ends a running fade: a pause it leads to happens now, and the volume is where it belongs. */
    @JvmStatic
    fun finish() {
        val running = fading ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { finish() }
            return
        }
        try {
            running.finish()
        } finally {
            if (fading === running) fading = null
        }
    }

    /**
     * Ends a running fade before an immediate play: a pause fade is cancelled without pausing the
     * player, and the settled volume is restored.
     */
    @JvmStatic
    fun cancelForPlay() {
        val running = fading ?: return
        if (running.isFadingToPause) {
            try {
                running.cancelPauseFade()
            } finally {
                if (fading === running) fading = null
            }
        } else {
            finish()
        }
    }

    /**
     * Takes the volume that something else gives [player] while it fades, which is then where the
     * fade ends. Returns false when [player] does not fade.
     */
    @JvmStatic
    fun settle(player: Player, volume: Float): Boolean {
        val running = fading?.takeIf { it.innerPlayer === player } ?: return false
        running.volume = volume
        return true
    }

    private fun running(player: ExoPlayer): FadingPlayer? {
        val running = fading ?: return null
        if (running.innerPlayer === player) return running
        finish()
        return null
    }

    private fun start(player: ExoPlayer): FadingPlayer {
        var reported = false
        return FadingPlayer(
            innerPlayer = player,
            scope = CoroutineScope(Dispatchers.Main),
            onFadeChanged = { fade ->
                if (fade == null) fading = null
                val toPause = fade?.toPause == true
                // The player tells the rest itself once it pauses.
                if (toPause != reported && player.playWhenReady) onPauseReported?.invoke()
                reported = toPause
            },
        ).also { fading = it }
    }

    /** Not with bit-perfect output, whose samples stay as they are, and not where the song could end within the fade. */
    private fun fits(player: ExoPlayer, lengthMs: Long): Boolean {
        if (DacOutput.needsDecodedAudio()) return false
        val length = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: lengthMs
        if (length <= 0L || player.isCurrentMediaItemLive) return true
        val left = (length - player.currentPosition) / player.playbackParameters.speed.coerceAtLeast(0.1f)
        return left > DEFAULT_PLAY_PAUSE_FADE_DURATION_MS + END_GUARD_MS
    }
}
