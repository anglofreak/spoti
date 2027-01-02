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

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Show in list": the page of the list brings the playing song on screen, once and only when it was asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-mdpi")
class ShowInListTest {
    private fun song(id: Int) = SongsModel(id, "Song $id", "Album", "Artist", "", "")

    private val songs = mutableStateOf((0 until 300).map(::song))
    private val query = mutableStateOf("")
    private val playing = mutableIntStateOf(220)
    private val list = LazyListState()
    private val patience = mutableLongStateOf(15_000L)
    private val main = shadowOf(Looper.getMainLooper())
    private val controller by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup() }

    @Before
    fun start() {
        runLeftoverComposeWork()
        ShowInList.done()
        PlaylistFindState.of(list).query = query
        controller.get().setContent {
            val shown = songs.value.filter { query.value in it.title }
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), list) {
                    item { Box(Modifier.fillMaxWidth().height(400.dp)) }
                    items(shown.size) { Box(Modifier.fillMaxWidth().height(60.dp)) }
                }
                ShowsPlayingSong(ListedSongs(shown, playing), list, leadItems = 1, patience.longValue)
            }
        }
        settle()
    }

    @After
    fun end() {
        ShowInList.done()
        controller.pause().stop().destroy()
        main.idleFor(Duration.ofMillis(500))
    }

    private fun settle() {
        repeat(4) {
            main.idleFor(Duration.ofMillis(300))
            val root = controller.get().window.decorView
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 360, 780)
        }
        main.idleFor(Duration.ofMillis(300))
    }

    private fun onScreen(row: Int) = list.layoutInfo.visibleItemsInfo.any { it.index == row + 1 && it.offset >= 0 && it.offset < 600 }

    private fun ask() {
        ShowInList.ask()
        ShowInList.opened()
        settle()
    }

    @Test
    fun theRowOfThePlayingSongComesOnScreenOnce() {
        assertEquals(0, list.firstVisibleItemIndex)
        ask()
        assertTrue("row at ${list.firstVisibleItemIndex}", onScreen(220))
        assertFalse(ShowInList.wanted)
        // The next song does not move the list.
        playing.intValue = 20
        settle()
        assertTrue(onScreen(220))
    }

    @Test
    fun aPageThatOpensByItselfStaysWhereItIs() {
        ShowInList.opened()
        settle()
        assertFalse(ShowInList.wanted)
        assertEquals(0, list.firstVisibleItemIndex)
    }

    @Test
    fun aSongThatIsStillLoadedIsWaitedFor() {
        songs.value = (0 until 50).map(::song)
        settle()
        ask()
        assertEquals(0, list.firstVisibleItemIndex)
        assertTrue(ShowInList.wanted)
        songs.value = (0 until 300).map(::song)
        settle()
        assertTrue(onScreen(220))
        assertFalse(ShowInList.wanted)
    }

    @Test
    fun aSongThatNeverComesIsGivenUp() {
        playing.intValue = 5_000
        patience.longValue = 200L
        settle()
        ask()
        // The wait is counted on a thread of its own, by the real clock.
        for (turn in 1..40) if (ShowInList.wanted) {
            Thread.sleep(50)
            settle()
        }
        assertFalse(ShowInList.wanted)
        assertEquals(0, list.firstVisibleItemIndex)
    }

    @Test
    fun aSearchThatHidesTheSongIsCleared() {
        query.value = "Song 11"
        settle()
        ask()
        assertEquals("", query.value)
        assertTrue(onScreen(220))
        // One that shows the song stays.
        query.value = "Song 22"
        settle()
        ask()
        assertEquals("Song 22", query.value)
    }

    @Test
    fun theRowsOfASongAreFoundInAnyList() {
        assertTrue(playingRows(emptyList(), 1).isEmpty())
        assertEquals(listOf(0), playingRows(listOf(song(1)), 1))
        val long = (0 until 10_000).map(::song) + song(77)
        assertEquals(listOf(77, 10_000), playingRows(long, 77))
        assertTrue(playingRows(long, -5).isEmpty())
    }
}
