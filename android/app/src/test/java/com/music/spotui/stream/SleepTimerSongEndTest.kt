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
package com.music.spotui.stream

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a change of song ends the sleep timer "End of this song", and when it moves on with it. */
class SleepTimerSongEndTest {
    private val end = SleepTimer.SongEnd()

    @Test
    fun aSkipInTheMiddleOfASongIsNotItsEnd() {
        end.seen(120_000, true, 1_000)
        assertFalse(end.reached(2_000))
        // While the next song loads its length is unknown and nothing plays.
        end.seen(-1, false, 3_000)
        assertFalse(end.reached(3_500))
    }

    @Test
    fun aSongThatBlendsIntoTheNextHasEnded() {
        end.seen(11_500, true, 1_000)
        // The player may report the next song before the change is noticed.
        end.seen(200_000, true, 2_000)
        assertTrue(end.reached(2_500))
        end.reset()
        assertFalse(end.reached(2_600))
    }

    @Test
    fun goingBackFromTheEndForgetsIt() {
        end.seen(4_000, true, 1_000)
        for (at in 2_000L..6_000L step 1_000L) end.seen(150_000, true, at)
        assertFalse(end.reached(6_500))
    }

    @Test
    fun aPlayerElsewhereIsPausedBeforeItGoesOnByItself() {
        assertFalse(SleepTimer.endsNow(SleepTimer.END_OF_SONG, 700, false))
        assertTrue(SleepTimer.endsNow(SleepTimer.END_OF_SONG, 650, false))
        assertFalse("the phone plays the song to its end", SleepTimer.endsNow(SleepTimer.END_OF_SONG, 0, true))
        for (here in listOf(true, false)) {
            assertFalse(SleepTimer.endsNow(SleepTimer.MINUTES, 1, here))
            assertTrue(SleepTimer.endsNow(SleepTimer.MINUTES, 0, here))
            assertFalse(SleepTimer.endsNow(SleepTimer.OFF, 0, here))
        }
    }

    @Test
    fun aSongOfUnknownLengthEndsWithTheChange() {
        end.seen(-1, true, 1_000)
        assertTrue(end.reached(2_000))
    }
}
