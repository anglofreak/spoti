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
package com.music.spotui.home.following

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.SongPlayer
import com.music.spotui.preview.PreviewClips
import com.music.spotui.preview.ReelAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The preview that a card of "Following" plays: one clip at a time, beside the player, which keeps its
 * song and its place. Music that plays is paused for it and goes on afterwards, as with the Previews
 * page. The clip's player exists only while a clip is heard.
 */
@Stable
internal class ReleasePreview(private val context: Context, private val scope: CoroutineScope) {
    /** The id of the release whose clip is heard, or null. */
    var playing by mutableStateOf<String?>(null)
        private set

    private var audio: ReelAudio? = null
    private var pausedMusic = false

    /** The players of clips that fade out. */
    private val ending = ArrayList<ReelAudio>()

    /** Plays the [clip] of [release], or ends it while it is heard. */
    fun toggle(release: FollowedRelease, clip: PreviewClips.Clip) {
        if (playing == release.id) return stop()
        if (SongPlayer.playsOrWaits()) {
            SongPlayer.pause()
            pausedMusic = true
        }
        val sound = audio ?: ReelAudio(context, scope).also {
            it.listener = object : ReelAudio.Listener {
                override fun onLooped(id: String) = stop(id)
                override fun onFailed(id: String) = stop(id)
            }
            it.focusLost = { stop(goOn = false) }
            audio = it
        }
        playing = release.id
        sound.arrange(ReelAudio.Target(release.id, clip.url), emptyList(), emptyList(), emptyList(), play = true)
    }

    private fun stop(id: String) {
        if (id == playing) stop()
    }

    /** Ends the clip. Music that was paused for it goes on unless [goOn] is false, as when another song was started. */
    fun stop(goOn: Boolean = true) {
        if (playing == null) return
        playing = null
        audio?.let { sound ->
            forget(sound)
            sound.setPlaying(false)
            ending += sound
            // The call can come from this player itself, which is let go of after its event and its fade.
            scope.launch {
                delay(FADE_MS)
                if (ending.remove(sound)) sound.release()
            }
        }
        if (pausedMusic && goOn) SongPlayer.play()
        pausedMusic = false
    }

    /** Ends the clip at once, when the page goes. */
    fun release() {
        audio?.let {
            forget(it)
            ending += it
        }
        ending.forEach { it.release() }
        ending.clear()
        playing = null
        if (pausedMusic) SongPlayer.play()
        pausedMusic = false
    }

    private fun forget(sound: ReelAudio) {
        sound.listener = null
        sound.focusLost = null
        audio = null
    }

    private companion object {
        /** A little longer than the clip takes to fade out. */
        const val FADE_MS = 160L
    }
}
