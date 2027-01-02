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

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The effect that the phone and a computer share, with a speed that was set by hand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskSoundTest {
    private fun fx(vararg values: Pair<Int, Float>) = FloatArray(SoundEffect.SIZE).also { all -> values.forEach { (at, value) -> all[at] = value } }

    private fun played(values: FloatArray) = SoundEffect(values).speedAndPitch().toList()

    @Test
    fun aSpeedSetByHandTakesThePlaceOfTheEffects() {
        for ((speed, pitch) in listOf(1.25f to 1.25f, 0.8f to 1f, 1f to 1.12f, 1f to 1f, 1.1f to 0.9f)) {
            val values = DeskSound.withSpeed(fx(SoundEffect.REVERB to 0.4f, SoundEffect.SPEED to 1.3f, SoundEffect.LINKED to 1f), speed, pitch)
            assertEquals(speed, played(values)[0], 0.006f)
            assertEquals(pitch, played(values)[1], 0.006f)
            assertEquals(0.4f, values[SoundEffect.REVERB], 0f)
        }
    }

    @Test
    fun anEffectThatPlaysAtItsOwnSpeedStaysAsItIs() {
        val nightcore = fx(SoundEffect.SPEED to 1.25f, SoundEffect.LINKED to 1f)
        assertTrue(nightcore.contentEquals(DeskSound.withSpeed(nightcore.copyOf(), 1.25f, 1.25f)))
    }

    @Test
    fun theSpeedOfAComputersSoundIsRead() {
        val list = JSONArray().apply { fx(SoundEffect.SPEED to 0.85f, SoundEffect.LINKED to 1f).forEach { put(it.toString().toDouble()) } }
        assertEquals(0.85f, DeskSound.speedOf(JSONObject().put("fx", list)), 0.001f)
        assertEquals(1f, DeskSound.speedOf(JSONObject()), 0f)
        assertEquals(1f, DeskSound.speedOf(null), 0f)
        // A shorter list, or one with something else in it, does no harm.
        assertEquals(1f, DeskSound.speedOf(JSONObject().put("fx", JSONArray().put("x").put(0.2))), 0f)
    }

    @Test
    fun roundingIsNoDifference() {
        assertTrue(DeskSound.alike(fx(SoundEffect.SPEED to 1.25f), fx(SoundEffect.SPEED to 1.2501f)))
        assertFalse(DeskSound.alike(fx(SoundEffect.SPEED to 1.25f), fx(SoundEffect.SPEED to 1.26f)))
    }
}
