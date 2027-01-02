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

package com.music.spotui.lyrics

import android.app.Application
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Lyrics files that the listener imports, for songs of the catalog and for any other song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsImportTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val id = "4uLU6hMCjMI75M1A2tKUQC"

    private fun ttml(track: String? = null) = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Line">
        ${track?.let { "<head><metadata><amll:meta xmlns:amll=\"http://www.example.com/ns/amll\" key=\"spotifyId\" value=\"$it\"/></metadata></head>" }.orEmpty()}
        <body dur="0:10.000"><div><p begin="0:01.000" end="0:03.000">First line</p><p begin="0:03.000" end="0:05.000">Second line</p></div></body></tt>
    """.trim()

    private fun keep(name: String, text: String = ttml()) {
        val file = LyricsImport.file(app, name)!!
        file.parentFile!!.mkdirs()
        file.writeText(text)
    }

    @Test
    fun aSongOfTheCatalogKeepsItsFileUnderItsId() {
        assertEquals(id, LyricsImport.name(id, "Song", "Band"))
        assertEquals("$id.ttml", LyricsImport.file(app, id)!!.name)
    }

    @Test
    fun anyOtherSongHasAFileOfItsOwn() {
        val name = LyricsImport.name("", "Edit / audio", "Some Channel")
        val file = LyricsImport.file(app, name)!!
        assertEquals(File(app.filesDir, "lyrics-import"), file.parentFile)
        assertTrue(file.name, file.name.matches(Regex("song-[0-9a-f]{64}\\.ttml")))
        assertEquals(file, LyricsImport.file(app, LyricsImport.name("", "EDIT / Audio", "Some Channel")))
        assertNotEquals(file, LyricsImport.file(app, LyricsImport.name("", "Edit / audio", "Another Channel")))
        assertNull("nothing plays", LyricsImport.file(app, LyricsImport.name("", "", "")))
        assertNull(LyricsImport.parsed(app, name))
        keep(name)
        val lyrics = LyricsImport.parsed(app, name)!!
        assertEquals("", lyrics.getString("trackId"))
        assertEquals("First line", lyrics.getJSONArray("lines").getJSONObject(0).getString("text"))
        assertTrue(lyrics.getBoolean("imported"))
    }

    @Test
    fun theLookupFindsTheFileOfASongWithoutACatalogId() {
        keep(LyricsImport.name("", "Edit", "Some Channel"))
        val sources = LyricsSources()
        assertEquals("Line", sources.imported(app, LyricsImport.name("", "Edit", "Some Channel"))!!.getString("mode"))
        assertNull(sources.imported(app, LyricsImport.name(id, "Edit", "Some Channel")))
    }

    @Test
    fun onlySongsOfTheCatalogAreComparedWithTheTrackAFileNames() {
        val other = ttml("0VjIjW4GlUZAMYd2vXMi3b")
        assertTrue(TtmlLyrics.parse(other).spotifyIds.isNotEmpty())
        assertThrows(IOException::class.java) { TtmlLyrics.verify(id, 0L, other) }
        assertEquals(2, TtmlLyrics.verify("", 0L, other).lines)
        // The length counts for every song whose length is known.
        assertThrows(IOException::class.java) { TtmlLyrics.verify("", 300_000L, ttml()) }
    }
}
