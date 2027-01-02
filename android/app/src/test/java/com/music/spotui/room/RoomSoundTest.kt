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

package com.music.spotui.room

import com.music.spotui.data.entity.SongsModel
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The host's sound in a Jam: which pieces go first, what a guest knows about it, and how it is read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomSoundTest {
    private val first = "spotify:track:1111111111111111111111"
    private val second = "spotify:track:2222222222222222222222"

    @After
    fun tearDown() = RoomSound.leave()

    private fun song(track: String) =
        SongsModel(id = track.hashCode(), url = track, title = "Song", singer = "Artist", album = "Album", coverUri = "", spotifyTrackId = track.substringAfterLast(':'))

    private fun follow(server: String = "wss://example.org/ws") = RoomSound.follow(server) { it.url }

    @Test
    fun piecesGoInTheOrderInWhichTheyAreNeeded() {
        val order = RoomSoundHost.order(now = 100, at = 40, minute = 20, next = 60).toList().distinct()
        assertEquals(listOf(true to 0, true to 99, true to 40, true to 41), order.take(4))
        // A minute of this song, then the opening of the next one, then the rest.
        assertEquals(listOf(true to 59, false to 0, false to 59, false to 1), order.subList(21, 25))
        assertEquals((0 until 100).toSet(), order.filter { it.first }.map { it.second }.toSet())
        assertEquals((0 until 60).toSet(), order.filterNot { it.first }.map { it.second }.toSet())
        assertEquals(160, order.size)
        assertTrue(RoomSoundHost.order(now = 0, at = 0, minute = 20, next = 0).none())
        assertEquals(listOf(true to 0), RoomSoundHost.order(now = 1, at = 5, minute = 20, next = 0).toList().distinct())
    }

    @Test
    fun guestKnowsWhatTheHostShares() {
        assertFalse(RoomSound.undecided(first))
        follow()
        assertTrue(RoomSound.undecided(first))

        // One song is shared, the other one is not: both are decided.
        assertTrue(RoomSound.set(listOf(SharedSound(first, "a1", 1_000L, "audio/flac"), SharedSound(second))))
        assertFalse(RoomSound.undecided(first))
        assertFalse(RoomSound.undecided(second))
        assertEquals("a1", RoomSound.fileOf(song(first)))
        assertNull(RoomSound.find(song(second)))
        assertFalse(RoomSound.set(listOf(SharedSound(first, "a1", 1_000L, "audio/flac"), SharedSound(second))))

        // The host plays another file of it. One that does not play here is not tried again.
        assertTrue(RoomSound.set(listOf(SharedSound(first, "a2", 2_000L, "audio/mp4"))))
        assertEquals("a2", RoomSound.fileOf(song(first)))
        RoomSound.giveUp(song(first))
        assertNull(RoomSound.find(song(first)))

        RoomSound.leave()
        assertNull(RoomSound.find(song(first)))
        assertFalse(RoomSound.set(listOf(SharedSound(second, "b1", 1_000L, "audio/flac"))))
    }

    @Test
    fun hostThatNeverSpeaks_isWaitedForOnce() {
        follow()
        RoomSound.goOnWithout(first)
        assertFalse(RoomSound.undecided(first))
        assertFalse(RoomSound.undecided(second))
        // It does speak after all.
        RoomSound.set(listOf(SharedSound(first)))
        assertTrue(RoomSound.undecided(second))
    }

    @Test
    fun addressesAndSizesOfPieces() {
        assertEquals("https://example.org", RoomSound.webAddress("wss://example.org/ws"))
        assertEquals("http://127.0.0.1:8080", RoomSound.webAddress("ws://127.0.0.1:8080/ws"))
        val piece = RoomRules.SOUND_PIECE_BYTES
        assertEquals(piece, RoomSound.sizeOf(piece * 2L + 5, 1))
        assertEquals(5, RoomSound.sizeOf(piece * 2L + 5, 2))
        assertEquals(0, RoomSound.sizeOf(piece * 2L + 5, 3))
    }

    /** The part of the Jam's server that keeps pieces, for one request. */
    private fun serve(socket: Socket, kept: MutableMap<String, ByteArray>, asked: ConcurrentHashMap<String, Int>) {
        val input = socket.getInputStream().buffered()
        fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) append(c.toChar()) } }
        val (method, path) = line().split(' ')
        var length = 0
        while (true) {
            val header = line().ifEmpty { break }
            if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
        }
        val parts = path.removePrefix("/sound/").split('/')
        val name = "${parts[0]}/${parts[1]}"
        var body = ByteArray(0)
        val code = if (method == "POST") {
            kept[name] = input.readNBytes(length)
            if (parts[2] == "key") 200 else 403
        } else {
            // The first question comes before the host has sent the piece.
            val early = asked.merge(name, 1, Int::plus) == 1
            val bytes = kept[name]
            if (parts[0] == "gone") 404 else if (early || bytes == null) 204 else 200.also { body = bytes }
        }
        val length204 = if (code == 204) "" else "Content-Length: ${body.size}\r\n"
        socket.getOutputStream().apply {
            write("HTTP/1.1 $code X\r\n${length204}Connection: close\r\n\r\n".toByteArray())
            write(body)
            flush()
        }
    }

    @Test
    fun guestReadsWhatTheHostSent() = runBlocking {
        val piece = RoomRules.SOUND_PIECE_BYTES
        val file = ByteArray(piece + 1_000) { (it * 31).toByte() }
        val kept = ConcurrentHashMap<String, ByteArray>()
        val asked = ConcurrentHashMap<String, Int>()
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use { serve(it, kept, asked) } }
            }
        }
        try {
            val address = "ws://127.0.0.1:${server.localPort}/ws"
            val offered = SoundOfferedPayload(first, "a1", "key")
            assertEquals(200, RoomSound.send(address, offered, 0, file.copyOfRange(0, piece)))
            assertEquals(200, RoomSound.send(address, offered, 1, file.copyOfRange(piece, file.size)))

            follow(address)
            RoomSound.set(listOf(SharedSound(first, "a1", file.size.toLong(), "audio/flac"), SharedSound(second, "gone", 10L, "audio/flac")))
            val copy = RoomSound.find(song(first))
            assertNotNull(copy)
            assertArrayEquals(file.copyOfRange(100, 300), RoomSound.read(copy!!, 100L, 200L))
            // A read ends with its piece, and the next one goes on there.
            val end = RoomSound.read(copy, piece - 10L, 50L)
            assertEquals(10, end.size)
            assertArrayEquals(file.copyOfRange(piece, piece + 1_000), RoomSound.read(copy, piece.toLong(), 5_000L))

            val gone = RoomSound.find(song(second))!!
            try {
                RoomSound.read(gone, 0L, 10L)
                fail("a file that is gone was read")
            } catch (_: FileNotFoundException) {
                assertNull(RoomSound.find(song(second)))
            }
        } finally {
            server.close()
        }
    }
}
