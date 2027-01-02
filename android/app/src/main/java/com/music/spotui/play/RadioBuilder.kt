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

package com.music.spotui.play

import android.content.Context
import android.util.Log
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.dj.DjHook
import com.music.spotui.modes.AppModes
import com.music.spotui.stream.CatalogReads
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lets the listener add artists and songs to a radio and take them out again. The song that plays goes
 * on and songs added by hand stay next; only what follows them changes. Until something is added, a
 * radio is what the catalog made it, and nothing here runs.
 *
 * What a radio is made of stays with its queue ([CurrentSongState.sources]). All functions run on the
 * main thread, and a change that was begun is finished when the page that asked for it closes.
 */
object RadioBuilder {
    private const val TAG = "SpotishitRadio"

    /** The most sources of one radio. */
    const val MOST = 5
    private const val LOAD_MS = 15_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val turns = Mutex()

    /** What plays a radio's playlist; tests replace it. */
    internal var begin: suspend (Context, CurrentSongState, String) -> Boolean = ::playList

    /** What the playlist of a radio was made from; tests replace it. */
    internal var seedOf: suspend (Context, String) -> RadioSource? = { context, list ->
        CatalogRadio.seedOf(context, list)?.let(RadioSource::of) ?: CatalogReads.playlist(list)?.name?.let { RadioSource.list(list, it) }
    }

    /** How the songs of several sources are found; tests replace it. */
    internal var blended: (List<RadioSource>, BlendedRadio?) -> BlendedRadio = { sources, before -> BlendedRadio(sources, before) }

    /**
     * What the radio that plays is made of, or an empty list when no radio plays on this phone. The
     * playlist of a catalog radio stands for what it was made from until that is known ([named]).
     */
    fun playing(state: CurrentSongState?): List<RadioSource> {
        if (state == null || state.queue.value.isEmpty() || RemoteFollow.live || DjHook.playing()) return emptyList()
        state.sources.takeIf { it.isNotEmpty() }?.let { return it }
        if (TasteMix.isMix(state.phoneList)) return listOf(RadioSource(RadioSource.MIX))
        val title = state.radio
        if (!title.isNullOrEmpty()) {
            // While shuffle is on, the song that the radio began with can stand anywhere in the list.
            val song = PlaybackQueue.list(state).firstOrNull { it.title == title && it.spotifyTrackId.isNotBlank() }
            return listOfNotNull(song?.let { RadioSource.song(it.spotifyTrackId, title) })
        }
        val list = state.startedFrom
        return if (list != null && OfferedQueue.isRadio(list)) listOf(RadioSource.list(list.id)) else emptyList()
    }

    /** Whether the radio with the playlist [list] can be added to on this device. */
    fun canAddTo(context: Context, list: String): Boolean =
        OfferedQueue.isRadio(list) && !RemoteFollow.live && AppModes.spotifyEnabled(context)

    /** [sources] with what the playlist of a radio was made from, when that can be found out. */
    suspend fun named(context: Context, sources: List<RadioSource>): List<RadioSource> = withContext(Dispatchers.IO) {
        sources.map { source -> if (source.isList && source.name.isBlank()) seedOf(context.applicationContext, source.id) ?: source else source }
    }

    /**
     * Adds [source] to the radio that plays, or to the radio with the playlist [list], which begins
     * when something else plays. Returns whether it is part of the radio now; it is not when it has no
     * songs, and then the radio stays as it was.
     */
    suspend fun add(context: Context, list: String?, source: RadioSource): Boolean = inTurn {
        val app = context.applicationContext
        val state = SongPlayer.currentState() ?: return@inTurn false
        val choice = state.latestUserChoice()
        val plays = playing(state)
        val here = plays.isNotEmpty() && (list == null || state.startedFrom?.id == list)
        if (list == null && !here) return@inTurn false
        val before = named(app, if (here) plays else listOf(RadioSource.list(list!!)))
        if (before.any { it.uri == source.uri }) return@inTurn true
        if (before.size >= MOST) return@inTurn false
        val repository = repositoryOf(app)
        val radio = blended(before + source, ListEnd.blend(state).takeIf { here })
        if (!withContext(Dispatchers.IO) { radio.answers(source.uri, repository, emptyList()) }) return@inTurn false
        radio.beginWith(source.uri)
        // Finding the songs takes a while, in which the listener can have started something else.
        if (!state.isLatestUserChoice(choice)) return@inTurn false
        if (!here && !begin(app, state, list!!)) return@inTurn false
        change(state, radio, repository)
    }

    /** Takes the source with the address [uri] out of the radio that plays; the last one stays. */
    suspend fun remove(context: Context, uri: String): Boolean = inTurn {
        val state = SongPlayer.currentState() ?: return@inTurn false
        val now = playing(state)
        val left = now.filterNot { it.uri == uri }
        if (left.isEmpty() || left.size == now.size) return@inTurn false
        change(state, blended(left, ListEnd.blend(state)), repositoryOf(context.applicationContext), anew = now.first().uri == uri)
    }

    /** Makes the songs of [radio] follow the song that plays. When there are none, nothing changes. */
    private suspend fun change(state: CurrentSongState, radio: BlendedRadio, repository: AppRepository, anew: Boolean = false): Boolean {
        val choice = state.latestUserChoice()
        val songs = withContext(Dispatchers.IO) { radio.next(repository, heard(state)) }
        // The listener can have started something else meanwhile, or the next song can have begun.
        if (songs.isEmpty() || !state.isLatestUserChoice(choice)) return false
        val fresh = ListEnd.unheard(songs, heard(state))
        if (fresh.isEmpty()) return false
        ListEnd.follow(state, radio)
        state.blend(radio.sources, fresh, anew, radio::why)
        Log.i(TAG, "a radio of ${radio.sources.size} sources goes on with ${fresh.size} songs")
        return true
    }

    /** The songs of the list up to the one that plays, and those added by hand after it. */
    private fun heard(state: CurrentSongState): List<SongsModel> =
        PlaybackQueue.list(state).take(PlaybackQueue.row(state) + 1) + PlaybackQueue.snapshot(state).pending.mapNotNull { it.song }

    private suspend fun <T> inTurn(run: suspend () -> T): T = scope.async { turns.withLock { run() } }.await()

    /** The catalog, also when nothing was played since the app started. */
    internal fun repositoryOf(app: Context): AppRepository =
        ListEnd.repository ?: EntryPointAccessors.fromApplication(app, ChosenSongs.Songs::class.java).repository().also { ListEnd.repository = it }

    /** Plays the playlist [list] from its first song, as a tap on it does. */
    private suspend fun playList(context: Context, state: CurrentSongState, list: String): Boolean {
        val choice = state.latestUserChoice()
        val songs = ChosenSongs.of(context, ChosenList(ChosenList.Kind.PLAYLIST, list), LOAD_MS)
        val first = songs.firstOrNull { PlaybackTransitionGuard.playable(it) } ?: return false
        if (!state.isLatestUserChoice(choice)) return false
        state.replaceQueueByUser(songs, SpotifyPlaybackContext.playlist(list))
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(first.url, context)
        state.updateSongState(first.coverUri, first.title, first.singer, true, first.id, songs.indexOf(first), first.album)
        return true
    }
}
