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

package com.music.spotui.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.AppContext
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.SearchOverlay
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.Tune
import com.music.spotui.tvsync.TvMode

/**
 * Optional choice sheet shown when tapping a song in a list while another song is loaded:
 * Play now, Play next, or Add to Queue. Off by default in Settings > Playback; when off, [handle]
 * checks one volatile flag and runs the tap immediately with no allocation or delay.
 */
object SongTapAsk {
    const val KEY = "ask_song_tap"

    internal class Pending(val song: SongsModel, val playNow: () -> Unit)

    @Volatile
    private var initialized = false

    @Volatile
    private var active = false

    internal var pending by mutableStateOf<Pending?>(null)
        private set

    /** Whether tapping a song in a list asks what to do. Fast volatile read on the hot path. */
    @JvmStatic
    fun enabled(): Boolean {
        if (initialized) return active
        val context = AppContext.get() ?: return false
        return enabled(context)
    }

    /** Same as [enabled], initializing from [context] when needed. */
    @JvmStatic
    fun enabled(context: Context): Boolean {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    // The TV has no such sheet; a backup of a phone can bring the setting there.
                    active = !TvMode.isTv(context) && Tune.prefs(context).getBoolean(KEY, false)
                    initialized = true
                }
            }
        }
        return active
    }

    /** Turns the setting on or off and stores it in `spotishit_tune` (included in backups). */
    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        synchronized(this) {
            active = on
            initialized = true
            Tune.prefs(context).edit().putBoolean(KEY, on).apply()
        }
        if (!on) pending = null
    }

    /**
     * Handles a tap on [song] in a list. Runs [playNow] immediately when the setting is off, when
     * nothing is loaded, when [song] is already the current song, or when [song] is an episode,
     * audiobook chapter or radio station; otherwise opens the choice sheet.
     */
    fun handle(song: SongsModel, playNow: () -> Unit) {
        if (!enabled() || !shouldAsk(song)) {
            playNow()
            return
        }
        SearchOverlay.sheetOpening()
        pending = Pending(song, playNow)
    }

    /** Whether [song] should open the choice sheet given the current player state. */
    internal fun shouldAsk(song: SongsModel): Boolean {
        val state = SongPlayer.currentState() ?: return false
        val currentId = state.songId.value
        if (state.queue.value.isEmpty() || currentId == -1) return false
        if (PlaybackTransitionGuard.isCurrent(song, currentId)) return false
        val url = song.url
        if (EpisodeNow.episodeId(url) != null || FreeAudiobooks.isChapter(url) || url.startsWith(RadioDirectory.PREFIX)) {
            return false
        }
        return true
    }

    /** Closes the sheet without doing anything. */
    fun dismiss() {
        pending = null
    }

    /** Plays the tapped song immediately. */
    fun choosePlayNow() {
        val tap = pending ?: return
        pending = null
        tap.playNow()
    }

    /** Places the tapped song right after the song playing now. */
    fun choosePlayNext() = queueTapped { state, song -> PlaybackQueue.playNext(state, listOf(song), false) }

    /** Adds the tapped song to the end of the hand-added queue. */
    fun chooseAddToQueue() = queueTapped { state, song -> PlaybackQueue.enqueue(state, song) }

    /** Hands the tapped song to [add], or plays it when nothing is loaded any more. */
    private fun queueTapped(add: (CurrentSongState, SongsModel) -> Unit) {
        val tap = pending ?: return
        pending = null
        val state = SongPlayer.currentState()
        if (state == null || state.queue.value.isEmpty()) tap.playNow() else add(state, tap.song)
    }

    /** Resets in-memory state for unit tests. */
    internal fun resetForTest(context: Context? = null) {
        synchronized(this) {
            pending = null
            active = false
            initialized = false
            context?.let { Tune.prefs(it).edit().remove(KEY).commit() }
        }
    }
}

/** Draws the song-tap choice sheet when [SongTapAsk.pending] is set. Placed once in the App shell. */
@Composable
fun SongTapAskHost() {
    val tap = SongTapAsk.pending ?: return
    OptionsMenuSheet(
        onDismiss = SongTapAsk::dismiss,
        header = {
            MenuSheetHeader(
                cover = tap.song.coverUri,
                title = tap.song.title,
                subtitle = Lang.name(tap.song.singer),
            )
        },
    ) {
        MenuOptionRow(MenuGlyphs.Play, Lang.t("Play now")) { SongTapAsk.choosePlayNow() }
        MenuOptionRow(MenuGlyphs.PlayNext, Lang.t("Play next")) { SongTapAsk.choosePlayNext() }
        MenuOptionRow(MenuGlyphs.AddToQueue, Lang.t("Add to Queue")) { SongTapAsk.chooseAddToQueue() }
    }
}
