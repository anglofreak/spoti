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

package com.music.spotui.desk

import com.music.spotui.tvsync.TvLanHttp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's end of a WebSocket: what a browser may send, and the bytes that go back. */
class DeskWireTest {
    private val sent = ByteArrayOutputStream()

    private fun wire(vararg frames: ByteArray) = DeskWire(ByteArrayInputStream(frames.fold(ByteArray(0), ByteArray::plus)), sent)

    /** A frame as a browser writes it. */
    private fun frame(code: Int, body: ByteArray, last: Boolean = true, masked: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val mark = if (masked) 0x80 else 0
        out.write((if (last) 0x80 else 0) or code)
        when {
            body.size < 126 -> out.write(mark or body.size)
            body.size < 65_536 -> out.write(byteArrayOf((mark or 126).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
            else -> out.write(byteArrayOf((mark or 127).toByte(), 0, 0, 0, 0, (body.size ushr 24).toByte(), (body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
        }
        val mask = byteArrayOf(0x11, 0x22, 0x7f, -1)
        if (masked) out.write(mask)
        out.write(ByteArray(body.size) { if (masked) (body[it].toInt() xor mask[it % 4].toInt()).toByte() else body[it] })
        return out.toByteArray()
    }

    @Test
    fun textAndBytesOfEveryLengthAreRead() {
        for (size in listOf(0, 1, 125, 126, 65_535, 65_536, 200_000)) {
            val body = ByteArray(size) { (it * 7).toByte() }
            assertArrayEquals(body, wire(frame(2, body)).read()?.bytes)
        }
        assertEquals("Schöne Grüße", wire(frame(1, "Schöne Grüße".toByteArray())).read()?.text)
    }

    @Test
    fun aMessageInPiecesIsPutTogetherWithAPingInBetween() {
        val wire = wire(frame(1, "Spo".toByteArray(), last = false), frame(9, byteArrayOf(5, 6)), frame(0, "ti".toByteArray(), last = false), frame(0, "shit".toByteArray()))
        assertEquals("Spoti", wire.read()?.text)
        assertArrayEquals(byteArrayOf(0x8a.toByte(), 2, 5, 6), sent.toByteArray())
        assertNull(wire.read())
    }

    @Test
    fun aCloseIsAnsweredAndEndsTheConnection() {
        assertNull(wire(frame(8, byteArrayOf(0x03, 0xe9.toByte(), 1, 2)), frame(1, "late".toByteArray())).read())
        assertArrayEquals(byteArrayOf(0x88.toByte(), 2, 0x03, 0xe9.toByte()), sent.toByteArray())
    }

    @Test
    fun aPongIsPassedOver() {
        assertEquals("on", wire(frame(10, ByteArray(3)), frame(1, "on".toByteArray())).read()?.text)
    }

    @Test
    fun whatNoBrowserSendsIsRefused() {
        assertThrows(IOException::class.java) { wire(frame(1, "x".toByteArray(), masked = false)).read() }
        val huge = byteArrayOf(0x82.toByte(), 0xff.toByte(), 0, 0, 0, 0, 0x7f, 0, 0, 0, 1, 2, 3, 4)
        assertThrows(IOException::class.java) { wire(huge).read() }
        val negative = byteArrayOf(0x82.toByte(), 0xff.toByte(), -1, -1, -1, -1, -1, -1, -1, -1, 1, 2, 3, 4)
        assertThrows(IOException::class.java) { wire(negative).read() }
        // Many short pieces do not add up to more than one long message may have either.
        val piece = frame(0, ByteArray(3_000_000), last = false)
        assertThrows(IOException::class.java) { wire(frame(2, ByteArray(3_000_000), last = false), piece, piece).read() }
        assertThrows(EOFException::class.java) { wire(frame(1, "cut off".toByteArray()).copyOf(9)).read() }
    }

    @Test
    fun framesOfThePhoneCarryNoMask() {
        val wire = wire()
        wire.send("hi")
        assertArrayEquals(byteArrayOf(0x81.toByte(), 2, 'h'.code.toByte(), 'i'.code.toByte()), sent.toByteArray())
        sent.reset()
        wire.send(ByteArray(300))
        assertArrayEquals(byteArrayOf(0x82.toByte(), 126, 1, 44), sent.toByteArray().copyOf(4))
        assertEquals(304, sent.size())
        sent.reset()
        wire.send(ByteArray(70_000))
        assertArrayEquals(byteArrayOf(0x82.toByte(), 127, 0, 0, 0, 0, 0, 1, 0x11, 0x70), sent.toByteArray().copyOf(10))
        assertEquals(70_010, sent.size())
    }

    @Test
    fun theUpgradeIsAnsweredAsTheStandardSays() {
        val asked = TvLanHttp.Request("GET", "/v1/link", "/v1/link", emptyMap(), mapOf("upgrade" to "WebSocket", "sec-websocket-key" to "dGhlIHNhbXBsZSBub25jZQ=="), ByteArray(0))
        assertTrue(DeskWire.asked(asked))
        assertFalse(DeskWire.asked(asked.copy(headers = emptyMap())))
        DeskWire.accept(asked, ByteArrayInputStream(ByteArray(0)), sent)
        val lines = sent.toString("ISO-8859-1").split("\r\n")
        assertEquals("HTTP/1.1 101 Switching Protocols", lines[0])
        assertTrue("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=" in lines)
    }
}
