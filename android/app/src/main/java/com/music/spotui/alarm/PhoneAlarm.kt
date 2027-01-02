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
package com.music.spotui.alarm

import android.content.Context
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

/**
 * The alarm sound that the listener chose in the phone's settings, played over and over. It can be read
 * before the phone was unlocked. Where there is none, or it cannot be played, the app's own tone is
 * heard instead ([AlarmTone]).
 */
internal class PhoneAlarm(private val context: Context) {
    private var player: MediaPlayer? = null
    private var ready = false
    private var tone: AlarmTone? = null
    private var level = 0f
    private var askedAt = 0L

    /** Which of the two is heard, for the log. */
    val isTone: Boolean get() = tone != null

    init {
        try {
            // "None" in the phone's settings; Android can still keep a copy of the sound before it.
            check(!RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)?.toString().isNullOrBlank()) { "no sound chosen" }
            player = MediaPlayer().apply {
                setAudioAttributes(ALARM_SOUND)
                setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(context, Settings.System.DEFAULT_ALARM_ALERT_URI)
                isLooping = true
                setOnPreparedListener {
                    ready = true
                    play()
                }
                setOnErrorListener { _, what, extra ->
                    useTone("error $what $extra")
                    true
                }
                prepareAsync()
            }
        } catch (error: Exception) {
            useTone(error.toString())
        }
    }

    /** Called again and again with the wanted level, from 0 to 1; at 0 the sound rests. */
    fun volume(level: Float) {
        val begins = this.level == 0f && level > 0f
        this.level = level
        if (begins) askedAt = SystemClock.elapsedRealtime()
        tone?.volume(level)
        if (tone == null) play()
    }

    private fun play() {
        val player = player ?: return
        try {
            if (level > 0f) {
                // A sound that does not get ready, for example on a server that does not answer.
                if (!ready || !player.isPlaying && SystemClock.elapsedRealtime() - askedAt > PATIENCE) {
                    if (SystemClock.elapsedRealtime() - askedAt > PATIENCE) useTone("not playing")
                    if (!ready) return
                }
                player.setVolume(level, level)
                if (!player.isPlaying) player.start()
            } else if (ready && player.isPlaying) {
                player.pause()
            }
        } catch (error: Exception) {
            useTone(error.toString())
        }
    }

    private fun useTone(why: String) {
        if (tone != null) return
        Log.w(MusicAlarm.TAG, "the phone's alarm sound does not play: $why")
        releasePlayer()
        tone = runCatching { AlarmTone().also { it.volume(level) } }.onFailure { Log.e(MusicAlarm.TAG, "no tone", it) }.getOrNull()
    }

    private fun releasePlayer() {
        val old = player ?: return
        player = null
        ready = false
        runCatching { old.release() }
    }

    fun release() {
        releasePlayer()
        tone?.release()
        tone = null
    }

    private companion object {
        const val PATIENCE = 2_000L
    }
}
