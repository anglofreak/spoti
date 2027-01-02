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

package com.music.spotui.ui.screens

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** How long a page that was opened for its playing song waits for the row, while its songs load. */
private const val PATIENCE_MS = 15_000L

/** Up to this many rows the list glides to the song; a longer way is taken at once. */
private const val GLIDE_ROWS = 20

/**
 * "Show in list" in the menu of Now Playing: the page of the list the song plays from opens and
 * brings the song's row on screen. The menu asks, the page that opens does it once.
 */
object ShowInList {
    private var asked = false

    /** Whether the page on screen should bring the playing song into sight. */
    internal var wanted by mutableStateOf(false)
        private set

    /** The page that opens next is wanted for its playing song. */
    @JvmStatic
    fun ask() {
        asked = true
    }

    /** That page is open, or was open already. */
    @JvmStatic
    fun opened() {
        if (asked) wanted = true
        asked = false
    }

    /** The song is on screen, or there is no page with it. */
    @JvmStatic
    fun done() {
        asked = false
        wanted = false
    }
}

/** The [songs] of a list in the order shown, and [currentId], the id of the playing song. */
internal class ListedSongs(val songs: List<SongsModel>, val currentId: State<Int>)

/** The rows of the playing song in [songs]; several when the list holds it more than once. */
internal fun playingRows(songs: List<SongsModel>, currentId: Int): List<Int> =
    songs.indices.filter { PlaybackTransitionGuard.isCurrent(songs[it], currentId) }

/**
 * Follows [ShowInList] on a page with [listed] songs, whose first one is the item [leadItems] of
 * [listState]: waits until the song is there, clears a search that hides it, and ends when the
 * listener moves the list.
 */
@Composable
internal fun ShowsPlayingSong(listed: ListedSongs, listState: LazyListState, leadItems: Int, patienceMs: Long = PATIENCE_MS) {
    val now by rememberUpdatedState(listed)
    val lead by rememberUpdatedState(leadItems)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(listState, lifecycle, patienceMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { ShowInList.wanted }.collectLatest { wanted ->
                if (!wanted) return@collectLatest
                coroutineScope {
                    val drag = launch {
                        listState.interactionSource.interactions.first { it is DragInteraction.Start }
                        ShowInList.done()
                    }
                    withTimeoutOrNull(patienceMs) {
                        if (playingRows(now.songs, now.currentId.value).isEmpty()) PlaylistFindState.of(listState).query?.value = ""
                        val row = snapshotFlow {
                            playingRows(now.songs, now.currentId.value).minByOrNull { abs(it + lead - listState.firstVisibleItemIndex) }
                        }.filterNotNull().first()
                        try {
                            listState.showRow(row + lead)
                        } catch (moved: CancellationException) {
                            // Something else moved the list, which ends this row's turn but not the page's.
                            currentCoroutineContext().ensureActive()
                        }
                    }
                    drag.cancel()
                }
                ShowInList.done()
            }
        }
    }
}

/** Brings the item [index] into the upper half of the list, where the bars at both ends do not cover it. */
internal suspend fun LazyListState.showRow(index: Int) {
    val offset = -layoutInfo.viewportSize.height / 3
    if (abs(index - firstVisibleItemIndex) <= GLIDE_ROWS) animateScrollToItem(index, offset) else scrollToItem(index, offset)
}
