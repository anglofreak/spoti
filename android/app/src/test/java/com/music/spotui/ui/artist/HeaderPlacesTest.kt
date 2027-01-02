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
package com.music.spotui.ui.artist

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.saveable.SaverScope
import com.music.spotui.ui.components.FAR
import com.music.spotui.ui.components.passed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the parts of an artist's header are, also on a page that is opened again below its header. */
class HeaderPlacesTest {
    @Test
    fun aPageOpenedAgainBelowItsHeaderKeepsTheMeasures() {
        val before = HeaderPlaces.Measured()
        HeaderPlaces(photo = 800, bar = 200, LazyListState(), before).apply {
            nameTop = 500
            height = 1000
        }
        val saved = with(HeaderPlaces.Measured.Saver) { SaverScope { true }.save(before) }!!
        val after = HeaderPlaces(photo = 800, bar = 200, LazyListState(4, 30), HeaderPlaces.Measured.Saver.restore(saved)!!)
        assertEquals(500, after.nameTop)
        assertEquals(1000, after.height)
        assertEquals(800, after.way)
        assertTrue("the bar has its background", after.scroll >= after.nameTop)
        assertEquals(1f, after.part(0f, after.way.toFloat()))
    }

    @Test
    fun theNameIsAtItsUsualPlaceUntilItIsMeasured() {
        val places = HeaderPlaces(photo = 1000, bar = 200, LazyListState())
        assertEquals(700, places.nameTop)
        assertEquals(0f, places.part(0f, 100f))
    }

    @Test
    fun theTitleOfAListShowsWhenItsHeadingIsUnderTheBar() {
        assertEquals(0f, passed(scroll = 0f, way = 400f, from = 0.5f, to = 1f))
        assertEquals(0.5f, passed(scroll = 300f, way = 400f, from = 0.5f, to = 1f), 0.001f)
        assertEquals(1f, passed(scroll = 500f, way = 400f, from = 0.5f, to = 1f))
        assertEquals("before the heading is measured", 0f, passed(scroll = 0f, way = -100f, from = 0.5f, to = 1f))
        assertEquals("opened again below the heading", 1f, passed(FAR, way = -100f, from = 0.5f, to = 1f))
    }
}
