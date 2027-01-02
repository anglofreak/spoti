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
package com.music.spotui.device

import com.music.spotui.play.ChosenList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a device that connects starts music, and when it does not. */
class AutoplayRulesTest {
    private val resume = OnConnect(null)
    private val list = OnConnect(ChosenList(ChosenList.Kind.PLAYLIST, "1", "Drive"))
    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    private fun decide(choice: OnConnect?, moment: Moment = Moment(), gone: Long = 0L, cut: Long = 0L) =
        AutoplayRules.decide(choice, moment, now, gone, cut)

    @Test
    fun `a device does what was chosen for it`() {
        assertEquals(Start.NOTHING, decide(null))
        assertEquals(Start.RESUME, decide(resume))
        assertEquals(Start.LIST, decide(list))
        assertEquals(Start.LIST, decide(list, gone = now - 8 * 60 * minute))
    }

    @Test
    fun `nothing starts at a wrong moment`() {
        val wrong = listOf(
            Moment(inCall = true), Moment(soundPlays = true), Moment(playing = true), Moment(inCar = true), Moment(night = true), Moment(alarm = true), Moment(justStarted = true),
        )
        for (moment in wrong) for (choice in listOf(resume, list)) {
            assertEquals("$moment", Start.NOTHING, decide(choice, moment))
            assertEquals("$moment", Start.NOTHING, decide(choice, moment, gone = now - minute, cut = now - minute))
        }
    }

    @Test
    fun `the app may be opened with music in the car and at night, but not into a call or other music`() {
        for (moment in listOf(Moment(), Moment(inCar = true), Moment(night = true), Moment(justStarted = true))) assertFalse("$moment", moment.isWrongToOpen)
        for (moment in listOf(Moment(inCall = true), Moment(soundPlays = true), Moment(playing = true), Moment(alarm = true))) assertTrue("$moment", moment.isWrongToOpen)
    }

    @Test
    fun `a device that comes and goes starts nothing by itself`() {
        for (away in listOf(0L, 5_000L, 3 * minute, 9 * minute)) {
            assertEquals(Start.NOTHING, decide(list, gone = now - away))
            assertEquals(Start.NOTHING, decide(resume, gone = now - away))
            // The music had been stopped long before.
            assertEquals(Start.NOTHING, decide(resume, gone = now - away, cut = now - away - 5 * minute))
        }
    }

    @Test
    fun `music that the lost connection stopped goes on, and no list begins anew`() {
        for (choice in listOf(resume, list)) {
            assertEquals(Start.RESUME, decide(choice, gone = now - 2 * minute, cut = now - 2 * minute))
            assertEquals(Start.RESUME, decide(choice, gone = now - 2 * minute, cut = now - 2 * minute + 3_000))
        }
        assertEquals(Start.NOTHING, decide(null, gone = now - 2 * minute, cut = now - 2 * minute))
    }

    @Test
    fun `a clock that was set back does not hold a device up`() {
        assertEquals(Start.LIST, decide(list, gone = now + 60 * minute))
    }
}
