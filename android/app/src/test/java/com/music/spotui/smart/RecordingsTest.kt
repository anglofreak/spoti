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
package com.music.spotui.smart

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.replay.stats.HeardSong
import com.music.spotui.smart.Recordings.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** Which entries count as one recording, and what is known of it afterwards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingsTest {
    private fun id(n: Int) = "track" + n.toString().padStart(17, '0')

    private fun song(n: Int, title: String = "Song $n", length: Int = 200_000, added: Long? = null, artist: String = "Artist") =
        SongsModel(n, title, "Album", artist, "", "spotify:track:${id(n)}", spotifyTrackId = id(n), durationMs = length, addedAt = added)

    private fun file(n: Int, title: String, length: Int, artist: String = "Artist") =
        SongsModel(-n, title, "Unknown album", artist, "", "content://media/$n", durationMs = length, addedAt = 50)

    private fun Recordings.only() = facts().single()

    @Test
    fun `the same recording counts once, with what every list says of it`() {
        val all = Recordings(tagsOf = { if (it.id == 2) listOf("gym") else emptyList() }, tempoOf = { if (it.id == -3) 120.0 else null })
        all.add(song(1, "Same", added = 900), Source.LIKED)
        all.add(song(2, "same ", length = 201_500, added = 300), Source.PLAYLIST, "list")
        all.add(song(1, "Same"), Source.DOWNLOADS)
        all.add(file(3, "SAME", 199_000), Source.PHONE)
        val facts = all.only()
        assertEquals(1, all.song(facts)?.id)
        assertEquals(900L, facts.lovedAt)
        assertEquals("the earliest date", 50L, facts.addedAt)
        assertTrue(facts.loved && facts.downloaded && facts.onPhone)
        assertEquals(listOf("gym"), facts.tags.toList())
        assertEquals(listOf("list"), facts.playlists.toList())
        assertEquals(120.0, facts.bpm!!, 0.0)
    }

    @Test
    fun `another length or another artist is another recording`() {
        val all = Recordings()
        all.add(song(1, "Same"), Source.PLAYLIST)
        all.add(song(2, "Same", length = 260_000), Source.PLAYLIST)
        all.add(song(3, "Same", artist = "Somebody"), Source.PLAYLIST)
        assertEquals(3, all.size)
        // The length of a fourth one is not known, so it is taken for the first.
        all.add(song(4, "Same", length = 0), Source.PLAYLIST)
        assertEquals(3, all.size)
    }

    @Test
    fun `the explicit and the clean version are two recordings`() {
        val all = Recordings()
        all.add(song(1, "Same").copy(explicit = true), Source.LIKED)
        all.add(song(2, "Same"), Source.PLAYLIST)
        assertEquals(listOf(true, false), all.facts().map { it.explicit })
        // Another release of each goes to its own, and so does a download that says nothing.
        all.add(song(3, "Same").copy(explicit = true), Source.PLAYLIST, "list")
        all.add(song(4, "Same"), Source.PLAYLIST, "other")
        all.add(song(5, "Same"), Source.DOWNLOADS)
        val (explicit, clean) = all.facts()
        assertEquals(2, all.size)
        assertEquals(listOf("list"), explicit.playlists.toList())
        assertEquals(listOf("other"), clean.playlists.toList())
        assertTrue(clean.downloaded && !explicit.downloaded)
    }

    /** Files and saved songs often have no flag, which does not make them the clean version. */
    @Test
    fun `an entry that does not say so is not the clean version`() {
        val all = Recordings()
        all.add(song(1, "Same").copy(explicit = true), Source.LIKED)
        all.add(song(2, "Same"), Source.DOWNLOADS)
        all.add(file(3, "Same", 200_000), Source.PHONE)
        val facts = all.only()
        assertTrue(facts.explicit && facts.downloaded && facts.onPhone)
    }

    @Test
    fun `an entry that is gone or has no picture gives way to a better one`() {
        val all = Recordings()
        all.add(song(1, "Same").copy(coverUri = "one", spotifyPlayable = false), Source.LIKED)
        all.add(song(2, "Same"), Source.PLAYLIST)
        assertEquals(2, all.song(all.only())?.id)
        all.add(song(3, "Same").copy(coverUri = "three"), Source.PLAYLIST)
        assertEquals(3, all.song(all.only())?.id)
        all.add(song(4, "Same").copy(coverUri = "four"), Source.PLAYLIST)
        assertEquals("the first of equal ones stays", 3, all.song(all.only())?.id)
        assertTrue(all.only().loved)
    }

    @Test
    fun `the day of liking is not lost to another release`() {
        val all = Recordings()
        all.add(song(1, "Same", added = 900), Source.LIKED)
        all.add(song(2, "Same", added = 300), Source.LIKED)
        assertEquals(900L, all.only().lovedAt)
        all.add(song(3, "Same"), Source.LIKED)
        assertEquals(900L, all.only().lovedAt)
    }

    /** The history knows a song by name when its id is another one. Turkish has its own small letter for I. */
    @Test
    fun `plays are found by name in every language of the phone`() {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr"))
        try {
            val all = Recordings()
            all.add(song(1, "INDIGO", artist = "IDLES"), Source.LIKED)
            all.heard(HeardSong(id(9), "Indigo", "Idles", plays = 4, last = 5)) { null }
            assertEquals(4, all.only().plays)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `plays are added together over months and releases`() {
        val all = Recordings()
        all.add(song(1, "Same"), Source.LIKED)
        all.add(song(2, "Same", length = 260_000), Source.LIKED)
        fun heard(id: String, plays: Int, last: Long) = all.heard(HeardSong(id, "Same", "Artist", plays = plays, ms = plays * 1000L, last = last)) { null }
        heard(id(1), 2, 10)
        heard(id(1), 3, 40)
        heard(id(2), 7, 20)
        heard(id(9), 1, 90)
        heard("history:same\tartist", 1, 5)
        val (first, second) = all.facts()
        assertEquals("by id, and by name for other releases", 7, first.plays)
        assertEquals(90L, first.lastPlayed)
        assertEquals(7000L, first.playedMs)
        assertEquals(7, second.plays)
    }

    @Test
    fun `a song of the history alone is taken from it, when it can be played`() {
        val all = Recordings()
        repeat(2) { all.heard(HeardSong(id(5), "Song 5", "Artist", plays = 1, last = 5)) { song(5, length = 0) } }
        all.heard(HeardSong("content://gone", "Gone", "Artist", plays = 1, last = 5)) { null }
        val facts = all.only()
        assertEquals(2, facts.plays)
        assertNull(facts.durationMs)
        assertNull(facts.addedAt)
        assertEquals(5, all.song(facts)?.id)
    }

    @Test
    fun `songs without a title are left out, and stand-ins for names are no values`() {
        val all = Recordings()
        all.add(song(1, ""), Source.PLAYLIST)
        all.add(file(2, "Track 01", 1000, artist = "Unknown artist"), Source.PHONE)
        val facts = all.only()
        assertNull(facts.album)
        assertTrue(facts.artists.isEmpty())
        assertFalse(facts.loved)
    }

    @Test
    fun `each artist of a credit can be asked for, and the credit as a whole`() {
        assertEquals(listOf("A", "B", "A, B"), Recordings.artistsOf("A, B"))
        assertEquals(listOf("Tyler", "The Creator", "Tyler, The Creator"), Recordings.artistsOf("Tyler, The Creator"))
        assertEquals(listOf("A"), Recordings.artistsOf("A"))
        assertEquals(emptyList<String>(), Recordings.artistsOf(" "))
    }
}
