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

package com.music.spotui.automix

import android.app.Application
import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the order by tempo reads from the songs that Automix has learned. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutomixTemposTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val directory = File(context.filesDir, "automix")

    @After
    fun clean() {
        directory.deleteRecursively()
    }

    private fun learned(name: String, bpm: Float, confidence: Float) = File(directory.apply { mkdirs() }, "$name.json").writeText(
        JSONObject().put("v", 1).put("key", name).put("bpm", bpm.toDouble()).put("bpmConfidence", confidence.toDouble()).toString(),
    )

    @Test
    fun nothingIsKnownWithoutAutomix() = assertTrue(AutomixStore.tempos(context).isEmpty())

    @Test
    fun aListIsAskedForWithoutReadingWhatOthersHave() {
        assertFalse(AutomixStore.knowsTempo(context, sequenceOf("sure")))
        // The names of the files are the first half of the SHA-256 of the keys.
        fun put(key: String, bpm: Float) {
            learned(key, bpm, 0.8f)
            val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            assertTrue(File(directory, "$key.json").renameTo(File(directory, "$name.json")))
        }
        put("sure", 128f)
        put("silent", 0f)
        assertFalse(AutomixStore.knowsTempo(context, sequenceOf("other", "silent")))
        assertFalse(AutomixStore.knowsTempo(context, emptySequence()))
        assertTrue(AutomixStore.knowsTempo(context, sequenceOf("other", "sure", "never asked").onEach { check(it != "never asked") }))
    }

    @Test
    fun onlyTemposAutomixIsSureOfCount() {
        learned("sure", 128f, 0.8f)
        learned("guess", 90f, 0.2f)
        learned("silent", 0f, 0.9f)
        File(directory, "broken.json").writeText("{")
        File(directory, "half.json.tmp").writeText("{}")
        assertEquals(mapOf("sure" to 128f), AutomixStore.tempos(context))
    }
}
