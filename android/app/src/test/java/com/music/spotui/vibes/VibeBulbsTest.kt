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

package com.music.spotui.vibes

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the fairy lights give to Android to draw. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class VibeBulbsTest {
    private class Drawn(val numbers: Int, val colours: IntArray, val order: ShortArray)

    private val drawn = mutableListOf<Drawn>()
    private val canvas = object : Canvas(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)) {
        override fun drawVertices(
            mode: VertexMode, vertexCount: Int, verts: FloatArray, vertOffset: Int, texs: FloatArray?, texOffset: Int,
            colors: IntArray?, colorOffset: Int, indices: ShortArray?, indexOffset: Int, indexCount: Int, paint: Paint,
        ) {
            drawn += Drawn(vertexCount, colors!!.clone(), indices!!.clone())
        }
    }

    /** Android 8 and 9 end the app when there are fewer colours than numbers in the list of corners. */
    @Test
    @Config(sdk = [26, 28])
    fun `Android 8 and 9 get as many colours as they ask for`() {
        lights()
        assertTrue("${drawn[0].colours.size}", drawn[0].colours.size >= drawn[0].numbers)
    }

    @Test
    fun `every corner has the colour of its bulb`() {
        lights()
        val (one) = drawn
        assertEquals("three bulbs", 0, one.numbers % (3 * 8))
        assertEquals("two numbers for each corner", one.numbers / 2, one.order.max() + 1)
        for (corner in one.order) assertEquals(one.numbers.let { corner * 3 / (it / 2) }, Color.red(one.colours[corner.toInt()]))
    }

    @Test
    fun `nothing is drawn before the lights hang`() {
        VibeBulbs(1f).draw(canvas) { _, _ -> Color.WHITE }
        assertEquals(0, drawn.size)
    }

    private fun lights() {
        val bulbs = VibeBulbs(1f)
        bulbs.hang(3) { i, put -> put(i * 40f, 10f, 0f) }
        bulbs.draw(canvas) { bulb, _ -> Color.rgb(bulb, 0, 0) }
    }
}
