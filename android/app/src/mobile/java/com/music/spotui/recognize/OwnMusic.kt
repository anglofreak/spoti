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
package com.music.spotui.recognize

import android.content.Context
import android.media.AudioManager
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.di.PhoneCall
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.SleepTimer
import com.music.spotui.tvsync.TvCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The music that this app plays on the phone itself, which would be heard instead of the song in the room. Main thread. */
internal interface OwnMusic {
    /** Pauses it, and says whether there was any. */
    fun pause(): Boolean

    /** Goes on after a [pause] that found music. */
    fun goOn()

    /** Whether it sounds or is about to. */
    fun plays(): Boolean

    /** Whether the phone rings or is in a call. */
    fun inCall(): Boolean
}

/**
 * The app's player. Music that plays on a TV, a computer, a speaker or another device goes on, and
 * neither the audio focus nor the output is touched.
 */
internal class PlayerMusic(private val context: Context) : OwnMusic {
    private var song: Int? = null
    private var timer = SleepTimer.OFF

    override fun plays(): Boolean = playsHere() && if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.isAudible else SongPlayer.playsOrWaits()

    override fun pause(): Boolean {
        if (!plays()) return false
        song = current()
        timer = SleepTimer.mode()
        if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.pause() else SongPlayer.pause()
        return true
    }

    override fun goOn() {
        // The time was over meanwhile, so the music would have ended by now.
        if (timer != SleepTimer.OFF && SleepTimer.mode() == SleepTimer.OFF) return
        val paused = song
        CoroutineScope(Dispatchers.Main.immediate).launch {
            // A call that came in keeps music quiet until it is over, as it does without a pause.
            PhoneCall.awaitEnd(context, lostSound = true)
            // The listener may have chosen something else, or moved the music to another device.
            if (playsHere() && !plays() && current() == paused) SongPlayer.play()
        }
    }

    override fun inCall(): Boolean =
        PhoneCall.holds(context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL, lostSound = false)

    private fun playsHere(): Boolean = !TvCast.active && !SpeakerCast.active && !RemoteFollow.live

    private fun current(): Int? = SongPlayer.currentState()?.songId?.value
}
