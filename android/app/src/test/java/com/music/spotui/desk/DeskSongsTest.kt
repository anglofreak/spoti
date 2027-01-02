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

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Songs that this phone reads from a linked computer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskSongsTest {
    private val file = ByteArray(1_300_000) { (it * 31 shr 3).toByte() }
    private val asked = CopyOnWriteArrayList<Pair<Long, Long>>()

    private fun reader(fetch: suspend (Long, Long) -> ByteArray = { at, length -> file.copyOfRange(at.toInt(), (at + length).toInt()) }) =
        DeskSongs.Reader(file.size.toLong()) { at, length ->
            asked += at to length
            fetch(at, length)
        }

    private fun DeskSongs.Reader.all(): ByteArray {
        val buffer = ByteArray(70_001)
        var out = ByteArray(0)
        while (true) {
            val count = read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) return out
            out += buffer.copyOf(count)
        }
    }

    private fun from(position: Long, length: Long = C.LENGTH_UNSET.toLong()) =
        DataSpec.Builder().setUri(Uri.parse("computer://pair/key")).setPosition(position).setLength(length).build()

    @Test
    fun aFileComesWholeInPieces() {
        val reader = reader()
        assertEquals(file.size.toLong(), reader.open(from(0)))
        assertArrayEquals(file, reader.all())
        reader.close()
        assertEquals(listOf(0L to 524_288L, 524_288L to 524_288L, 1_048_576L to 251_424L), asked.toList())
    }

    @Test
    fun aPartIsReadFromItsPlace() {
        val reader = reader()
        assertEquals(100_000L, reader.open(from(700_000, 100_000)))
        assertArrayEquals(file.copyOfRange(700_000, 800_000), reader.all())
        reader.close()
        assertEquals(listOf(700_000L to 100_000L), asked.toList())
        assertThrows(EOFException::class.java) { reader.open(from(file.size + 1L)) }
    }

    @Test
    fun aComputerMayAnswerWithLessThanWasAsked() {
        val reader = reader { at, length -> file.copyOfRange(at.toInt(), (at + minOf(length, 200_000)).toInt()) }
        reader.open(from(0))
        assertArrayEquals(file, reader.all())
        reader.close()
    }

    @Test
    fun aLostConnectionIsAnErrorOfThePlayer() {
        val reader = reader { _, _ -> throw IOException("closed") }
        reader.open(from(0))
        assertThrows(IOException::class.java) { reader.all() }
        reader.close()
        val empty = reader { _, _ -> ByteArray(0) }
        empty.open(from(0))
        assertThrows(EOFException::class.java) { empty.all() }
        empty.close()
    }

    @Test
    fun onlyRowsWithAFileAreTaken() {
        val good = JSONObject("""{"id":5,"spotifyTrackId":"4uLU6hMCjMI75M1A2tKUQC","title":"A","bytes":10,"mimeType":"audio/mpeg","key":"k","later":{"x":1}}""")
        val rows = JSONArray().put(good).put(JSONObject(good.toString()).put("spotifyTrackId", "x")).put(JSONObject().put("key", "k")).put("row")
            .put(JSONObject(good.toString()).put("spotifyTrackId", "7GhIk7Il098yCjg4BQjzvb").put("bytes", 0))
        val read = DeskSongs.read("pair", rows)
        assertEquals(setOf("4uLU6hMCjMI75M1A2tKUQC"), read.keys)
        assertEquals("audio/mpeg", read.values.single().entry.mimeType)
        assertTrue(DeskSongs.read("pair", null).isEmpty())
    }
}
