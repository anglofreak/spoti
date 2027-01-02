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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.update.AppNotice
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * What the pages of "Following" on Home do: they read what is on a release when its card is seen, and
 * play it. It is made when one of the pages is opened for the first time. All of it runs on the main thread.
 */
@HiltViewModel
class FollowingViewModel @Inject constructor(
    private val repository: AppRepository,
    private val current: CurrentSongState,
) : ViewModel() {
    /** How the episodes are filtered and sorted. It stays while Home does. */
    internal var choice by mutableStateOf(EpisodeChoice())

    /** The release that is read in order to be played, or null. */
    var starting by mutableStateOf<String?>(null)
        private set
    private var start: Job? = null

    private val asked = HashMap<String, Deferred<AlbumPage?>>()

    /** The page of [release], read once however many ask for it; null when it could not be read. */
    suspend fun page(context: Context, release: FollowedRelease): AlbumPage? {
        val page = AlbumPageCache.get(release.name, release.artistLine, release.id) ?: run {
            val ask = asked.getOrPut(release.id) {
                viewModelScope.async(Dispatchers.IO) {
                    val answer = repository.provideAlbumPage(release.name, release.artistLine, release.id).firstOrNull { it !is Response.Loading }
                    (answer as? Response.Success)?.data
                }
            }
            ask.await().also { asked.remove(release.id) }
        }
        if (page != null && release.facts == null) FollowingFeed.learn(context, release.id, page)
        return page
    }

    /** The songs of [release], or a message that they could not be read. */
    private suspend fun songs(context: Context, release: FollowedRelease): List<SongsModel> {
        val songs = page(context, release)?.songs.orEmpty()
        if (songs.isEmpty()) AppNotice.error(Lang.t("Couldn't load this album"))
        return songs
    }

    /** Runs [act] with the songs of [release] once they are read, or [failed] when they cannot be. */
    fun withSongs(context: Context, release: FollowedRelease, failed: () -> Unit = {}, act: (List<SongsModel>) -> Unit) {
        viewModelScope.launch { songs(context, release).let { if (it.isEmpty()) failed() else act(it) } }
    }

    /** Whether the current song is one of [release]. */
    fun isCurrent(release: FollowedRelease): Boolean = release.facts?.songs?.contains(current.songId.value) == true

    fun isPlaying(release: FollowedRelease): Boolean = isCurrent(release) && current.playingState.value

    /** Whether any song plays. */
    val musicPlays: Boolean get() = current.playingState.value

    /** Starts, pauses or goes on with [release], as the play button of its page does. */
    fun play(context: Context, release: FollowedRelease) {
        if (isCurrent(release)) {
            if (current.playingState.value) SongPlayer.pauseByListener() else SongPlayer.playByListener()
            return
        }
        start?.cancel()
        starting = release.id
        start = viewModelScope.launch {
            val songs = songs(context, release)
            starting = null
            if (songs.isNotEmpty() && HiddenSongs.anyPlays(HiddenSongs.ANY_ALBUM, songs)) start(context, release, songs)
        }
    }

    private fun start(context: Context, release: FollowedRelease, songs: List<SongsModel>) {
        val list = PhoneList(release.name, albumRoute(release.name, release.artistLine, id = release.id))
        current.replaceQueueByUser(songs, list = list)
        current.nameStartedList(list)
        val hidden = HiddenSongs.hiddenIn(HiddenSongs.ANY_ALBUM)
        val first = PlaybackTransitionGuard.startIndex(songs, PlaybackTransitionGuard.skipUnavailable(), hidden = hidden).takeIf { it >= 0 }
            ?: songs.indexOfFirst { it.spotifyTrackId !in hidden }
        val song = songs[first]
        current.updateSongState(song.coverUri, song.title, song.singer, true, song.id, first, release.name)
        SongPlayer.playChosen(song.url, context)
        NativePrefetch.row(song)
    }
}
