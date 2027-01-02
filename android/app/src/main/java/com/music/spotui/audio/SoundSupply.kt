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

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.di.SongPlayer
import java.util.WeakHashMap

/**
 * Whether the app itself has to deliver sound at this moment.
 *
 * It does while a player plays and decodes, because the output holds less than a second of sound.
 * It does not while everything is paused, or while the phone's audio chip plays from the minute of
 * music that it was given (audio offload). Work that makes the app's threads wait, such as moving
 * its memory into compressed swap, is only done while nothing depends on them.
 */
object SoundSupply {
    /** The players that can be heard. For the main thread. */
    private val players = WeakHashMap<ExoPlayer, Unit>()

    /** What to end when the sound begins to depend on the app; set by the memory work. */
    @Volatile
    @JvmField
    var onNeeded: Runnable = Runnable {}

    /** Whether the app delivers sound now. Readable on every thread. */
    @Volatile
    @JvmStatic
    var needed = false
        private set

    /** Follows [player] from now on. Call it on the main thread when the player is made. */
    @OptIn(UnstableApi::class)
    fun follow(player: ExoPlayer) {
        players[player] = Unit
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refresh()
            override fun onPlaybackStateChanged(playbackState: Int) = refresh()
        })
        player.addAudioOffloadListener(object : ExoPlayer.AudioOffloadListener {
            override fun onSleepingForOffloadChanged(isSleepingForOffload: Boolean) = refresh()
        })
    }

    /** Looks at all players again. A released player tells nobody that it has ended. Main thread. */
    @JvmStatic
    fun refresh() {
        val before = needed
        players.keys.removeAll { it.isReleased }
        needed = SongPlayer.webPlaybackActive() || players.keys.any(::isFeeding)
        if (needed && !before) onNeeded.run()
    }

    /** A player that waits for data counts as well: the sound goes on as soon as it has some. */
    private fun isFeeding(player: ExoPlayer): Boolean = player.playWhenReady && !player.isSleepingForOffload &&
        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
}
