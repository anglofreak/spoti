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
package com.music.spotui.ui.extensions

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The background that the store makes of an extension's icon. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ExtensionHazeTest {
    private fun icon(draw: Canvas.(Paint) -> Unit): Bitmap =
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { Canvas(it).draw(Paint()) }

    @Test
    fun aWhiteMarkAndOpenCornersLeaveItsColour() {
        val haze = hazeOf(icon { paint ->
            paint.color = Color.rgb(99, 102, 241)
            drawCircle(128f, 128f, 128f, paint)
            paint.color = Color.WHITE
            drawRect(80f, 60f, 176f, 196f, paint)
        })!!
        for (x in 0 until haze.width step 5) for (y in 0 until haze.height step 5) {
            val colour = haze.getPixel(x, y)
            assertTrue("blue at $x,$y: ${Integer.toHexString(colour)}", Color.alpha(colour) == 255 && Color.blue(colour) > Color.red(colour) * 2)
        }
    }

    @Test
    fun twoColoursStayInTheirPlaces() {
        val haze = hazeOf(icon { paint ->
            paint.color = Color.RED
            drawRect(0f, 0f, 256f, 128f, paint)
            paint.color = Color.BLUE
            drawRect(0f, 128f, 256f, 256f, paint)
        })!!
        val (top, bottom) = haze.getPixel(16, 2) to haze.getPixel(16, 29)
        assertTrue(Color.red(top) > Color.blue(top) && Color.blue(bottom) > Color.red(bottom))
    }

    @Test
    fun anIconWithoutColourHasNone() = assertNull(hazeOf(icon { drawColor(Color.WHITE) }))
}
