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
import java.time.Instant
import java.time.ZoneId

/**
 * When the alarm rings: at the [minute] of the day, on the [days], or once when no day is chosen.
 * [setAt] is the moment of the last change, which tells one setting of the alarm from the next.
 */
internal data class AlarmPlan(
    val on: Boolean = false,
    val minute: Int = 7 * 60,
    val days: Int = 0,
    val setAt: Long = 0L,
) {
    fun rings(day: DayOfWeek): Boolean = days and bit(day) != 0

    fun with(day: DayOfWeek, chosen: Boolean): AlarmPlan = copy(days = if (chosen) days or bit(day) else days and bit(day).inv())

    /**
     * The next moment after [after] at which the clock in [zone] shows the time on a chosen day, or
     * on any day when none is chosen. Where the clock jumps over the time in spring, that is the
     * moment it would have been; where the time comes twice in autumn, it is the first one.
     */
    fun next(after: Long, zone: ZoneId): Long {
        var day = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        while (true) {
            if (days == 0 || rings(day.dayOfWeek)) {
                val moment = day.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli()
                if (moment > after) return moment
            }
            day = day.plusDays(1)
        }
    }

    companion object {
        /** All seven days. */
        const val EVERY_DAY = 0b1111111

        /** Monday to Friday. */
        const val WORKDAYS = 0b0011111

        const val WEEKEND = 0b1100000

        private fun bit(day: DayOfWeek): Int = 1 shl (day.value - 1)
    }
}

/**
 * What became of the alarm so far. All moments are in milliseconds since 1970, and 0 for none.
 *
 * It is kept in storage at every step, so that a restart, an update or a crash at any point finds out
 * what was planned, what rings and what was put off.
 */
internal data class AlarmState(
    /** [AlarmPlan.setAt] of the plan that the rest belongs to. */
    val plan: Long = 0L,
    /** The moment Android was asked to wake the app for. */
    val planned: Long = 0L,
    /** The last planned moment that rang. A snooze after it does not count. */
    val done: Long = 0L,
    /** Since when the alarm rings. */
    val ringing: Long = 0L,
    /** Until when it is put off. */
    val snoozed: Long = 0L,
)

/** What follows from an [AlarmPlan] and an [AlarmState] at a moment. */
internal data class AlarmStep(
    val state: AlarmState,
    /** The alarm rings now. */
    val rings: Boolean = false,
    /** The alarm passed unheard at this moment, or 0. */
    val missed: Long = 0L,
) {
    /** When Android has to wake the app next, or 0 when nothing is planned. */
    val wakeAt: Long get() = if (state.snoozed != 0L) state.snoozed else state.planned
}

/** The rules of the alarm. They only calculate, so every case can be tested. */
internal object AlarmRules {
    private const val MINUTE = 60_000L

    /** An alarm that comes late, for example because the phone restarted, still rings within this time. */
    const val LATE = 30 * MINUTE

    /** An alarm that nobody stops ends after this time. */
    const val LONGEST = 30 * MINUTE

    const val SNOOZE = 10 * MINUTE

    /** From here on an inexact alarm is planned for the time itself; it then comes at most three minutes late. */
    private const val NEAR = 4 * MINUTE

    /** An alarm that was missed longer ago than this is no longer worth a word. */
    private const val OLD = 24 * 60 * MINUTE

    /**
     * Looks what is due [now] and what comes next. It is asked whenever Android woke the app for the
     * alarm, after a restart, an update, a change of the clock or of the alarm, and when the app starts;
     * asking once more changes nothing.
     */
    fun look(plan: AlarmPlan, before: AlarmState, now: Long, zone: ZoneId): AlarmStep {
        if (!plan.on) return AlarmStep(AlarmState())
        // Another time or other days: what was planned, rang or was put off belonged to the old ones.
        val state = if (before.plan == plan.setAt) before else AlarmState(plan = plan.setAt)
        return when {
            state.ringing != 0L -> ringing(plan, state, now, zone)
            state.snoozed != 0L -> snoozed(plan, state, now, zone)
            state.planned in 1..now -> due(plan, state, state.planned, now, zone)
            else -> waiting(plan, state, now, zone)
        }
    }

