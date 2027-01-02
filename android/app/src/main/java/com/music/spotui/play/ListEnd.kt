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
import com.music.spotui.AppContext
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.dj.DjHook
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.hide.TasteProfile
import com.music.spotui.library.Offered
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.Tune
import com.music.spotui.threads.BlockingCalls
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Decides what happens when the list that is playing (a playlist, an album, Liked Songs, search
 * results) reaches its end with Repeat list off.
 *
 * - The popular songs of an artist's page go on with the artist's other songs (see [ArtistSongs]),
 *   and a mix with more songs of the listener's styles (see [TasteMix]), whatever the Autoplay
 *   switch says. When there are none left, the rules below follow.
 * - With Autoplay on (Settings > Playback > Autoplay similar songs, on by default), the Spotify
 *   mode enabled and catalog ids in the list, recommended songs are appended and playback
 *   continues into them. The radio of a song (a search result) and the lists started from the
 *   car continue whatever that switch says. The songs are requested when the last or
 *   second-to-last song starts, so the list usually continues without a gap. Which songs they are
 *   is decided by [WhatFollows]. When the listener passes over two of them in a row, others take
 *   the place of the rest.
 * - Otherwise an automatic advance stops: the first playable song of the list is selected,
 *   paused at its beginning, and its stream is resolved only when the listener presses Play
 *   (see [SongPlayer.cueAfterListEnd]). A Next the listener presses on the last song plays the
 *   first song instead.
 *
 * Repeat list (see [com.music.spotui.di.TrackRepeat.LIST]) starts the list again; the callers
 * handle it before they get here. All functions run on the main thread.
 */
object ListEnd {
    private const val TAG = "SpotishitListEnd"

    /** Preference key of the Autoplay switch in [PlaybackTransitionGuard.PREFERENCES]; on when absent. */
    const val PREFERENCE_AUTOPLAY = "autoplay_similar"

    /** Number of times the radio wait checks for appended songs, [RADIO_POLL_MS] apart. */
    private const val RADIO_POLLS = 40
    private const val RADIO_POLL_MS = 250L

    /** How many of the songs heard last say what comes next, beside one of the listener's own list. */
    private const val LAST_SEEDS = 3

    /** Songs of Autoplay that are passed over in a row before others take the place of the rest. */
    private const val PASSED_IN_A_ROW = 2

    /** A song left before this time had hardly begun, or could not play. */
    private const val BEGUN_MS = 500L

    /** The longest [recommendationsBlocking] waits. */
    private const val RECOMMENDATIONS_TIMEOUT_MS = 20_000L

    /** The catalog repository that provides recommendations; set by the playback service and Now Playing. */
    @Volatile
    var repository: AppRepository? = null

    /** Finds the songs that Autoplay adds; replaced by tests. */
    internal var following: suspend (AppRepository, List<Pair<String, Reason>>, SpotifyPlaybackContext?, List<SongsModel>, List<SongsModel>) -> List<Pair<SongsModel, Reason>> =
        WhatFollows::after

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * The running recommendation request and the list choice it was started for (see
     * [CurrentSongState.latestUserChoice]). A request belongs to one list: a new list cancels the
     * request of the previous one and starts its own.
     */
    private var radioFetch: Pair<Long, Job>? = null

    /** What follows the songs of the list itself, with the list choice, the list and the sources of the radio that it belongs to. */
    private class Following(val choice: Long, val list: PhoneList?, val sources: List<RadioSource>, val source: ListSource?)

    private var source: Following? = null

    /** The songs of Autoplay that the listener passed over since the list of [choice] was started. */
    private class Passed(val choice: Long) {
        val songs = ArrayList<SongsModel>()
        var inARow = 0
    }

    private var passed = Passed(-1)

    /** The running wait for appended recommendations and the list choice it was started for. */
    private var radioContinue: Pair<Long, Job>? = null

    /**
     * Songs the catalog recommends for the song [seed]. Waits for the answer, so it belongs on a
     * background thread; the list is empty when there is no answer in time.
     */
    @JvmStatic
    fun recommendationsBlocking(seed: String): List<SongsModel> =
        BlockingCalls.awaitOrNull(RECOMMENDATIONS_TIMEOUT_MS) {
            repository?.provideRecommendations(listOf(seed))
        }.orEmpty()

    /** Those of [found] that may be chosen. The radio of an artist whose songs are all left out stays as it is. */
    private suspend fun offered(found: List<SongsModel>): List<SongsModel> =
        AppContext.get()?.let { Offered.songs(it, found, asItIs = true) } ?: found

