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

package com.music.spotui.auto

import com.music.spotui.auto.CarLyricsLayout.Box
import com.music.spotui.auto.CarLyricsLayout.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLyricsLayoutTest {

    /** The free area that a head unit reported beside its map, on a surface of 770 by 700 pixels. */
    private val beside = Box(12f, 96f, 758f, 684f)

    private fun inside(inner: Box, outer: Box) =
        inner.left >= outer.left && inner.right <= outer.right && inner.top >= outer.top && inner.bottom <= outer.bottom

    @Test
    fun allControlsFitBesideTheMap() {
        val layout = CarLyricsLayout.of(beside, 1f, extras = 4, drawControls = true)
        assertEquals(
            listOf(Kind.TOGGLE, Kind.PREVIOUS, Kind.NEXT, Kind.EXTRA, Kind.EXTRA, Kind.EXTRA, Kind.EXTRA),
            layout.controls.map { it.kind },
        )
        assertEquals(listOf(0, 1, 2, 3), layout.controls.filter { it.kind == Kind.EXTRA }.map { it.index })
    }

    @Test
    fun nothingOverlapsOrLeavesTheSurface() {
        for (width in listOf(330f, 420f, 560f, 770f, 1280f, 1920f)) {
            for (height in listOf(300f, 400f, 700f, 1000f)) {
                for (density in listOf(1f, 1.33f)) {
                    val surface = Box(0f, 0f, width, height)
                    val layout = CarLyricsLayout.of(Box(12f, 12f, width - 12f, height - 12f), density, 4, drawControls = true)
                    val row = layout.controls.map { it.box }
                    val name = "$width x $height at $density"
                    assertTrue(name, row.all { inside(it, surface) })
                    assertTrue(name, row.zipWithNext().all { (a, b) -> a.right <= b.left + 0.01f })
                    assertTrue(name, layout.lyrics.top >= layout.header.bottom)
                    assertTrue(name, layout.lyrics.bottom <= row.first().top || layout.lyrics.height <= 1f)
                    assertTrue(name, layout.textDp in 24..72 && layout.rows in 1..4)
                }
            }
        }
    }

    @Test
    fun aNarrowScreenKeepsTheMainControls() {
        val layout = CarLyricsLayout.of(Box(12f, 12f, 318f, 400f), 1f, extras = 4, drawControls = true)
        assertEquals(listOf(Kind.TOGGLE, Kind.PREVIOUS, Kind.NEXT), layout.controls.map { it.kind })
    }

    @Test
    fun theHeaderLiesBesideTheButtonsOfTheCar() {
        val shown = CarLyricsLayout.of(beside, 1f, 4, drawControls = true)
        val hidden = CarLyricsLayout.of(Box(12f, 12f, 758f, 684f), 1f, 4, drawControls = true)
        assertEquals("The page stays where it is when the car hides its buttons", hidden.header.top, shown.header.top, 0.01f)
        assertTrue(shown.title.right <= 758f - 64f)
    }

    @Test
    fun aTouchFindsItsControl() {
        val layout = CarLyricsLayout.of(beside, 1f, 4, drawControls = true)
        for (control in layout.controls) assertEquals(control, layout.controlAt(control.box.centerX, control.box.centerY))
        assertNull(layout.controlAt(layout.lyrics.centerX, layout.lyrics.centerY))
    }

    @Test
    fun withoutTouchTheLyricsTakeThePlaceOfTheControls() {
        val drawn = CarLyricsLayout.of(beside, 1f, 4, drawControls = true)
        val plain = CarLyricsLayout.of(beside, 1f, 4, drawControls = false)
        assertTrue(plain.controls.isEmpty())
        assertTrue(plain.lyrics.height > drawn.lyrics.height)
        assertEquals(0f, plain.back.width, 0f)
    }
}
