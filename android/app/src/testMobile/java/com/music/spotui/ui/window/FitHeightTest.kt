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

package com.music.spotui.ui.window

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.open
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Content that is too high for its place is drawn smaller, and only then. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class FitHeightTest {
    private val window = PhoneWindow(780, 360)

    /** Where the first and the last of three rows of [heights] dp lie in a place 300 dp high, in dp. */
    private fun rows(vararg heights: Int, then: IntArray? = null): Pair<Rect, Rect> {
        val rows = mutableStateOf(heights)
        val places = arrayOfNulls<Rect>(heights.size)
        window.open({
            Box(Modifier.fillMaxWidth().height(300.dp)) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).drawnToFit(300.dp).heightIn(min = 300.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    rows.value.forEachIndexed { index, height ->
                        Box(Modifier.fillMaxWidth().height(height.dp).onGloballyPositioned { places[index] = it.boundsInRoot() })
                    }
                }
            }
            Box(Modifier.fillMaxSize())
        }) {
            settle()
            if (then != null) {
                rows.value = then
                settle()
            }
        }
        return places.first()!! to places.last()!!
    }

    @Test
    fun contentThatFitsIsDrawnAsItIs() {
        val (first, last) = rows(50, 100, 50)
        assertEquals(Rect(0f, 0f, 780f, 50f), first)
        assertEquals(Rect(0f, 250f, 780f, 300f), last)
    }

    @Test
    fun higherContentIsSmallerAndStillReachesBothSides() {
        val (first, last) = rows(100, 190, 50)
        assertEquals(100f * 300f / 340f, first.height, 1f)
        assertEquals(50f * 300f / 340f, last.height, 1f)
        assertEquals(300f, last.bottom, 1f)
        for (row in listOf(first, last)) {
            assertEquals(0f, row.left, 1.5f)
            assertEquals(780f, row.right, 1.5f)
        }
    }

    @Test
    fun itGrowsBackWhenLessIsShown() {
        val (first, last) = rows(100, 190, 50, then = intArrayOf(50, 100, 50))
        assertEquals(Rect(0f, 0f, 780f, 50f), first)
        assertEquals(300f, last.bottom, 0f)
    }

    @Test
    fun veryHighContentScrolls() {
        val (first, last) = rows(300, 300, 300)
        assertEquals(300f * SMALLEST_FIT, first.height, 1f)
        assertTrue("$last", last.isEmpty || last.top >= 300f)
    }
}
