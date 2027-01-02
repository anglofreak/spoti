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
package com.music.spotui.alarm

import android.app.Application
import android.content.Context
import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalSong
import com.music.spotui.play.ChosenList
import com.music.spotui.play.ChosenSongs
import com.music.spotui.play.ListPicker
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Where the alarm's music comes from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlarmMusicTest {
    @get:Rule val files = TemporaryFolder()
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun local(id: Long, title: String, artist: String, album: String, albumId: Long, folder: String) = LocalSong(
        id = id, title = title, artist = artist, album = album, albumId = albumId, albumArtUri = null, durationMs = 1000, dateAddedSec = id, filePath = "$folder/$id.mp3",
        contentUri = Uri.parse("content://media/external/audio/media/$id"), folderName = folder.substringAfterLast('/'), folderPath = folder,
    )

    @Test
    fun `a list is read as it was written, and anything else is none`() {
        for (kind in ChosenList.Kind.entries) {
            val list = ChosenList(kind, "id \"1\"", "Ночь · 夜", "Artist", "https://i.example/1")
            assertEquals(list, ChosenList.of(list.toJson()))
        }
        assertNull(ChosenList.of(null))
        assertNull(ChosenList.of(""))
        assertNull(ChosenList.of("{\"kind\":\"SOMETHING_NEWER\"}"))
    }

    @Test
    fun `music files are chosen by album, artist and folder`() {
        val songs = listOf(
            local(3, "Three", "Mira", "Hits", 1, "/sdcard/A"), local(1, "One", "Mira", "Hits", 1, "/sdcard/A"),
            local(2, "Two", "Ola", "Hits", 2, "/sdcard/B/A"),
        )
        val lists = ListPicker.files(songs)
        assertEquals(1 + 2 + 2 + 2, lists.size)
        fun titles(list: ChosenList) = ChosenSongs.files(songs, list).map { it.title }
        assertEquals(3, titles(lists.first()).size)
        val albums = lists.filter { it.kind == ChosenList.Kind.FILES_ALBUM }
        assertEquals(setOf(listOf("One", "Three"), listOf("Two")), albums.map(::titles).toSet())
        assertEquals(listOf("Two"), titles(lists.single { it.kind == ChosenList.Kind.FILES_ARTIST && it.name == "Ola" }))
        // Two folders with the same name are two lists.
        assertEquals(setOf(2, 1), lists.filter { it.kind == ChosenList.Kind.FILES_FOLDER }.map { titles(it).size }.toSet())
        assertEquals(emptyList<ChosenList>(), ListPicker.files(emptyList()))
    }

    @Test
    fun `a station is one entry of a queue`() = runBlocking {
        val list = ChosenList(ChosenList.Kind.RADIO, "station://x", "Morning FM", cover = "c")
        val song = ChosenSongs.of(context, list, 1000).single()
        assertEquals("station://x", song.url)
        assertEquals("Morning FM", song.title)
        assertTrue(song.id >= 0)
    }

    @Test
    fun `finding ignores accents and capitals`() {
        assertEquals("beyonce", ListPicker.plain("Beyoncé"))
        assertTrue(ListPicker.plain("ELAN") in ListPicker.plain("Élan vital"))
    }

    @Test
    fun `songs on the phone go first`() {
        val songs = (1..6).toList()
        assertEquals(listOf(3, 1, 2, 4, 5, 6), AlarmMusicService.localFirst(songs, online = true) { it % 3 == 0 })
        assertEquals(listOf(3, 6, 1, 2, 4, 5), AlarmMusicService.localFirst(songs, online = false) { it % 3 == 0 })
        assertEquals(songs, AlarmMusicService.localFirst(songs, online = true) { false })
        assertEquals(emptyList<Int>(), AlarmMusicService.localFirst(emptyList<Int>(), online = false) { true })
    }

    @Test
    fun `only the alarm finds a song at its address`() {
        val file = files.newFile("song.wav").apply { writeBytes(ByteArray(5000) { it.toByte() }) }
        val server = AlarmSongServer(context, listOf(SongsModel(1, "One", "Album", "Artist", "", Uri.fromFile(file).toString())))
        try {
            val address = server.addresses.single()
            assertTrue(address, address.startsWith("http://127.0.0.1:"))
            assertNotNull(server.songAt(URL(address).path))
            for (wrong in listOf("/0", "/guess/0", URL(address).path.dropLast(1) + "1", URL(address).path + "/x", "")) assertNull(wrong, server.songAt(wrong))
            val whole = (URL(address).openConnection() as HttpURLConnection)
            assertEquals(200, whole.responseCode)
            assertEquals(5000, whole.inputStream.readBytes().size)
            val part = (URL(address).openConnection() as HttpURLConnection).apply { setRequestProperty("Range", "bytes=4000-") }
            assertEquals(206, part.responseCode)
            assertEquals(1000, part.inputStream.readBytes().size)
            assertEquals(404, (URL(address.replace("/0", "/7")).openConnection() as HttpURLConnection).responseCode)
        } finally {
            server.stop()
        }
        assertTrue(runCatching { URL(server.addresses.single()).readBytes() }.isFailure)
    }

    @Test
    fun `every start has other addresses`() {
        val songs = listOf(SongsModel(1, "One", "Album", "Artist", "", ""))
        val two = List(2) { AlarmSongServer(context, songs) }
        two.forEach(AlarmSongServer::stop)
        assertNotEquals(two[0].addresses.single().split('/')[3], two[1].addresses.single().split('/')[3])
    }

    @Test
    fun `silence and noise nobody hears do not count as music`() {
        fun buffer(level: Int) = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder()).apply {
            while (hasRemaining()) putShort(level.toShort())
            flip()
        }
        val meter = LevelMeter()
        meter.handleBuffer(buffer(0))
        meter.handleBuffer(buffer(-60))
        // Forty decibels below the loudest, which wakes nobody.
        meter.handleBuffer(buffer(400))
        assertFalse(meter.take())
        meter.handleBuffer(buffer(-4000))
        meter.handleBuffer(buffer(0))
        assertTrue(meter.take())
        assertFalse("told once", meter.take())
    }

    @Test
    fun `the own tone beeps three times and rests`() {
        val tone = AlarmTone.samples()
        assertTrue(tone.maxOf { abs(it.toInt()) } in 20_000..Short.MAX_VALUE.toInt())
        assertEquals("no click where it begins again", 0, tone.first().toInt())
        assertEquals(0, tone.last().toInt())
        // Softly in and out: no step that would be heard as a click.
        assertTrue(tone.toList().zipWithNext { a, b -> abs(a - b) }.max() < 9_000)
        val quiet = tone.toList().chunked(551).map { part -> part.all { it.toInt() == 0 } }
        assertTrue("a rest at the end", quiet.takeLast(30).all { it })
    }
}
