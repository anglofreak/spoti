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

/**
 * Decides what is heard while the alarm rings, and how loud. The chosen music goes first. When none is
 * heard for [WAIT] milliseconds, whatever the reason, the phone's own alarm sound begins; it leaves
 * again once music is heard. Both rise together from quiet to full.
 *
 * It only calculates. [AlarmService] asks it several times a second and says what it hears.
 */
internal class AlarmSound(private var startedAt: Long) {
    /** The levels are shares of the phone's alarm volume, from 0 to 1. */
    data class Mix(
        val music: Float,
        val phone: Float,
        /** A call goes on: only a short quiet tone is heard now and then. */
        val inCall: Boolean = false,
        val vibrates: Boolean = false,
    )

    private var heardSince = NEVER
    private var lastHeard = NEVER
    private var phoneOn = false
    private var phoneShare = 0f
    private var wasInCall = false
    private var askedAt = startedAt

    /**
     * The levels at [now], in milliseconds of a clock that only goes forward. [musicHeard]: samples
     * that can be heard came out of the player since the last time. [silent]: the phone's alarm volume is 0.
     */
    fun mix(now: Long, musicHeard: Boolean, inCall: Boolean, silent: Boolean = false): Mix {
        val passed = (now - askedAt).coerceAtLeast(0L)
        askedAt = now
        if (inCall) {
            wasInCall = true
            return Mix(0f, 0f, inCall = true, vibrates = true)
        }
        if (wasInCall) {
            // After the call it begins as if it was due now.
            wasInCall = false
            startedAt = now
            lastHeard = NEVER
            heardSince = NEVER
            phoneOn = false
            phoneShare = 0f
        }
        if (musicHeard) {
            if (heardSince == NEVER) heardSince = now
            lastHeard = now
        } else if (now - lastHeard > GAP) {
            heardSince = NEVER
        }
        if (phoneOn) {
            if (heardSince != NEVER && now - heardSince >= SURE) phoneOn = false
        } else if (now - maxOf(startedAt, lastHeard) >= WAIT) {
            phoneOn = true
        }
        phoneShare = if (phoneOn) 1f else (phoneShare - passed / FADE_MS).coerceAtLeast(0f)
        val level = rise(now - startedAt)
        val unheeded = now - startedAt >= UNHEEDED
        return Mix(level, level * phoneShare, vibrates = silent || phoneOn && level >= 1f || unheeded)
    }

    companion object {
        /** So long nothing may be heard before the phone's alarm sound begins. */
        const val WAIT = 8_000L

        /** Music has to be heard for this long before the phone's alarm sound leaves. */
        const val SURE = 2_000L

        /** A shorter pause between two samples that are heard is part of the music. */
        private const val GAP = 1_500L
        private const val FADE_MS = 2_000f

        /** From quiet to full. */
        const val RISE = 45_000L

        /** After this time the phone vibrates as well. */
        const val UNHEEDED = 2 * 60_000L

        private const val QUIET = 0.05f
        private const val NEVER = Long.MIN_VALUE / 4

        /** The level [passed] milliseconds after the begin. The ear hears a square as an even rise. */
        fun rise(passed: Long): Float {
            val share = (passed.toFloat() / RISE).coerceIn(0f, 1f)
            return QUIET + (1f - QUIET) * share * share
        }
    }
}
