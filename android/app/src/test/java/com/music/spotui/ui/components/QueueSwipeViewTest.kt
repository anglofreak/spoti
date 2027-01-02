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

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a swipe uncovers in a list made of views: the green strip with the mark of the queue. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class QueueSwipeViewTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val row = View(context).apply { setBackgroundColor(Color.BLUE); minimumHeight = 64; isClickable = true }
    private val swipe = QueueSwipeView(context, row)
    private val list = FrameLayout(context).apply {
        addView(swipe)
        measure(makeMeasureSpec(400, EXACTLY), makeMeasureSpec(64, EXACTLY))
        layout(0, 0, 400, 64)
    }

    private fun touch(action: Int, x: Float) {
        val event = MotionEvent.obtain(0L, 0L, action, x, 32f, 0)
        list.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun picture() = Bitmap.createBitmap(400, 64, Bitmap.Config.ARGB_8888).also { list.draw(Canvas(it)) }

    @Test
    fun theStripAndItsMarkFollowTheRow() {
        swipe.onAddToQueue {}
        touch(MotionEvent.ACTION_DOWN, 20f)
        for (x in 30..390 step 20) touch(MotionEvent.ACTION_MOVE, x.toFloat())
        val end = row.translationX.toInt()
        assertEquals("the row stops at its limit", 180, end)
        val drawn = picture()
        assertEquals(0xFF1ED760.toInt(), drawn.getPixel(4, 4))
        assertEquals(0xFF1ED760.toInt(), drawn.getPixel(end - 2, 60))
        assertEquals("the row begins where the strip ends", Color.BLUE, drawn.getPixel(end + 1, 32))
        val dark = (0 until end).flatMap { x -> (0 until 64).map { x to it } }.filter { (x, y) -> Color.green(drawn.getPixel(x, y)) < 60 }
        assertTrue("the mark is drawn", dark.size > 40)
        assertEquals("in the middle of the strip", 90.0, dark.map { it.first }.average(), 4.0)
        assertEquals("and of the row", 32.0, dark.map { it.second }.average(), 4.0)
    }

    @Test
    fun aRowWithoutASongStays() {
        touch(MotionEvent.ACTION_DOWN, 20f)
        for (x in 30..390 step 20) touch(MotionEvent.ACTION_MOVE, x.toFloat())
        assertEquals(0f, row.translationX, 0f)
        assertEquals(Color.BLUE, picture().getPixel(4, 4))
    }
}