    /** It rang when the app was ended: it goes on, unless that is too long ago. */
    private fun ringing(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): AlarmStep {
        val since = now - state.ringing
        // The clock was moved back meanwhile, so nobody knows how long it has rung.
        if (since < 0) return AlarmStep(state.copy(ringing = now), rings = true)
        if (since < LONGEST) return AlarmStep(state, rings = true)
        return waiting(plan, state.copy(ringing = 0L), now, zone).copy(missed = state.done.takeIf { now - it < OLD } ?: 0L)
    }

    /**
     * Nothing planned is due. A moment that passed lately without a word rings now: the phone may have been
     * off over the alarm of the day before as well, have come to another time zone, or have lost its notes.
     */
    private fun waiting(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): AlarmStep {
        val late = unheard(plan, state, now, zone)
        return if (late != 0L) rings(plan, state, late, now, zone) else AlarmStep(state.copy(planned = following(plan, state, now, zone)))
    }

    /** The moment of [plan] within the last [LATE] that has not rung, or 0. */
    private fun unheard(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): Long {
        if (plan.days == 0 && state.done != 0L) return 0L
        val at = plan.next(maxOf(now - LATE - 1, plan.setAt), zone)
        return if (at in state.done + 1..now) at else 0L
    }

    /** What is known of a [plan] that came from somewhere else [now], as with a backup. It does not ring for a time before that. */
    fun begin(plan: AlarmPlan, now: Long, zone: ZoneId): AlarmState {
        val state = AlarmState(plan = plan.setAt)
        return if (plan.on) state.copy(done = unheard(plan, state, now, zone)) else AlarmState()
    }

    private fun rings(plan: AlarmPlan, state: AlarmState, done: Long, now: Long, zone: ZoneId): AlarmStep {
        val next = state.copy(done = done, ringing = now)
        return AlarmStep(next.copy(planned = following(plan, next, now, zone)), rings = true)
    }

    private fun snoozed(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): AlarmStep {
        // The clock was moved back: the rest is never longer than a whole snooze.
        if (state.snoozed - now > SNOOZE) return AlarmStep(state.copy(snoozed = now + SNOOZE))
        if (state.snoozed > now) return AlarmStep(state)
        return due(plan, state.copy(snoozed = 0L), state.snoozed, now, zone)
    }

    private fun due(plan: AlarmPlan, state: AlarmState, at: Long, now: Long, zone: ZoneId): AlarmStep {
        if (now - at <= LATE) return rings(plan, state, if (at == state.planned) at else state.done, now, zone)
        // It did not ring, so it still does if only the date was wrong and is put right.
        return waiting(plan, state.copy(planned = 0L), now, zone).copy(missed = if (now - at < OLD) at else 0L)
    }

    /** What comes after [now], or 0 when a single alarm has had its turn. */
    private fun following(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): Long {
        if (plan.days == 0) {
            if (state.done != 0L) return 0L
            // One that waits goes on doing so in another time zone, also where the hour has passed today.
            // A clock that was moved back must not leave it waiting for the old date.
            val next = plan.next(if (state.planned != 0L) now else minOf(plan.setAt, now), zone)
            // Its time passed while nothing was planned, as with an old backup.
            return if (next > now) next else 0L
        }
        val next = plan.next(now, zone)
        // The clock was moved back over a moment that already rang.
        return if (next == state.done) plan.next(next, zone) else next
    }

    /**
     * When an alarm that is not exact has to be planned for, to ring near [at]. Android may deliver it late
     * by three quarters of the time that is left. It is therefore planned so that it comes before [at] even
     * then, and from there again for the shorter rest.
     */
    fun approach(now: Long, at: Long): Long = if (at - now <= NEAR) at else now + (at - now) * 4 / 7

    /** The listener puts it off [now]. */
    fun snooze(state: AlarmState, now: Long): AlarmState = state.copy(ringing = 0L, snoozed = now + SNOOZE)

    /** The listener ends it, while it rings or is put off. */
    fun ended(plan: AlarmPlan, state: AlarmState, now: Long, zone: ZoneId): AlarmStep {
        val quiet = state.copy(ringing = 0L, snoozed = 0L)
        return AlarmStep(quiet.copy(planned = following(plan, quiet, now, zone)))
    }

    /** Whether nothing of [plan] is left: a single alarm that rang, was missed or is too old. */
    fun isOver(plan: AlarmPlan, state: AlarmState): Boolean =
        plan.days == 0 && state.plan == plan.setAt && state.planned == 0L && state.ringing == 0L && state.snoozed == 0L
}
