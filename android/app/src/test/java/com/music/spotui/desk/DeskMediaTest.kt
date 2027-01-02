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

import android.content.Context
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.DriveCopy
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.tvsync.PhoneCacheCatalog
import com.music.spotui.tvsync.PhoneStreamRelay
import com.music.spotui.tvsync.TvLanHttp
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The addresses at which a computer reads files of the phone, and what never gets one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskMediaTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val context: Context = RuntimeEnvironment.getApplication()

    private class Answer(bytes: ByteArray) {
        private val split = String(bytes, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
        private val head = String(bytes, 0, split, Charsets.ISO_8859_1).split("\r\n")
        val status = head[0].split(' ')[1].toInt()
        val headers = head.drop(1).associate { it.substringBefore(": ") to it.substringAfter(": ") }
        val body = bytes.copyOfRange(split + 4, bytes.size)
    }

    private fun ask(path: String, method: String = "GET", range: String? = null): Answer {
        val out = ByteArrayOutputStream()
        val headers = if (range == null) emptyMap() else mapOf("range" to range)
        DeskMedia.serve(Socket(), TvLanHttp.Request(method, path, path, emptyMap(), headers, ByteArray(0)), out)
        return Answer(out.toByteArray())
    }

    private fun offered(pairId: String = "one"): String {
        val file = File(folder.root, "song.flac").apply { writeBytes(ByteArray(1_000) { it.toByte() }) }
        return DeskMedia.offer(pairId) { range, headOnly, output -> TvLanHttp.writeFileResponse(output, file, "audio/flac", range, headOnly) }
    }

    @Test
    fun aFileIsReadWholeAndInParts() {
        val path = offered()
        val whole = ask(path)
        assertEquals(200, whole.status)
        assertEquals(1_000, whole.body.size)
        val part = ask(path, range = "bytes=10-19")
        assertEquals(206, part.status)
        assertEquals("bytes 10-19/1000", part.headers["Content-Range"])
        assertArrayEquals(ByteArray(10) { (it + 10).toByte() }, part.body)
        assertEquals("bytes 990-999/1000", ask(path, range = "bytes=990-").headers["Content-Range"])
        val head = ask(path, method = "HEAD")
        assertEquals("1000", head.headers["Content-Length"])
        assertEquals(0, head.body.size)
    }

    @Test
    fun onlySpotifysDesktopAppMayReadTheAnswers() {
        val path = offered()
        for (answer in listOf(ask(path), ask(path, range = "bytes=0-1"), ask(path, method = "OPTIONS"), ask("/v1/m/unknown"))) {
            assertEquals("https://xpui.app.spotify.com", answer.headers["Access-Control-Allow-Origin"])
            assertEquals("Origin", answer.headers["Vary"])
        }
        val before = ask(path, method = "OPTIONS")
        assertEquals(204, before.status)
        assertEquals("Range", before.headers["Access-Control-Allow-Headers"])
        assertEquals("true", before.headers["Access-Control-Allow-Private-Network"])
        assertEquals("Content-Length, Content-Range", ask(path).headers["Access-Control-Expose-Headers"])
    }

    @Test
    fun anAddressEndsWithTheLinkItWasMadeFor() {
        val one = offered("one")
        val two = offered("two")
        assertNotEquals(one, two)
        assertTrue(one.length - "/v1/m/".length >= 22)
        DeskMedia.forget("one")
        assertEquals(404, ask(one).status)
        assertEquals(200, ask(two).status)
        assertEquals(404, ask(two, method = "POST").status)
        assertEquals(404, ask("/v1/m/").status)
    }

    @Test
    fun onlyTheLatestAddressesAreKept() {
        val first = offered()
        val second = offered()
        repeat(199) { if (it == 100) ask(second); offered() }
        assertEquals(404, ask(first).status)
        assertEquals(200, ask(second).status)
    }

    private val direct = ProviderDefaults.DIRECT_ID

    private fun copy(provider: String): DriveCopy {
        val key = PlaybackCache.extensionKey(provider, "high", "spotify:track:4uLU6hMCjMI75M1A2tKUQC", "asset")
        val song = SongsModel(id = 1, title = "A", album = "", singer = "", coverUri = "", url = "a")
        return DriveCopy("file", PlaybackCache.nameOf(key)!!, song, 1L, "flac", "FLAC", 0L, 0L, chosen = true)
    }

    @Test
    fun nothingOfDirectLeavesThePhone() {
        val copies = listOf(copy("com.music.spotui.plugin.qobuz"), copy(direct))
        assertEquals(listOf("com.music.spotui.plugin.qobuz"), DeskDrive.shared(copies).map { it.name.provider })
        val speaker = PhoneStreamRelay.Speaker(refused = setOf(direct))
        assertFalse(speaker.plays(direct, "FLAC"))
        assertTrue(speaker.plays("com.music.spotui.plugin.qobuz", "FLAC"))
        assertFalse(speaker.plays("com.music.spotui.plugin.qobuz", "ALAC"))
        // The cached copies are asked for by their source, and those of Direct are not even looked at.
        val asked = ArrayList<String>()
        PhoneCacheCatalog.entries(context) { source, _ -> asked += source; false }
        assertTrue(direct in asked)
    }
}
