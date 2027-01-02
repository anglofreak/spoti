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

import com.music.spotui.connect.connectId
import com.music.spotui.data.entity.SongsModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rows of a list between a computer and the phone, and which device wins when both play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskRowsTest {
    private val track = "4uLU6hMCjMI75M1A2tKUQC"
    private val other = "7GhIk7Il098yCjg4BQjzvb"

    private fun row(vararg values: Pair<String, Any>) = JSONObject().apply { values.forEach { (key, value) -> put(key, value) } }

    @Test
    fun aRowWithoutANumberIsTheSameSongAsInThePhonesOwnLists() {
        val told = row("id" to 0, "spotifyTrackId" to track, "title" to "Never", "singer" to "Rick", "durationMs" to 213_000)
        val song = DeskRows.song(told)!!
        assertTrue(song.id > 0)
        assertEquals(track, song.spotifyTrackId)
        assertEquals(track, song.connectId)
        assertEquals(213_000, song.durationMs)
        // The same song in another list, or with a number from there, is the same row.
        assertEquals(song.id, DeskRows.song(row("id" to 77, "spotifyTrackId" to "spotify:track:$track", "title" to "Never", "singer" to "Rick"))?.id)
        assertEquals(song.url, DeskRows.song(row("spotifyTrackId" to track, "title" to "Never", "singer" to "Rick"))?.url)
        assertNotEquals(song.id, DeskRows.song(row("spotifyTrackId" to other))?.id)
    }

    @Test
    fun anEpisodeKeepsItsKind() {
        val episode = DeskRows.song(row("spotifyTrackId" to "episode:$track", "title" to "Part 1"))!!
        assertEquals("episode:$track", episode.url)
        assertEquals("", episode.spotifyTrackId)
        assertEquals("episode:$track", episode.connectId)
        assertEquals(episode.url, DeskRows.song(row("url" to "spotify:episode:$track"))?.url)
        assertEquals("episode:$track", DeskRows.toJson(listOf(episode)).getJSONObject(0).getString("spotifyTrackId"))
    }

    @Test
    fun whatNamesNothingIsLeftOutAndTheRowStaysTheRightOne() {
        assertNull(DeskRows.song(row("title" to "Nothing")))
        assertNull(DeskRows.song(row("spotifyTrackId" to "short")))
        val rows = JSONArray().put(row("title" to "Nothing")).put(7).put(row("spotifyTrackId" to track)).put(row("spotifyTrackId" to other))
        val (songs, at) = DeskRows.parse(rows, 3)
        assertEquals(listOf(track, other), songs.map { it.spotifyTrackId })
        assertEquals(1, at)
        assertEquals(-1, DeskRows.parse(rows, 0).second)
        assertEquals(emptyList<SongsModel>() to -1, DeskRows.parse(null, 0))
    }

    @Test
    fun rowsComeBackAsTheyWent() {
        val songs = listOf(DeskRows.song(row("spotifyTrackId" to track, "title" to "A", "singer" to "B", "album" to "C", "coverUri" to "https://i.scdn.co/x", "explicit" to true, "durationMs" to 1))!!)
        assertEquals(songs, DeskRows.parse(DeskRows.toJson(songs), 0).first)
    }

    @Test
    fun theDeviceThatBeganLastWins() {
        assertTrue(DeskPlayer.mayShow(busy = false, phoneSince = null, computerSince = 0.0))
        assertTrue(DeskPlayer.mayShow(busy = false, phoneSince = 100.0, computerSince = 101.0))
        assertEquals(false, DeskPlayer.mayShow(busy = false, phoneSince = 100.0, computerSince = 99.0))
        // One that does not say when it began, and played already when it connected, is the earlier one.
        assertEquals(false, DeskPlayer.mayShow(busy = false, phoneSince = 100.0, computerSince = 0.0))
        assertEquals(false, DeskPlayer.mayShow(busy = true, phoneSince = null, computerSince = 500.0))
    }

    @Test
    fun onlyAddressesOfTailscaleCountAsSuch() {
        fun of(a: Int, b: Int) = DeskAddresses.isTailscale(byteArrayOf(a.toByte(), b.toByte(), 1, 1))
        assertTrue(of(100, 64))
        assertTrue(of(100, 127))
        assertEquals(false, of(100, 63))
        assertEquals(false, of(100, 128))
        assertEquals(false, of(192, 168))
        assertEquals(false, DeskAddresses.isTailscale(ByteArray(16) { 100 }))
    }

    @Test
    fun aNewOrderMovesOnlyWhatItNames() {
        val rows = listOf("a", "direct", "b", "c")
        assertEquals(listOf("c", "direct", "a", "b"), DeskExtensions.placed(rows, listOf("c", "a", "b")))
        assertEquals(listOf("b", "direct", "a", "c"), DeskExtensions.placed(rows, listOf("b", "gone", "a", "b")))
        assertEquals(rows, DeskExtensions.placed(rows, emptyList()))
    }

    @Test
    fun whatOnlyAnotherQualityAsksStandsWhereItIsAskedThere() {
        assertEquals(listOf("b", "a"), DeskExtensions.joined(listOf("a"), listOf("b", "a")))
        assertEquals(listOf("a", "b", "c", "d"), DeskExtensions.joined(listOf("a", "d"), listOf("a", "b", "c", "d")))
        assertEquals(listOf("a", "b", "c"), DeskExtensions.joined(listOf("a"), listOf("a", "b", "c")))
        assertEquals(listOf("a", "b"), DeskExtensions.joined(listOf("a", "b"), listOf("b", "a")))
        assertEquals(listOf("a", "b"), DeskExtensions.joined(emptyList(), listOf("a", "b")))
    }
}
