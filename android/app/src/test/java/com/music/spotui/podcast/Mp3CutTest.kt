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

package com.music.spotui.podcast

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Files made of parts of random frames, written without some of the parts ([Mp3Cut]). */
class Mp3CutTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val adA = part(1_150, 1)
    private val adB = part(600, 2)
    private val one = part(3_000, 3)
    private val two = part(2_000, 4)

    @Test
    fun theFileIsThatOfThePublisherAgain() {
        val whole = file("whole", tag(200), adA, one, adB, two, adA, "TAG".toByteArray() + ByteArray(125))
        val frames = Mp3Cut.read(whole)!!
        val cut = File(folder.root, "cut.mp3")
        assertTrue(Mp3Cut.write(whole, frames, listOf(0 until 1_150, 4_150 until 4_750, 6_750 until 7_900), cut))
        assertArrayEquals(file("wanted", tag(200), one, two, "TAG".toByteArray() + ByteArray(125)).readBytes(), cut.readBytes())
    }

    /** A host joins whole files, so a tag of its own can stand before an advertisement and before what follows it. */
    @Test
    fun tagsBetweenJoinedFilesGoWithTheAdvertisement() {
        val whole = file("whole", one, tag(50), adA, tag(70), two)
        val frames = Mp3Cut.read(whole)!!
        val cut = File(folder.root, "cut.mp3")
        assertTrue(Mp3Cut.write(whole, frames, listOf(3_000 until 4_150), cut))
        assertArrayEquals(file("wanted", one, tag(50), two).readBytes(), cut.readBytes())
    }

    @Test
    fun theHeaderNamesTheShorterFile() {
        for (name in listOf("Xing", "Info")) {
            val whole = file("whole$name", tag(300), header(name, 6_150, 99), adA, one, two)
            val frames = Mp3Cut.read(whole)!!
            assertEquals(name, frames.headerName)
            val cut = File(folder.root, "cut$name.mp3")
            assertTrue(Mp3Cut.write(whole, frames, listOf(0 until 1_150), cut))
            val left = Mp3Cut.read(cut)!!
            assertEquals(5_000, left.count)
            val bytes = ByteBuffer.wrap(cut.readBytes())
            val at = (left.headerOffset + left.headerInset).toInt()
            assertEquals(name, String(ByteArray(4) { bytes[at + it] }))
            assertEquals("flags", 7, bytes.getInt(at + 4))
            assertEquals("frames", 5_000, bytes.getInt(at + 8))
            val total = cut.length() - left.headerOffset
            assertEquals("bytes", total.toInt(), bytes.getInt(at + 12))
            for (percent in 0 until 100) {
                val place = left.offset(5_000 * percent / 100) - left.headerOffset
                assertEquals("the table at $percent", (place * 256 / total).toInt(), bytes[at + 16 + percent].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun whatDoesNotFitTheFileIsRefused() {
        val whole = file("whole", adA, one)
        val frames = Mp3Cut.read(whole)!!
        val cut = File(folder.root, "cut.mp3")
        assertFalse("no part", Mp3Cut.write(whole, frames, emptyList(), cut))
        assertFalse("beyond the end", Mp3Cut.write(whole, frames, listOf(4_000 until 4_151), cut))
        assertFalse("two that overlap", Mp3Cut.write(whole, frames, listOf(0 until 100, 99 until 200), cut))
        assertFalse(cut.exists())
        // The file became another one after it was read.
        val other = file("other", adB, one, two)
        assertFalse(Mp3Cut.write(other, frames, listOf(0 until 1_150), cut))
        assertFalse(cut.exists())
        val vbri = file("vbri", header("VBRI", 4_150, 0), adA, one)
        assertFalse(Mp3Cut.write(vbri, Mp3Cut.read(vbri)!!, listOf(0 until 1_150), cut))
        assertEquals("not an MP3 file", null, Mp3Cut.read(file("text", ByteArray(700_000))))
    }

    private fun file(name: String, vararg parts: ByteArray) = File(folder.root, name).apply { writeBytes(parts.fold(ByteArrayOutputStream()) { out, it -> out.apply { write(it) } }.toByteArray()) }

    private fun tag(size: Int) = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, (size shr 7).toByte(), (size and 0x7F).toByte()) + ByteArray(size)

    /** The first frame of a file, with a header that describes [frames] frames. */
    private fun header(name: String, frames: Int, fill: Int): ByteArray {
        val frame = ByteBuffer.wrap(ByteArray(417) { fill.toByte() })
        frame.put(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0xC4.toByte()))
        // These frames have one channel, so a Xing header stands earlier than the VBRI one.
        frame.position(if (name == "VBRI") 36 else 21)
        frame.put(name.toByteArray()).putInt(7).putInt(frames).putInt(1)
        return frame.array()
    }

    /** [frames] frames of random content, as separately encoded parts have. */
    private fun part(frames: Int, seed: Int): ByteArray {
        val random = Random(seed)
        val out = ByteArrayOutputStream()
        repeat(frames) { i ->
            val padded = i % 3 == 1
            val frame = ByteArray(if (padded) 418 else 417)
            random.nextBytes(frame)
            byteArrayOf(0xFF.toByte(), 0xFB.toByte(), (0x90 or if (padded) 2 else 0).toByte(), 0xC4.toByte()).copyInto(frame)
            out.write(frame)
        }
        return out.toByteArray()
    }
}
