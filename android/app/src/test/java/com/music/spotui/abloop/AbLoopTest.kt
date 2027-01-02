/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/abloop/AbLoopTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.abloop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AbLoopTest {

    @Test
    fun `B needs an A on the same song and some distance`() {
        assertNull(AbLoop.markB(null, "s", 5_000, 60_000))
        val a = AbLoop.markA(null, "s", 10_000)
        assertNull(AbLoop.markB(a, "other", 20_000, 60_000))
        assertNull(AbLoop.markB(a, "s", 10_200, 60_000))
        assertEquals(AbLoopMarkers("s", 10_000, 20_000), AbLoop.markB(a, "s", 20_000, 60_000))
    }

    @Test
    fun `B stays clear of the song end`() {
        val a = AbLoop.markA(null, "s", 10_000)
        assertEquals(60_000L - AbLoop.END_GUARD_MS, AbLoop.markB(a, "s", 60_000, 60_000)!!.endMs)
    }

    @Test
    fun `moving A past B drops B`() {
        val loop = AbLoopMarkers("s", 10_000, 20_000)
        assertEquals(AbLoopMarkers("s", 5_000, 20_000), AbLoop.markA(loop, "s", 5_000))
        assertEquals(AbLoopMarkers("s", 25_000, null), AbLoop.markA(loop, "s", 25_000))
    }

    @Test
    fun `long-press cycles A then B then off`() {
        val a = AbLoop.cycle(null, "s", 1_000, 60_000)
        assertEquals(AbLoopMarkers("s", 1_000, null), a)
        val ab = AbLoop.cycle(a, "s", 9_000, 60_000)
        assertEquals(AbLoopMarkers("s", 1_000, 9_000), ab)
        assertNull(AbLoop.cycle(ab, "s", 12_000, 60_000))
        // B too close to A re-marks A instead of failing silently.
        assertEquals(AbLoopMarkers("s", 1_100, null), AbLoop.cycle(a, "s", 1_100, 60_000))
    }

    @Test
    fun `checks are scheduled for when B is reached at the current speed`() {
        val loop = AbLoopMarkers("s", 1_000, 9_000)
        assertEquals(AbLoopAction.CheckAfter(2_000), AbLoop.decide(loop, 5_000, 2f, passedB = false))
        assertEquals(AbLoopAction.SeekTo(1_000), AbLoop.decide(loop, 8_990, 1f, passedB = false))
        // A check that fires late still loops.
        assertEquals(AbLoopAction.SeekTo(1_000), AbLoop.decide(loop, 9_400, 1f, passedB = false))
        // After the user sought beyond B, playback continues.
        assertEquals(AbLoopAction.Idle, AbLoop.decide(loop, 9_400, 1f, passedB = true))
        assertEquals(AbLoopAction.Idle, AbLoop.decide(AbLoopMarkers("s", 1_000), 5_000, 1f, passedB = false))
    }
}
