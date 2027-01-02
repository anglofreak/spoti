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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is heard while the alarm rings, whatever happens to the chosen music. */
class AlarmSoundTest {
    private val start = 5_000_000L
    private val sound = AlarmSound(start)
    private var now = start

    /** Lets [ms] pass in steps as the service takes them. */
    private fun pass(ms: Long, heard: Boolean = false, inCall: Boolean = false, silent: Boolean = false): AlarmSound.Mix {
        var mix = AlarmSound.Mix(0f, 0f)
        repeat((ms / 250).toInt()) {
            now += 250
            mix = sound.mix(now, heard, inCall, silent)
        }
        return mix
    }

    @Test
    fun `music that comes at once is the only sound`() {
        pass(3_000)
        repeat(20) {
            val mix = pass(3_000, heard = true)
            assertEquals(0f, mix.phone, 0f)
            assertTrue(mix.music > 0f)
        }
    }

    @Test
    fun `without music the phone's sound begins after eight seconds`() {
        assertEquals(0f, pass(7_750).phone, 0f)
        assertTrue(pass(500).phone > 0f)
        assertEquals(1f, pass(60_000).phone, 0f)
    }

    @Test
    fun `music that comes later takes over`() {
        pass(20_000)
        assertTrue(pass(1_500, heard = true).phone > 0f)
        assertEquals(0f, pass(4_000, heard = true).phone, 0f)
    }

    @Test
    fun `a click of music does not silence the phone's sound`() {
        pass(20_000)
        pass(500, heard = true)
        assertTrue(pass(5_000).phone > 0f)
    }

    @Test
    fun `music that ends is followed by the phone's sound, a short pause is not`() {
        pass(20_000, heard = true)
        assertEquals(0f, pass(4_000).phone, 0f)
        pass(20_000, heard = true)
        assertTrue(pass(9_000).phone > 0f)
    }

    @Test
    fun `it rises evenly from quiet to full`() {
        var before = 0f
        for (second in 0L..60L) {
            val level = AlarmSound.rise(second * 1000)
            assertTrue(level >= before)
            before = level
        }
        assertEquals(0.05f, AlarmSound.rise(0), 0f)
        assertEquals(1f, AlarmSound.rise(AlarmSound.RISE), 0f)
    }

    @Test
    fun `during a call it is quiet and begins anew afterwards`() {
        pass(60_000)
        val call = pass(120_000, inCall = true)
        assertTrue(call.inCall && call.vibrates)
        assertEquals(0f, call.phone + call.music, 0f)
        assertEquals(0f, pass(5_000).phone, 0f)
        val after = pass(5_000)
        assertFalse(after.inCall)
        assertTrue(after.phone in 0.01f..0.5f)
    }

    @Test
    fun `it vibrates when nobody can hear it or nobody gets up`() {
        assertTrue(pass(250, silent = true).vibrates)
        assertFalse(pass(30_000, heard = true).vibrates)
        assertTrue(pass(120_000, heard = true).vibrates)
    }
}
