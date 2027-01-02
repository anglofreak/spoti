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
package com.music.spotui.recognize

import android.net.Uri
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.local.LocalSong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The song that is offered is the recording that was heard, or none. The entries are answers of the catalog of 2026-12-30. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FoundSongsTest {
    private val asked = ArrayList<String>()

    private fun entry(id: String, title: String, artists: String, album: String = "") =
        SpotifyTrack(id = id, name = title, artists = artists.split(", ").map { SpotifySimpleArtist(name = it) }, album = SpotifySimpleAlbum(name = album))

    private fun find(heard: NamedSong, vararg answers: Pair<String, List<SpotifyTrack>>): String? = runBlocking {
        FoundSongs.inCatalog(heard) { query, _ ->
            asked += query
            answers.firstOrNull { query.startsWith(it.first) }?.second.orEmpty()
        }?.id
    }

    @Test
    fun `the ISRC finds it, on the album that was named`() {
        val hits = listOf(entry("sampler", "As It Was", "Harry Styles", "Mundial 2026"), entry("album", "As It Was", "Harry Styles", "Harry's House"))
        assertEquals("album", find(NamedSong("As It Was", "Harry Styles", "Harry\u2019s House", "ussm12200612"), "isrc:USSM12200612" to hits))
        assertEquals("sampler", find(NamedSong("As It Was", "Harry Styles", "", "USSM12200612"), "isrc:" to hits))
        assertEquals("nothing else is asked for", 2, asked.size)
    }

    @Test
    fun `with the ISRC a title in another script is no obstacle, and another artist is`() {
        val lisa = NamedSong("Gurenge", "LiSA", isrc = "JPE301900402")
        assertEquals("song", find(lisa, "isrc:" to listOf(entry("song", "\u7d05\u84ee\u83ef", "LiSA"))))
        assertEquals("name", find(lisa, "isrc:" to listOf(entry("name", "\u7d05\u84ee\u83ef", "\u30ea\u30b5"))))
        assertNull(find(NamedSong("Idol", "YOASOBI", isrc = "JPU902300945"), "isrc:" to listOf(entry("wrong", "Get Wild", "TM NETWORK"))))
    }

    @Test
    fun `somebody else's version is not offered`() {
        val hits = listOf(entry("cover", "Gurenge (From \"Demon Slayer\")", "Lia Freitag", "Anime Dreams, Vol.2"), entry("piano", "Gurenge", "LiSA Piano Tribute"))
        assertNull(find(NamedSong("Gurenge", "LiSA"), "Gurenge" to hits))
    }

    @Test
    fun `a live version is not the song, and the song is not the live version`() {
        val song = entry("song", "Bohemian Rhapsody - Remastered 2011", "Queen")
        val live = entry("live", "Bohemian Rhapsody - Live Aid", "Queen")
        assertEquals("song", find(NamedSong("Bohemian Rhapsody", "Queen"), "Bohemian" to listOf(live, song)))
        assertNull(find(NamedSong("Bohemian Rhapsody", "Queen"), "Bohemian" to listOf(live)))
        assertEquals("live", find(NamedSong("Bohemian Rhapsody (Live Aid)", "Queen"), "Bohemian" to listOf(song, live)))
        assertNull(find(NamedSong("Bohemian Rhapsody (Live Aid)", "Queen"), "Bohemian" to listOf(song)))
    }

    @Test
    fun `several artists in one name, guests in the title`() {
        assertEquals("a", find(NamedSong("Under Pressure", "Queen & David Bowie"), "Under" to listOf(entry("a", "Under Pressure (feat. David Bowie)", "Queen, David Bowie"))))
        assertEquals("b", find(NamedSong("Starboy (feat. Daft Punk)", "The Weeknd"), "Starboy" to listOf(entry("b", "Starboy", "The Weeknd, Daft Punk"))))
    }

    @Test
    fun `Japanese and Arabic titles, and one without a name to search for`() {
        assertEquals("a", find(NamedSong("\u7d05\u84ee\u83ef", "LiSA"), "\u7d05" to listOf(entry("a", "\u7d05\u84ee\u83ef", "LiSA"))))
        val arabic = "\u062a\u0645\u0644\u064a \u0645\u0639\u0627\u0643"
        assertEquals("b", find(NamedSong(arabic, "Amr Diab"), "\u062a" to listOf(entry("b", arabic, "Amr Diab"))))
        assertNull(find(NamedSong("???", ""), "isrc:" to emptyList()))
    }

    private fun file(id: Long, title: String, artist: String, album: String) =
        LocalSong(id, Uri.parse("content://media/$id"), "/music/$id.mp3", title, artist, album, 0, null, 200_000, 0, "/music", "music")

    @Test
    fun `a file of the phone is taken when it is the same recording`() {
        val song = file(1, "Bohemian Rhapsody", "Queen", "A Night at the Opera")
        val live = file(2, "Bohemian Rhapsody (Live)", "Queen", "A Night at the Opera")
        val cover = file(3, "Bohemian Rhapsody", "Queen Tribute Band", "A Night at the Opera")
        val heard = NamedSong("Bohemian Rhapsody", "Queen", "A Night at the Opera")
        assertEquals(1L, FoundSongs.among(listOf(live, cover, song), heard)?.id)
        assertNull(FoundSongs.among(listOf(live), heard))
        assertNull(FoundSongs.among(listOf(cover), heard))
        assertNull(FoundSongs.among(emptyList(), heard))
    }
}
