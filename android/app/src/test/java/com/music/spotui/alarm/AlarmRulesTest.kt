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
package com.music.spotui.alarm

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases that are decided by [AlarmRules]. */
class AlarmRulesTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val tokyo = ZoneId.of("Asia/Tokyo")

    /** Wednesday evening. */
    private val evening = at("2026-12-30T22:00")
    private val once = AlarmPlan(on = true, minute = 7 * 60, days = 0, setAt = evening)
    private val daily = once.copy(days = AlarmPlan.EVERY_DAY)

    private fun at(text: String, zone: ZoneId = berlin): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun look(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId = berlin): AlarmStep {
        val step = AlarmRules.look(plan, state, now, zone)
        // Asking once more at the same moment changes nothing, except that a miss is told once.
        val again = AlarmRules.look(plan, step.state, now, zone)
        assertEquals(step.state, again.state)
        assertEquals(step.rings, again.rings)
        assertEquals(0L, again.missed)
        return step
    }

    private fun planned(plan: AlarmPlan, now: Long = evening, zone: ZoneId = berlin) = look(plan, AlarmState(), now, zone).state

    @Test
    fun `an ordinary morning rings at the minute and plans the next day`() {
        val state = planned(daily)
        assertEquals(at("2026-12-31T07:00"), state.planned)
        assertFalse(look(daily, state, at("2026-12-31T06:59")).rings)
        val step = look(daily, state, at("2026-12-31T07:00"))
        assertTrue(step.rings)
        val ended = AlarmRules.ended(daily, step.state, at("2026-12-31T07:03"), berlin)
        assertEquals(at("2027-01-01T07:00"), ended.wakeAt)
        assertFalse(look(daily, ended.state, at("2026-12-31T07:04")).rings)
    }

    @Test
    fun `it rings only on the chosen days`() {
        val weekend = once.copy(days = AlarmPlan.WEEKEND)
        assertEquals(at("2027-01-02T07:00"), planned(weekend).planned)
        val workdays = once.copy(days = AlarmPlan.WORKDAYS)
        assertEquals(at("2027-01-04T07:00"), workdays.next(at("2027-01-01T07:00"), berlin))
        val sunday = once.with(DayOfWeek.SUNDAY, true)
        assertEquals(at("2027-01-10T07:00"), sunday.next(at("2027-01-03T07:00"), berlin))
        assertEquals(0, sunday.with(DayOfWeek.SUNDAY, false).days)
    }

    @Test
    fun `without days it rings once and is over`() {
        val state = planned(once)
        assertFalse(AlarmRules.isOver(once, state))
        val rings = look(once, state, at("2026-12-31T07:00")).state
        assertFalse(AlarmRules.isOver(once, rings))
        val snoozed = AlarmRules.snooze(rings, at("2026-12-31T07:01"))
        assertFalse(AlarmRules.isOver(once, snoozed))
        val ended = AlarmRules.ended(once, snoozed, at("2026-12-31T07:02"), berlin)
        assertEquals(0L, ended.wakeAt)
        assertTrue(AlarmRules.isOver(once, ended.state))
        assertEquals(0L, look(once, ended.state, at("2027-01-01T07:00")).wakeAt)
    }

    @Test
    fun `a single alarm that is set again rings again`() {
        val over = AlarmState(plan = once.setAt, done = at("2026-12-31T07:00"))
        val again = once.copy(setAt = at("2026-12-31T21:00"))
        assertEquals(at("2027-01-01T07:00"), look(again, over, again.setAt).wakeAt)
    }

    @Test
    fun `a restart before the alarm plans it for the same moment`() {
        val state = planned(daily)
        assertEquals(state, look(daily, state, at("2026-12-31T03:00")).state)
    }

    @Test
    fun `a restart over the alarm still rings within half an hour`() {
        val state = planned(once)
        assertTrue(look(once, state, at("2026-12-31T07:29")).rings)
        val late = look(once, state, at("2026-12-31T07:31"))
        assertFalse(late.rings)
        assertEquals(at("2026-12-31T07:00"), late.missed)
        assertTrue(AlarmRules.isOver(once, late.state))
        assertEquals(at("2027-01-01T07:00"), look(daily, planned(daily), at("2026-12-31T09:00")).wakeAt)
    }

    @Test
    fun `a phone that was off over two alarms rings for the one that has just passed`() {
        val step = look(daily, planned(daily), at("2027-01-01T07:05"))
        assertTrue(step.rings)
        assertEquals(at("2027-01-01T07:00"), step.state.done)
        assertEquals(at("2027-01-02T07:00"), step.wakeAt.takeIf { it != 0L } ?: step.state.planned)
        // Also when the one before still rang as the battery ran out, or was put off.
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        assertTrue(look(daily, rings, at("2027-01-01T07:05")).rings)
        assertTrue(look(daily, AlarmRules.snooze(rings, at("2026-12-31T07:01")), at("2027-01-01T07:05")).rings)
    }

    /** With a full storage, or a damaged file, only the plan is known when Android wakes the app. */
    @Test
    fun `an alarm whose notes are lost rings all the same`() {
        for (plan in listOf(once, daily)) for (known in listOf(AlarmState(), AlarmState(plan = 7L, planned = 9L), AlarmState(plan = plan.setAt))) {
            val step = look(plan, known, at("2026-12-31T07:00"))
            assertTrue("$plan $known", step.rings)
            val ended = AlarmRules.ended(plan, step.state, at("2026-12-31T07:01"), berlin).state
            assertFalse(look(plan, ended, at("2026-12-31T07:02")).rings)
        }
        // The notes still name the alarm of the day before.
        val old = AlarmState(plan = daily.setAt, planned = at("2026-12-31T07:00"))
        assertTrue(look(daily, old, at("2027-01-01T07:00")).rings)
        // What was set after the time is for the next day.
        val later = daily.copy(setAt = at("2026-12-31T07:01"))
        assertEquals(at("2027-01-01T07:00"), look(later, AlarmState(), at("2026-12-31T07:02")).wakeAt)
    }

    @Test
    fun `a time zone in which the alarm has just passed rings`() {
        // From seven in Berlin to twenty past in a zone further east.
        val east = ZoneId.of("Europe/Helsinki")
        val now = at("2026-12-31T07:20", east)
        val step = look(daily, planned(daily), now, east)
        assertTrue(step.rings)
        assertEquals(at("2027-01-01T07:00", east), step.state.planned)
    }

    @Test
    fun `a restored alarm does not ring for a time before that`() {
        val now = at("2026-12-31T07:10")
        for (plan in listOf(once, daily)) {
            val step = look(plan, AlarmRules.begin(plan, now, berlin), now)
            assertFalse(step.rings)
            assertEquals(if (plan.days == 0) 0L else at("2027-01-01T07:00"), step.wakeAt)
        }
        assertEquals(at("2026-12-31T07:00"), look(once, AlarmRules.begin(once, evening, berlin), evening).wakeAt)
        assertEquals(AlarmState(), AlarmRules.begin(once.copy(on = false), now, berlin))
    }

    @Test
    fun `an alarm missed days ago is not told`() {
        assertEquals(0L, look(daily, planned(daily), at("2027-01-05T09:00")).missed)
    }

    @Test
    fun `a crash or restart while it rings goes on ringing`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        assertTrue(look(daily, rings, at("2026-12-31T07:10")).rings)
        val late = look(daily, rings, at("2026-12-31T07:45"))
        assertFalse(late.rings)
        assertEquals(at("2026-12-31T07:00"), late.missed)
        assertEquals(at("2027-01-01T07:00"), late.wakeAt)
    }

    @Test
    fun `a snooze lasts ten minutes, also over a restart`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        val snoozed = AlarmRules.snooze(rings, at("2026-12-31T07:02"))
        val step = look(daily, snoozed, at("2026-12-31T07:05"))
        assertFalse(step.rings)
        assertEquals(at("2026-12-31T07:12"), step.wakeAt)
        assertTrue(look(daily, step.state, at("2026-12-31T07:12")).rings)
        // The phone was off until later.
        val missed = look(daily, snoozed, at("2026-12-31T08:00"))
        assertFalse(missed.rings)
        assertEquals(at("2026-12-31T07:12"), missed.missed)
        assertEquals(at("2027-01-01T07:00"), missed.wakeAt)
    }

    @Test
    fun `a snooze over the next alarm loses neither`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        val step = look(daily, AlarmRules.snooze(rings, at("2026-12-31T07:00")), at("2027-01-01T07:05"))
        assertEquals(at("2027-01-02T07:00"), step.wakeAt)
    }

    @Test
    fun `another time zone keeps the time of day`() {
        val state = planned(daily)
        val now = at("2026-12-31T01:00")
        // In Tokyo it is nine in the morning then.
        assertEquals(at("2027-01-01T07:00", tokyo), look(daily, state, now, tokyo).wakeAt)
        assertEquals(at("2027-01-01T07:00", tokyo), look(once, planned(once), now, tokyo).wakeAt)
    }

    @Test
    fun `a clock moved forward over the alarm counts as late`() {
        assertTrue(look(daily, planned(daily), at("2026-12-31T07:20")).rings)
        assertEquals(at("2026-12-31T07:00"), look(daily, planned(daily), at("2026-12-31T12:00")).missed)
    }

    @Test
    fun `a clock moved back does not ring twice on a day`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        val ended = AlarmRules.ended(daily, rings, at("2026-12-31T07:01"), berlin).state
        assertEquals(at("2027-01-01T07:00"), look(daily, ended, at("2026-12-31T06:00")).wakeAt)
    }

    @Test
    fun `a wrong date in the future does not hold later alarms back`() {
        val future = look(daily, planned(daily), at("2030-05-01T12:00")).state
        assertEquals(at("2026-12-31T07:00"), look(daily, future, at("2026-12-30T23:00")).wakeAt)
        // Set while the date was wrong, and put right afterwards.
        val wrong = once.copy(setAt = at("2030-05-01T12:00"))
        assertEquals(at("2026-12-31T07:00"), look(wrong, planned(wrong, wrong.setAt), evening).wakeAt)
    }

    @Test
    fun `a clock moved back while it rings or is put off keeps it`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        assertTrue(look(daily, rings, at("2026-12-31T05:00")).rings)
        val snoozed = AlarmRules.snooze(rings, at("2026-12-31T07:00"))
        assertEquals(at("2026-12-31T05:10"), look(daily, snoozed, at("2026-12-31T05:00")).wakeAt)
    }

    @Test
    fun `the clock changes in spring and autumn`() {
        // 28 March 2027: from 2:00 to 3:00. 31 October 2027: from 3:00 back to 2:00.
        val half = daily.copy(minute = 2 * 60 + 30)
        assertEquals(at("2027-03-28T03:30"), half.next(at("2027-03-27T12:00"), berlin))
        assertEquals(at("2027-03-29T02:30"), half.next(at("2027-03-28T03:30"), berlin))
        val first = half.next(at("2027-10-30T12:00"), berlin)
        assertEquals(java.time.Instant.parse("2027-10-31T00:30:00Z").toEpochMilli(), first)
        val rang = look(half, AlarmState(plan = half.setAt, planned = first), first).state
        assertEquals(at("2027-11-01T02:30"), AlarmRules.ended(half, rang, first + 60_000L, berlin).wakeAt)
        assertEquals(at("2027-03-28T07:00"), daily.next(at("2027-03-27T07:00"), berlin))
    }

    @Test
    fun `turning it off ends everything, another time ends the snooze`() {
        val rings = look(daily, planned(daily), at("2026-12-31T07:00")).state
        val off = look(daily.copy(on = false), rings, at("2026-12-31T07:01"))
        assertFalse(off.rings)
        assertEquals(0L, off.wakeAt)
        val later = daily.copy(minute = 8 * 60, setAt = at("2026-12-31T07:01"))
        val step = look(later, AlarmRules.snooze(rings, at("2026-12-31T07:00")), at("2026-12-31T07:01"))
        assertFalse(step.rings)
        assertEquals(at("2026-12-31T08:00"), step.wakeAt)
    }

    @Test
    fun `a single alarm out of an old backup stays quiet`() {
        val step = look(once, AlarmState(), at("2027-06-01T12:00"))
        assertEquals(0L, step.wakeAt)
        assertEquals(0L, step.missed)
        assertTrue(AlarmRules.isOver(once, step.state))
        assertEquals(at("2027-06-02T07:00"), look(daily, AlarmState(), at("2027-06-01T12:00")).wakeAt)
    }

    @Test
    fun `every minute of a year is followed by a next alarm`() {
        var now = evening
        val state = AlarmState(plan = daily.setAt)
        repeat(3000) {
            now += 175 * 60_000L
            val next = look(daily, state, now).wakeAt
            assertTrue(next > now && next - now <= 25 * 3_600_000L)
        }
    }

    /** Android delivers such an alarm up to three quarters of the remaining time late. */
    @Test
    fun `an alarm that is not exact rings within three minutes`() {
        val ring = at("2026-12-31T07:00")
        for (late in listOf(0.0, 0.3, 0.75)) {
            var now = evening
            var steps = 0
            while (now < ring) {
                val planned = AlarmRules.approach(now, ring)
                assertTrue("goes on", planned > now)
                now = planned + ((planned - now) * late).toLong()
                steps++
            }
            assertTrue("$late: ${(now - ring) / 1000} s late", now - ring <= 3 * 60_000L)
            // Android allows a sleeping phone seven of them in an hour.
            assertTrue("$late: $steps steps", steps <= 12)
        }
    }
}
