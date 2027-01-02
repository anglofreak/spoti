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

package com.music.spotui.lockscreen

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.widget.WidgetLyrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowSingingTest {

    private fun moment(playing: Boolean = true, position: Long = 10_000L, speed: Float = 1f, offset: Long = 0L) = NowSinging(
        song = SongsModel(),
        cover = null,
        playing = playing,
        durationMs = 200_000L,
        linesKey = "",
        lines = emptyList(),
        positionMs = position,
        takenAt = 1_000L,
        speed = speed,
        offsetMs = offset,
    )

    @Test
    fun thePositionMovesOnWhileTheSongPlays() {
        assertEquals(10_500L, moment().position(1_500L))
        assertEquals(11_000L, moment(speed = 2f).position(1_500L))
        assertEquals(10_000L, moment(playing = false).position(1_500L))
    }

    @Test
    fun thePositionStopsAtTheEnd() {
        assertEquals(200_000L, moment(position = 199_900L).position(5_000L))
    }

    @Test
    fun aLaterTimingMakesTheWordsLater() {
        val plain = moment().lyricsAt(1_000L)
        assertEquals(plain - 300L, moment(offset = 300L).lyricsAt(1_000L))
    }

    @Test
    fun linesKeepTheirWordTimes() {
        val lines = NowSinging.linesOf(
            listOf(
                WidgetLyrics.Line(0L, 900L, "one two", listOf(WidgetLyrics.Word(0, 3, 0L, 400L), WidgetLyrics.Word(4, 7, 400L, 900L))),
                WidgetLyrics.Line(1_000L, 1_900L, "three"),
            ),
        )
        assertArrayEquals(longArrayOf(4L, 7L, 400L, 900L), lines[0].words!![1])
        assertNull(lines[1].words)
        assertEquals("three", lines[1].text)
    }
}
