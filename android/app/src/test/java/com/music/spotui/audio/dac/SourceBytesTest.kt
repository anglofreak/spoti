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
package com.music.spotui.audio.dac

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small parts of the DAC output that need no sound: what is kept of a song, its edges and its clock. */
class SourceBytesTest {
    private fun bytes(range: IntRange) = ByteArray(range.count()) { (range.first + it).toByte() }

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also { duplicate().get(it) }

    @Test
    fun `the newest bytes are kept across the end of the ring`() {
        val recent = RecentBytes(10)
        for (part in listOf(0..3, 4..8, 9..12)) {
            val source = ByteBuffer.wrap(bytes(part))
            recent.record(source, 0, source.remaining())
            assertEquals("the source stays where it was", 0, source.position())
        }
        assertEquals(10, recent.size)
        val target = ByteBuffer.allocate(7)
        recent.copyLast(7, target)
        assertArrayEquals(bytes(6..12), target.array())
    }

    @Test
    fun `more than the ring holds leaves its end`() {
        val recent = RecentBytes(4)
        recent.record(ByteBuffer.wrap(bytes(0..9)), 1, 8)
        val target = ByteBuffer.allocate(4)
        recent.copyLast(4, target)
        assertArrayEquals(bytes(5..8), target.array())
    }

    @Test
    fun `the start and the end of a song are cut whatever the size of its buffers`() {
        for (size in listOf(2, 6, 10, 40)) {
            val trim = EdgeTrim(frameBytes = 2, delayFrames = 3, paddingFrames = 4)
            val out = ArrayList<Byte>()
            for (part in bytes(0..39).toList().chunked(size)) out += trim.take(ByteBuffer.wrap(part.toByteArray())).bytes().toList()
            assertEquals("buffers of $size", bytes(6..31).toList(), out)
            assertEquals(4, trim.drop())
            assertEquals(0, trim.drop())
        }
    }

    @Test
    fun `a song without edges passes, and a jump does not cut the start again`() {
        assertTrue(EdgeTrim(2, 0, 0).idle)
        val trim = EdgeTrim(2, 3, 0)
        assertFalse(trim.idle)
        trim.flush()
        assertEquals("nothing was played yet", 3, trim.startFrames)
        trim.take(ByteBuffer.wrap(bytes(0..1)))
        trim.flush()
        assertTrue(trim.idle)
    }

    @Test
    fun `an output that nobody hears keeps the time of one that is heard`() {
        var now = 0L
        val output = SilentTransport(48_000, 2) { now }
        val sound = ByteBuffer.allocate(48_000 * 4)
        output.write(sound)
        assertEquals("it holds a fifth of a second", 9600L * 4, sound.position().toLong())
        now += 100_000_000L
        assertEquals("not started", 0L, output.playedFrames())
        output.play()
        now += 100_000_000L
        assertEquals(4800L, output.playedFrames())
        output.write(sound)
        assertEquals(14_400L * 4, sound.position().toLong())
        now += 1_000_000_000L
        assertEquals("not more than it was given", 14_400L, output.playedFrames())
        output.pause()
        output.flush()
        assertEquals(0L, output.playedFrames())
    }

    @Test
    fun `a refused format is tried again after half a minute or when the DAC changes`() {
        var now = 1_000L
        val refused = FailedOpens { now }
        refused.mark("96 kHz")
        assertTrue(refused.contains("96 kHz"))
        assertFalse(refused.contains("48 kHz"))
        now += 29_999L
        assertTrue(refused.contains("96 kHz"))
        now += 1L
        assertFalse(refused.contains("96 kHz"))
        refused.mark("96 kHz")
        refused.clear()
        assertFalse(refused.contains("96 kHz"))
    }
}
