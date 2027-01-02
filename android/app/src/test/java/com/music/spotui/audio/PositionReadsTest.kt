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

package com.music.spotui.audio

import android.os.SystemClock
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PositionReadsTest {
    private val reads = PositionReads().apply { read(0) }
    private var outputUs = 0L

    /** The output has moved on since it was asked last. */
    private fun PositionReads.read() = read(++outputUs)

    private fun pass(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    private fun position(reported: Long, rate: Float = 1f) =
        reads.positionAt(SystemClock.elapsedRealtimeNanos(), rate) { reported }

    @Test
    fun theReportedPositionIsCountedOnFromTheLastRead() {
        reads.read()
        pass(175)
        assertEquals(10_175.0, position(10_000), 0.001)
        assertEquals(10_218.75, position(10_000, rate = 1.25f), 0.001)
        assertEquals(10_148.75, position(10_000, rate = 0.85f), 0.001)
    }

    @Test
    fun whatStandsStillIsReportedAsItIs() {
        pass(500)
        assertEquals(10_000.0, position(10_000), 0.0)
        reads.read()
        reads.stopped()
        pass(500)
        assertEquals(10_000.0, position(10_000), 0.0)
    }

    @Test
    fun nothingIsCountedOnUntilTheFirstSoundIsHeard() {
        reads.stopped()
        repeat(3) {
            reads.read(5_000)
            pass(100)
            assertEquals(10_000.0, position(10_000), 0.0)
        }
        reads.read(6_000)
        pass(100)
        assertEquals(10_100.0, position(10_000), 0.001)
    }

    @Test
    fun theSamePositionTwiceIsNoStandstill() {
        reads.read(1_000)
        pass(5)
        reads.read(1_000)
        pass(95)
        assertEquals(10_100.0, position(10_000), 0.001)
        reads.read(1_000)
        assertEquals(10_000.0, position(10_000), 0.0)
        pass(100)
        reads.read(2_000)
        pass(100)
        assertEquals(10_100.0, position(10_000), 0.001)
    }

    @Test
    fun aMomentJustBeforeTheReadCountsBack() {
        pass(100)
        val at = SystemClock.elapsedRealtimeNanos()
        pass(2)
        reads.read()
        pass(1)
        assertEquals(9_998.0, reads.positionAt(at, 1f) { 10_000 }, 0.001)
    }

    @Test
    fun aReadDuringTheQuestionIsNotMixedWithTheOneBefore() {
        reads.read()
        pass(170)
        var asked = 0
        val position = reads.positionAt(SystemClock.elapsedRealtimeNanos(), 1f) {
            if (asked++ == 0) {
                reads.read()
                pass(1)
                10_000
            } else {
                10_170
            }
        }
        assertEquals(10_170.0, position, 0.001)
    }

    @Test
    fun aPositionThatThePlayerHasNotTakenOverYetHoldsSinceTheReadBefore() {
        reads.read(1_000_000)
        pass(100)
        assertEquals(10_100.0, position(10_000), 0.001)
        pass(90)
        reads.read(1_190_000)
        pass(8)
        // The player still gives the place of the read before, which is 190 ms behind.
        assertEquals(10_198.0, position(10_000), 0.001)
        assertEquals(10_198.0, position(10_190), 0.001)
        // So it does when the main thread was busy for longer.
        pass(100)
        assertEquals(10_298.0, position(10_000), 0.001)
    }

    @Test
    fun theNextSongIsAtAnotherPlaceOfTheOutput() {
        reads.read(1_000_000)
        pass(100)
        position(10_000)
        reads.read(1_190_000)
        pass(30)
        assertEquals(40.0, position(10), 0.001)
        reads.read(1_380_000)
        assertEquals(200.0, position(200), 0.001)
    }

    @Test
    fun aDistanceThatWasWrongIsFoundOut() {
        // The first position that was asked for was still the one of an earlier read.
        reads.read(1_000_000)
        pass(200)
        reads.read(1_200_000)
        pass(30)
        position(10_000)
        for (step in 2..4) {
            pass(170)
            reads.read(1_000_000L + step * 200_000)
            pass(30)
            assertEquals(10_030.0 + step * 200, position(10_000L + step * 200), 0.001)
        }
        // From here on the player is 200 ms further back, where an earlier read fits as well. That is believed once.
        for (step in 5..7) {
            pass(170)
            reads.read(1_000_000L + step * 200_000)
            pass(30)
            assertEquals((if (step == 5) 10_030.0 else 9_830.0) + step * 200, position(9_800L + step * 200), 0.001)
        }
    }

    @Test
    fun readsThatFollowEachOtherAtOnceAreToldApart() {
        for (step in 0..20) {
            reads.read(1_000_000L + step * 200_000)
            pass(4)
            reads.read(1_004_000L + step * 200_000)
            pass(96)
            assertEquals(10_100.0 + step * 200, position(10_004L + step * 200), 0.001)
            pass(100)
        }
    }

    @Test
    fun aPlaybackThreadThatNoLongerWorksIsNotFollowedForever() {
        reads.read()
        pass(60_000)
        assertEquals(12_000.0, position(10_000), 0.001)
    }
}