    /** Whether the Autoplay switch is on. */
    @JvmStatic
    fun autoplay(context: Context): Boolean =
        context.getSharedPreferences(PlaybackTransitionGuard.PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(PREFERENCE_AUTOPLAY, true)

    /** Turns the Autoplay switch on or off. */
    @JvmStatic
    fun setAutoplay(context: Context, on: Boolean) {
        context.getSharedPreferences(PlaybackTransitionGuard.PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(PREFERENCE_AUTOPLAY, on).apply()
    }

    /**
     * Whether recommendations can continue the list: Autoplay on (or the list goes on with radio,
     * see [CurrentSongState.radio]), the Spotify mode on and catalog ids present.
     */
    private fun radioAvailable(context: Context, state: CurrentSongState): Boolean =
        repository != null &&
            (autoplay(context) || state.radio != null) &&
            com.music.spotui.modes.AppModes.spotifyEnabled(context) &&
            PlaybackQueue.list(state).any { it.spotifyTrackId.isNotBlank() }

    /** The artist's songs or the mix that continue the list, or null when it has no such source or none are left. */
    private fun source(context: Context, state: CurrentSongState): ListSource? {
        if (repository == null || !com.music.spotui.modes.AppModes.spotifyEnabled(context)) return null
        val list = state.phoneList
        val sources = state.sources
        val known = followed(state)
            ?: Following(state.latestUserChoice(), list, sources, if (sources.isEmpty()) ListSource.after(list) else RadioBuilder.blended(sources, null)).also { source = it }
        return known.source?.takeUnless { it.exhausted }
    }

    private fun followed(state: CurrentSongState): Following? =
        source?.takeIf { it.choice == state.latestUserChoice() && it.list == state.phoneList && it.sources == state.sources }

    /** The radio of several sources that the list goes on with, as long as it was used since the app started. */
    internal fun blend(state: CurrentSongState): BlendedRadio? = followed(state)?.source as? BlendedRadio

    /** Lets the list go on with [radio], whose first songs are put into it now. */
    internal fun follow(state: CurrentSongState, radio: BlendedRadio) {
        radioFetch?.second?.cancel()
        source = Following(state.latestUserChoice(), state.phoneList, radio.sources, radio)
    }

    /**
     * The catalog songs that say what comes next: those heard last, the newest first, and one more
     * that the listener chose, which keeps the music from drifting away from their list. Songs added
     * by hand are not part of it. Songs that were passed over or are left out of the taste profile are
     * only taken when the list has no others.
     */
    private fun seeds(state: CurrentSongState): List<String> {
        val list = PlaybackQueue.list(state)
        val row = PlaybackQueue.row(state)
        val songs = (list.take(row + 1).asReversed() + list.drop(row + 1)).filter { it.spotifyTrackId.isNotBlank() }.distinctBy { it.spotifyTrackId }
        val left = passedIn(state).mapTo(HashSet()) { it.id }
        val good = songs.filterNot { it.id in left || TasteProfile.songExcluded(it.spotifyTrackId) }.ifEmpty { songs }
        val own = good.drop(LAST_SEEDS).filterNot { state.isRecommended(it.id) }.randomOrNull()
        return (good.take(LAST_SEEDS) + listOfNotNull(own)).map { it.spotifyTrackId }
    }

    private fun passedIn(state: CurrentSongState): List<SongsModel> =
        passed.takeIf { it.choice == state.latestUserChoice() }?.songs.orEmpty()

    /**
     * The listener left [song] at [positionMs] of [durationMs]. When it is the second song of Autoplay
     * in a row that they passed over, the songs still to come from Autoplay are replaced. Called on
     * the main thread.
     */
    fun left(state: CurrentSongState?, context: Context, song: SongsModel?, positionMs: Long, durationMs: Long) {
        if (state == null || song == null || positionMs < BEGUN_MS || !state.isRecommended(song.id) || com.music.spotui.room.RoomGate.isGuest) return
        val choice = state.latestUserChoice()
        if (passed.choice != choice) passed = Passed(choice)
        if (!ListeningSignals.isSkip(positionMs, durationMs)) {
            passed.inARow = 0
            return
        }
        passed.songs += song
        if (++passed.inARow < PASSED_IN_A_ROW || state.repeatList || DjHook.playing() || !radioAvailable(context, state)) return
        passed.inARow = 0
        requestRadio(state, replace = true)
    }

    /** True while the last or second-to-last song of the list plays; songs that cannot play do not count. */
    private fun nearEnd(state: CurrentSongState): Boolean {
        val list = PlaybackQueue.list(state)
        val following = list.subList(PlaybackQueue.row(state) + 1, list.size).asSequence()
        return following.filter { PlaybackTransitionGuard.playable(it) }.take(2).count() < 2
    }

    /**
     * Makes the list that was just started, [song] alone, the radio of that song: songs like it
     * follow as soon as they are known, and more of them whenever the list comes to its end.
     */
    @JvmStatic
    fun startRadio(state: CurrentSongState, song: SongsModel) {
        if (song.spotifyTrackId.isBlank()) return
        state.continueWithRadio(song.title)
        requestRadio(state)
    }

    /**
     * Asks for more songs while the last or second-to-last song of the list plays and its source
     * or Autoplay can continue it, so the songs are in the queue before the list ends. Called when
     * a song starts and when the queue changes.
     */
    @JvmStatic
    fun topUp(state: CurrentSongState, context: Context) {
        // What follows for a guest of a Jam comes from the room.
        if (com.music.spotui.room.RoomGate.isGuest) return
        // The DJ adds to its list by itself.
        if (state.repeatList || DjHook.playing() || !nearEnd(state)) return
        val source = source(context, state)
        val recommended = radioAvailable(context, state)
        if (source != null || recommended) requestRadio(state, source, recommended)
    }

    /**
     * Handles the end of the list when no playable row follows the current one. Returns true when
     * it took over: songs of the list's source or recommendations follow, or, for an [automatic] advance, the
     * list stops with its first playable song selected and paused. Returns false for a Next the
     * listener pressed while Autoplay cannot continue, so the caller plays the first row.
     */
    @JvmStatic
    fun reachedEnd(state: CurrentSongState, context: Context, automatic: Boolean): Boolean {
        // A guest of a Jam waits for what the host plays next.
        if (com.music.spotui.room.RoomGate.isGuest) {
            state.updatePlayingState(false)
            return true
        }
        val source = source(context, state)
        val recommended = radioAvailable(context, state)
        if (source != null || recommended) {
            requestRadio(state, source, recommended)
            continueIntoRadio(state, context, automatic)
            return true
        }
        if (!automatic) return false
        stop(state, context)
        return true
    }

    /**
     * Stops at the end of the list: the first playable row is selected, paused at its beginning,
     * without resolving its stream. When no row can play, playback is only shown as paused.
     */
    @JvmStatic
    fun stop(state: CurrentSongState, context: Context) {
        val queue = state.queue.value
        val index = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.refresh(context))
        if (SpotifyWebPlayer.ownsPlayback) SpotifyWebPlayer.abandonPlayback()
        if (index < 0) {
            state.updatePlayingState(false)
            return
        }
        val first = queue[index]
        SongPlayer.cueAfterListEnd(first.url)
        state.updateSongState(first.coverUri, first.title, first.singer, false, first.id, index, first.album)
        Log.i(TAG, "list ended; first row selected, paused (index=$index of ${queue.size})")
    }

    /**
     * Appends songs of the [source], and when there are none, [recommended] ones. With [replace] they
     * take the place of the recommended songs still to come.
     */
    private fun requestRadio(state: CurrentSongState, source: ListSource? = null, recommended: Boolean = true, replace: Boolean = false) {
        val repo = repository ?: return
        // A list the listener starts meanwhile can hold the same songs; it is not extended.
        val choice = state.latestUserChoice()
        radioFetch?.let { (owner, job) -> if (owner == choice && job.isActive) return }
        val seeds = if (recommended) seeds(state) else emptyList()
        radioFetch?.second?.cancel()
        radioFetch = choice to scope.launch {
            while (source != null) {
                val queue = state.queue.value
                val fresh = runCatching { withContext(Dispatchers.IO) { source.next(repo, queue) } }
                    .onFailure { Log.w(TAG, "songs of the list failed: ${it.javaClass.simpleName}") }
                    .getOrDefault(emptyList())
                if (!state.isLatestUserChoice(choice) || !nearEnd(state)) return@launch
                if (fresh.isEmpty()) break
                state.noteReasons(fresh, source::why)
                PlaybackQueue.extend(state, fresh)
                Log.i(TAG, "appended ${fresh.size} songs of the list")
                // A release of one song can be too few; the next one follows then.
                if (!nearEnd(state)) return@launch
            }
            if (seeds.isEmpty()) return@launch
            val why = seeds.map { it to reasonFor(state, it) }
            val queue = state.queue.value
            val left = passedIn(state).toList()
            val found = runCatching {
                withContext(Dispatchers.IO) {
                    // One song alone goes on with its own radio as it is.
                    why.singleOrNull()?.let { (seed, reason) -> radioOf(repo, seed).map { it to reason } }
                        ?: following(repo, why, state.startedFrom, queue, left)
                }
            }.onFailure { Log.w(TAG, "recommendations failed: ${it.javaClass.simpleName}") }.getOrNull() ?: return@launch
            // Shuffle can have been switched on meanwhile, with many songs to come again.
            if (!state.isLatestUserChoice(choice) || !replace && !nearEnd(state)) return@launch
            val fresh = unheard(found.map { it.first }, state.queue.value)
            if (fresh.isEmpty()) return@launch
            if (replace) {
                val coming = PlaybackQueue.list(state).drop(PlaybackQueue.row(state) + 1).mapTo(HashSet()) { it.id }
                PlaybackQueue.leaveOut(state) { it.id in coming && state.isRecommended(it.id) }
            }
            val reasons = found.associate { (song, reason) -> song.id to listOf(reason) }
            state.noteRecommended(fresh)
            state.noteReasons(fresh) { reasons.getValue(it.id) }
            PlaybackQueue.extend(state, fresh)
            Log.i(TAG, "autoplay ${if (replace) "replaced the rest with" else "appended"} ${fresh.size} recommended songs of ${seeds.size} seeds")
        }
    }

    private suspend fun radioOf(repository: AppRepository, seed: String): List<SongsModel> {
        val found = offered(repository.provideRecommendations(listOf(seed)))
        return AppContext.get()?.let { app -> found.filterNot { Tune.neverPlays(app, it) } } ?: found
    }

    /** Why songs follow that the catalog recommends for the song [seed] of the list. */
    private fun reasonFor(state: CurrentSongState, seed: String): Reason {
        val songs = PlaybackQueue.list(state)
        val title = songs.firstOrNull { it.spotifyTrackId == seed }?.title.orEmpty()
        // The list is the radio of its first song; later songs of it lead on.
        val radio = !state.radio.isNullOrEmpty() && songs.firstOrNull()?.spotifyTrackId == seed
        return if (radio) Reason.radio(title, seed) else Reason.like(title, seed)
    }

    /**
     * The songs of [found] that [queue] does not hold, each once. The same song on another release
     * has an id of its own, so the title and the first artist are compared as well.
     */
    internal fun unheard(found: List<SongsModel>, queue: List<SongsModel>): List<SongsModel> {
        val ids = queue.mapTo(HashSet()) { it.id }
        val names = queue.mapTo(HashSet(), ::nameOf)
        return found.filter { ids.add(it.id) && names.add(nameOf(it)) }
    }

    /** What two releases of the same song have in common. */
    internal fun nameOf(song: SongsModel): Pair<String, String> = nameOf(song.title, song.singer)

    internal fun nameOf(title: String, artists: String): Pair<String, String> = title.trim().lowercase() to PlayHistory.lead(artists)

    /**
     * Waits up to about 10 s for recommendations to be appended after the current song and plays
     * the first one that can play. When the request ends without any, as it does at once without
     * a connection, an [automatic] advance stops as in [stop] and a Next the listener pressed
     * plays the first playable row of the list.
     */
    private fun continueIntoRadio(state: CurrentSongState, context: Context, automatic: Boolean) {
        val choice = state.latestUserChoice()
        radioContinue?.let { (owner, job) -> if (owner == choice && job.isActive) return }
        radioContinue?.second?.cancel()
        val endedId = state.songId.value
        val endedIndex = state.songIndex.value
        // Whether the listener chose nothing else. The row is compared too, because a queue can
        // hold the same song more than once.
        fun stillExpected(): Boolean = state.isLatestUserChoice(choice) &&
            state.songId.value == endedId && state.songIndex.value == endedIndex
        fun play(index: Int) {
            val song = state.queue.value[index]
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.playSong(song.url, context)
        }
        if (automatic) state.updatePlayingState(false)
        radioContinue = choice to scope.launch {
            val skip = PlaybackTransitionGuard.refresh(context)
            for (poll in 1..RADIO_POLLS) {
                if (!stillExpected()) return@launch
                // Read before the queue: a request adds its songs before it ends.
                val answered = radioFetch?.second?.isActive != true
                val queue = state.queue.value
                val appended = (endedIndex + 1 until queue.size).firstOrNull { PlaybackTransitionGuard.playable(queue[it], skip) }
                if (appended != null) {
                    play(appended)
                    return@launch
                }
                if (answered) break
                delay(RADIO_POLL_MS)
            }
            if (!stillExpected()) return@launch
            Log.i(TAG, "no recommendations arrived; ${if (automatic) "stopping" else "starting the list again"}")
            if (automatic) {
                stop(state, context)
                return@launch
            }
            val index = PlaybackTransitionGuard.firstPlayableIndex(state.queue.value, skip)
            if (index >= 0) play(index)
        }
    }
}
