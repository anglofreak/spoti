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

package com.music.spotui.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.State
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The podcast show screen state: the show's details and follow state, and its episodes, read one
 * page at a time as the list is scrolled. The catalog lists them newest first; from the oldest on
 * the pages are read from the end ([setOldestFirst]). Loading a different show starts over.
 */
@HiltViewModel
class ShowViewModel @Inject constructor(
    @Suppress("unused") private val repository: AppRepository,
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _show = MutableStateFlow<ShowInfo?>(null)
    val show: StateFlow<ShowInfo?> = _show

    private val _episodes = MutableStateFlow<List<EpisodeInfo>>(emptyList())
    val episodes: StateFlow<List<EpisodeInfo>> = _episodes

    private val _loading = MutableStateFlow(true)

    /** True while the first page or a further page of episodes is being read. */
    val loading: StateFlow<Boolean> = _loading

    private val _error = MutableStateFlow(false)

    /** True when the show or its first page could not be read. */
    val error: StateFlow<Boolean> = _error

    private val _moreFailed = MutableStateFlow(false)

    /** True when the page after the listed episodes could not be read; [loadMore] asks for it again. */
    val moreFailed: StateFlow<Boolean> = _moreFailed

    private val _following = MutableStateFlow(false)
    val following: StateFlow<Boolean> = _following

    private val _oldestFirst = MutableStateFlow(false)

    /** Whether the episodes are listed from the oldest on. */
    val oldestFirst: StateFlow<Boolean> = _oldestFirst

    private val _similar = MutableStateFlow<List<ShowInfo>?>(null)

    /** The shows like this one, or null until they were asked for and read ([loadSimilar]). */
    val similar: StateFlow<List<ShowInfo>?> = _similar

    private val _finishing = MutableStateFlow(false)

    /** True while [finishAll] works. */
    val finishing: StateFlow<Boolean> = _finishing

    /** The episodes read so far in one of the two orders; [next] is where the next page begins, or null after the last. */
    private class Listing(val episodes: List<EpisodeInfo> = emptyList(), val next: Int? = 0)

    private var showKey: String? = null
    private var newest = Listing()
    private var oldest: Listing? = null
    private var total: Int? = null
    private var pageJob: Job? = null
    private var similarJob: Job? = null

    fun updateQueue(songs: List<SongsModel>) = currentSongState.replaceQueueByUser(songs)

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    /** Loads [showId] unless it is already shown. */
    fun loadShow(context: Context, showId: String) {
        if (showKey == showId) return
        showKey = showId
        newest = Listing()
        oldest = null
        total = null
        pageJob?.cancel()
        similarJob?.cancel()
        _show.value = null
        _episodes.value = emptyList()
        _similar.value = null
        _oldestFirst.value = false
        _error.value = false
        _moreFailed.value = false
        _loading.value = true
        val app = context.applicationContext
        Podcasts.loadStored(app)
        _following.value = Podcasts.followed.value?.any { it.id == showId } == true
        viewModelScope.launch {
            Podcasts.show(app, showId)
                .onSuccess {
                    if (showKey != showId) return@launch
                    _show.value = it
                    _following.value = it.followed
                }
                .onFailure { if (showKey == showId && _episodes.value.isEmpty()) _error.value = true }
        }
        loadMore(app)
    }

    private fun listing() = if (_oldestFirst.value) oldest ?: Listing() else newest

    /** Reads the next page of episodes when there is one and none is being read. */
    fun loadMore(context: Context) {
        if (pageJob?.isActive == true || listing().next == null) return
        pageJob = viewModelScope.launch { readPage(context.applicationContext) }
    }

    /** Reads the next page in the order that is shown, and returns whether that worked. */
    private suspend fun readPage(app: Context): Boolean {
        val id = showKey ?: return false
        val fromEnd = _oldestFirst.value
        val before = listing()
        val offset = before.next ?: return false
        _loading.value = true
        _moreFailed.value = false
        val answer = if (fromEnd) {
            // The pages are read from the end on, the first of them with the episodes that are left over.
            val end = offset
            val start = (end - Podcasts.PAGE).coerceAtLeast(0)
            Podcasts.episodePage(app, _show.value, id, start, end - start).map { it.episodes.asReversed() to start.takeIf { start > 0 } }
        } else {
            Podcasts.episodePage(app, _show.value, id, offset).map { page ->
                total = page.total
                page.episodes to page.next
            }
        }
        answer.onSuccess { (items, next) ->
            // An episode already listed, on an earlier page or earlier on this one, is
            // left out: the episode list keys its rows by id.
            val known = before.episodes.mapTo(HashSet()) { it.id }
            val read = Listing(before.episodes + items.filter { known.add(it.id) }, next)
            if (fromEnd) oldest = read else newest = read
            _episodes.value = read.episodes
            _error.value = false
        }.onFailure { if (before.episodes.isEmpty()) _error.value = true else _moreFailed.value = true }
        _loading.value = false
        return answer.isSuccess
    }

    /** Lists the episodes from the oldest on, or from the newest. What was read in an order is kept. */
    fun setOldestFirst(context: Context, on: Boolean) {
        if (on == _oldestFirst.value) return
        val count = total
        if (on && oldest == null) {
            oldest = when {
                // Everything is there already.
                newest.next == null -> Listing(newest.episodes.asReversed(), null)
                count == null || count <= 0 -> return
                else -> Listing(next = count)
            }
        }
        pageJob?.cancel()
        _oldestFirst.value = on
        _moreFailed.value = false
        _loading.value = false
        _episodes.value = listing().episodes
        if (listing().episodes.isEmpty()) loadMore(context)
    }

    /** Reads the shows like this one once. */
    fun loadSimilar(context: Context) {
        val id = showKey ?: return
        if (_similar.value != null || similarJob?.isActive == true) return
        similarJob = viewModelScope.launch {
            val shows = Podcasts.similar(context.applicationContext, id).getOrNull()
            if (showKey == id) _similar.value = shows.orEmpty()
        }
    }

    /** Marks every episode of the show as finished; those not listed yet are read first. */
    fun finishAll(context: Context) {
        if (_finishing.value) return
        val app = context.applicationContext
        _finishing.value = true
        viewModelScope.launch {
            pageJob?.join()
            while (listing().next != null) if (!readPage(app)) break
            PodcastProgress.setPlayed(app, listing().episodes.associate { it.id to it.durationMs })
            _finishing.value = false
        }
    }

    /** Reads the show again after an error. */
    fun retry(context: Context) {
        val id = showKey ?: return
        showKey = null
        loadShow(context, id)
    }

    /** Follows or unfollows the show on the listener's account. */
    fun toggleFollow(context: Context, onResult: (Boolean, Boolean) -> Unit) {
        val show = _show.value ?: return
        val follow = !_following.value
        _following.value = follow
        viewModelScope.launch {
            val ok = Podcasts.setFollowed(context.applicationContext, show.copy(followed = follow), follow)
            if (!ok) _following.value = !follow
            onResult(follow, ok)
        }
    }
}
