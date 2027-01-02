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

package com.music.spotui.ui.nowplaying

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where a Canvas stands behind Now Playing, and how it runs out into what surrounds it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class CanvasFrameTest {
    @Test
    fun besideTheControlsItStartsAtTheEdgeAndEndsBeforeThem() {
        for ((width, height) in listOf(914 to 411, 780 to 360, 640 to 360, 960 to 340)) {
            val frame = CanvasPlace.BESIDE_CONTROLS.frame(width, height, LayoutDirection.Ltr)
            assertEquals(0, frame.left)
            assertEquals(0, frame.softLeft)
            assertTrue("$width", frame.right <= width * COVER_SHARE + 1f)
            // More than half of the video's height is seen, and it is wider than at its own shape.
            assertTrue("$width", frame.width in height * 9 / 16..height * 9 / 8)
            assertTrue("$width", frame.softRight in frame.width / 3..frame.width / 2)
            // From right to left the cover's part is at the right.
            val mirrored = CanvasPlace.BESIDE_CONTROLS.frame(width, height, LayoutDirection.Rtl)
            assertEquals(CanvasFrame(width - frame.width, frame.width, frame.softRight, 0), mirrored)
        }
    }

    @Test
    fun aPageOfItsOwnShapeIsFilledToBothEdges() {
        for (direction in LayoutDirection.entries) {
            assertEquals(CanvasFrame(0, 360, 0, 0), CanvasPlace.WHOLE_PAGE.frame(360, 780, direction))
            assertEquals(CanvasFrame(0, 400, 0, 0), CanvasPlace.MIDDLE.frame(400, 800, direction))
        }
    }

    @Test
    fun inAWideWindowItStandsInTheMiddleAndGrowsWithoutAJump() {
        val whole = CanvasPlace.MIDDLE.frame(1280, 800, LayoutDirection.Ltr)
        assertEquals(450, whole.width)
        assertEquals(1280 - whole.right, whole.left)
        assertEquals(90, whole.softLeft)
        assertEquals(90, whole.softRight)
        // The pane grows from a phone's shape to the whole window.
        var last = CanvasPlace.MIDDLE.frame(380, 800, LayoutDirection.Ltr)
        for (width in 384..1280 step 4) {
            val now = CanvasPlace.MIDDLE.frame(width, 800, LayoutDirection.Ltr)
            assertTrue("$last $now", abs(now.width - last.width) <= 6 && abs(now.softLeft - last.softLeft) <= 6)
            assertTrue("$now", now.softLeft <= now.left && now.right <= width)
            last = now
        }
    }

    @Test
    fun theVideoRunsOutWithoutALine() {
        for ((place, window) in listOf(CanvasPlace.BESIDE_CONTROLS to (780 to 360), CanvasPlace.MIDDLE to (1280 to 800))) {
            for (direction in LayoutDirection.entries) {
                val (width, height) = window
                val frame = place.frame(width, height, direction)
                val page = draw(place, width, height, direction)
                val video = (0 until width).map { page.getPixel(it, height / 2) shr 16 and 255 }
                val name = "$place $direction"
                for (x in 0 until width) {
                    if (x < frame.left - 1 || x > frame.right) assertTrue("$name around at $x: ${video[x]}", video[x] <= 1)
                    if (x > frame.left + frame.softLeft && x < frame.right - frame.softRight - 1) assertTrue("$name video at $x: ${video[x]}", video[x] >= 254)
                    if (x > 0) assertTrue("$name line at $x", abs(video[x] - video[x - 1]) <= 8)
                }
                // Top and bottom are like the middle.
                for (y in listOf(0, height - 1)) for (x in 0 until width step 7) assertEquals("$name $x $y", video[x].toFloat(), (page.getPixel(x, y) shr 16 and 255).toFloat(), 2f)
            }
        }
    }

    /** A red video with blue around it. */
    private fun draw(place: CanvasPlace, width: Int, height: Int, direction: LayoutDirection): Bitmap {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().canvasAt(place).background(Color.Red))
                    Box(Modifier.fillMaxSize().aroundCanvas(place).background(Color.Blue))
                }
            }
        }
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofMillis(200))
        val content = controller.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        content.layout(0, 0, width, height)
        main.idleFor(Duration.ofMillis(200))
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            content.draw(Canvas(it))
            controller.pause().stop().destroy()
            main.idleFor(Duration.ofMillis(500))
        }
    }
}
