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
import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A list whose find field is in use is scrolled down and up again. The field scrolls away with the
 * list, and coming back must not change the height of what is above the list's first visible row:
 * that moved the songs under the finger, so the top could not be reached.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-mdpi")
class FindFieldScrollTest {
    private val query = mutableStateOf("")
    private val list = LazyListState()
    private lateinit var collapse: PlaylistCollapse
    private lateinit var reveal: FindBarReveal
    private val main = shadowOf(Looper.getMainLooper())
    private val controller by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup() }

    private fun open() {
        runLeftoverComposeWork()
        controller.get().setContent {
            reveal = rememberFindBarReveal(list, query)
            collapse = rememberPlaylistCollapse(list, "header")
            LazyColumn(Modifier.fillMaxSize(), list) {
                playlistFindBarItem(reveal, query, mutableStateOf(DownloadedLook.palette))
                item(key = "header") {
                    CollectionHeader(collapse, "Downloaded", "60 songs", DownloadedLook, emptyList(), rememberScrollState()) {
                        Box(Modifier.fillMaxWidth().height(56.dp))
                    }
                }
                items(60, key = { it }) { Box(Modifier.fillMaxWidth().height(64.dp)) }
            }
        }
        settle()
    }

    @After
    fun end() {
        controller.pause().stop().destroy()
        main.idleFor(Duration.ofMillis(500))
    }

    private fun settle() {
        repeat(3) {
            main.idleFor(Duration.ofMillis(100))
            val root = controller.get().window.decorView
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 360, 780)
            // A list whose own size stays the same is laid out with the next frame.
            root.draw(Canvas(Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888)))
        }
    }

    /** Where the song [row] is on screen, or null. */
    private fun top(row: Int): Int? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row }?.offset

    /** Scrolls by [step] at a time and compares how far a song that stays on screen moved. */
    private fun scroll(step: Float, times: Int) {
        repeat(times) { turn ->
            val before = list.layoutInfo.visibleItemsInfo.filter { it.key is Int }.associate { it.key as Int to it.offset }
            val moved = list.dispatchRawDelta(step)
            settle()
            val row = before.keys.firstOrNull { top(it) != null } ?: return@repeat
            val left = before.getValue(row) - moved - top(row)!!
            // Only at its start the list moves by less than it was asked to.
            if (list.firstVisibleItemIndex > 1) assertEquals("step $turn of $step, song $row", 0f, left, 1.5f)
            else assertTrue("step $turn of $step, song $row: $left", left in -1.5f..abs(step) + 1.5f)
        }
    }

    @Test
    fun aFilteredListScrollsDownAndBackToItsTop() {
        open()
        // The row is pulled open before anything is typed.
        reveal.shown = reveal.full
        list.requestScrollToItem(0)
        settle()
        query.value = "a"
        settle()
        assertTrue(collapse.find.active)
        val first = top(0)
        val rows = list.layoutInfo.visibleItemsInfo.take(3).map { "${it.key} ${it.offset} ${it.size}" }
        assertTrue("the songs start under the field: $rows", first != null && first < 200)
        scroll(90f, 14)
        assertTrue(list.firstVisibleItemIndex > 10)
        scroll(-90f, 20)
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(first, top(0))
    }

    @Test
    fun anUnfilteredListDoesTheSame() {
        open()
        val first = top(0)
        assertFalse(collapse.find.active)
        scroll(90f, 14)
        scroll(-90f, 20)
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(first, top(0))
    }
}
