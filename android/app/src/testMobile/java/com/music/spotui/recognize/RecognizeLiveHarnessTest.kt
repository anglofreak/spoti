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
package com.music.spotui.recognize

import android.app.Application
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Gives recordings to the same code that hears the microphone, and asks the real service. Skipped
 * unless SPOTISHIT_RECOGNIZE_PCM names a folder with files of 16-bit mono samples at 16 kHz, each
 * named by the title of its song: "As It Was.pcm".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecognizeLiveHarnessTest {
    private fun recordings(): List<Pair<String, ShortArray>> {
        val path = System.getenv("SPOTISHIT_RECOGNIZE_PCM").orEmpty()
        assumeTrue("set SPOTISHIT_RECOGNIZE_PCM to a folder of recordings to ask the real service", path.isNotEmpty())
        return File(path).listFiles { file -> file.extension == "pcm" }!!.sorted().map { file ->
            val bytes = file.readBytes()
            file.nameWithoutExtension to ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        }
    }

    private fun ask(name: String, samples: ShortArray): LookupAnswer? {
        val sound = TestSound(samples, pace = 50)
        return runBlocking { SongListener(sound, SongLookup.service).listen({}, {}) }.also { println("LIVE $name after ${sound.seconds} s: $it") }
    }

    private fun assertTitle(expected: String, answer: LookupAnswer?) =
        assertEquals(expected.lowercase(), (answer as? LookupAnswer.Match)?.song?.title?.substringBefore(" (")?.lowercase())

    @Test
    fun `recordings are recognized`() = recordings().forEach { (title, samples) -> assertTitle(title, ask(title, samples)) }

    @Test
    fun `also quiet ones with noise over them`() = recordings().forEach { (title, samples) ->
        val noise = Random(1)
        val peak = samples.maxOf { abs(it.toInt()) }
        assertTitle(title, ask("$title, quiet", ShortArray(samples.size) { (samples[it] * 2_000.0 / peak + noise.nextGaussian() * 150).toInt().toShort() }))
    }

    @Test
    fun `noise alone is no song`() {
        recordings()
        val noise = Random(2)
        assertEquals(LookupAnswer.NoMatch, ask("noise", ShortArray(16_000 * 15) { (noise.nextGaussian() * 2_000).toInt().toShort() }))
    }
}
