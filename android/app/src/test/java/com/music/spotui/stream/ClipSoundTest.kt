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

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A clip of a song that is shared sounds as the listener hears that song: with its effect, its speed and the equalizer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ClipSoundTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val rate = 48_000
    private val song = SongsModel(1, "Album", "Title", "Singer", "", "spotify:track:clip", spotifyTrackId = "clip")
    private val savedConfig = SoundFx.config
    private val savedFx = SoundFx.fx
    private val savedGlobal = SpeedsAndEffects.globalFx

    @Before
    fun plain() {
        SoundFx.prefs(context).edit().clear().commit()
        SoundFx.config = SoundConfig(false, FloatArray(EqualizerPresets.BANDS.size), 0f, 0f, false, 0f, 0, -14f)
        SoundFx.fx = SoundEffect.OFF
        SpeedsAndEffects.globalFx = SoundEffect.OFF
    }

    @After
    fun restore() {
        SoundFx.prefs(context).edit().clear().commit()
        SoundFx.config = savedConfig
        SoundFx.fx = savedFx
        SpeedsAndEffects.globalFx = savedGlobal
    }

    /** The left channel of what becomes of [frames] frames, of which the first [lead] stand before the clip. */
    private fun clip(frames: Int, lead: Int, sample: (Int) -> Float): FloatArray {
        val heard = ArrayList<Float>()
        val take = { pcm: ShortArray, count: Int -> for (i in 0 until count) heard += pcm[i * 2] / 32_768f }
        val clip = ClipSound.of(context, song).begin(rate, lead)
        for (from in 0 until frames step 1_024) {
            val block = FloatArray(minOf(1_024, frames - from)) { sample(from + it) }
            clip.add(block, block, 0, block.size, take)
        }
        clip.end(take)
        return heard.toFloatArray()
    }

    private fun tone(at: Int) = 0.3f * sin(2 * PI * 220 * at / rate).toFloat()

    private fun choose(values: FloatArray) = SoundFx.prefs(context).edit().putString("fx_t:clip", SoundEffect.format(values)).commit()

    @Test
    fun withoutSettingsTheClipIsTheSongItself() {
        val lead = 5_000
        val heard = clip(rate, lead, ::tone)
        assertEquals(rate - lead, heard.size)
        for (i in heard.indices step 97) assertEquals(tone(lead + i), heard[i], 0.001f)
    }

    @Test
    fun theSpeedOfTheSongSetsTheLengthOfTheClip() {
        choose(FloatArray(SoundEffect.SIZE).also { it[SoundEffect.SPEED] = 0.8f })
        assertEquals(0.8f, ClipSound.of(context, song).speed, 0.001f)
        val heard = clip(rate * 3, rate, ::tone)
        assertEquals(rate * 2 / 0.8, heard.size.toDouble(), rate * 0.05)
    }

    @Test
    fun theReverbOfWhatStandsBeforeTheClipIsHeardAtItsStart() {
        // A tone up to the clip, and silence from there on.
        fun start() = clip(rate * 2, rate) { if (it < rate) tone(it) else 0f }.take(rate / 10).maxOf { abs(it) }
        assertTrue(start() < 0.001f)
        choose(FloatArray(SoundEffect.SIZE).also { it[SoundEffect.REVERB] = 0.8f; it[SoundEffect.ROOM] = 0.8f })
        assertTrue(start() > 0.01f)
    }

    @Test
    fun theEqualizerChangesTheClipAsItChangesTheSong() {
        val before = clip(rate, rate / 2, ::tone).maxOf { abs(it) }
        SoundFx.config = SoundConfig(true, FloatArray(EqualizerPresets.BANDS.size) { -6f }, 0f, 0f, false, 0f, 0, -14f)
        assertTrue(clip(rate, rate / 2, ::tone).maxOf { abs(it) } < before * 0.8f)
    }
}
