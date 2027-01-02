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

package com.music.spotui.play

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which playlist is opened as the radio of a song, an artist or an album. */
class CatalogRadioTest {
    private val asked = ArrayList<String>()

    /** Looks for the radio of [seed] where [playlists] are named for addresses, [missing] do not exist and [songs] belong to the seed. */
    private fun find(seed: RadioSeed, playlists: Map<String, String>, missing: Set<String> = emptySet(), songs: List<String> = emptyList()) = runBlocking {
        asked.clear()
        CatalogRadio.find(seed, { asked += it; playlists[it] }, { it !in missing }, { songs })
    }

    @Test
    fun aSmallArtistHasTheRadioOfTheService() {
        assertEquals("station", find(RadioSeed.artist("small", "zx!"), mapOf("spotify:artist:small" to "station")))
        assertEquals("station", find(RadioSeed.album("a", "Album"), mapOf("spotify:album:a" to "station")))
        assertEquals("station", find(RadioSeed.song("t", "Song"), mapOf("spotify:track:t" to "station")))
        assertEquals(listOf("spotify:track:t"), asked)
    }

    /** The service also names a playlist where it has no radio; that one does not exist. */
    @Test
    fun anArtistWithoutARadioGetsTheOneOfASong() {
        val playlists = mapOf("spotify:artist:a" to "none", "spotify:track:1" to "empty", "spotify:track:2" to "second")
        assertEquals("second", find(RadioSeed.artist("a", "Artist"), playlists, missing = setOf("none", "empty"), songs = listOf("1", "2", "3")))
        assertEquals(listOf("spotify:artist:a", "spotify:track:1", "spotify:track:2"), asked)
        assertEquals("second", find(RadioSeed.artist("b", "Artist"), playlists, songs = listOf("2")))
    }

    @Test
    fun withoutAnyRadioThereIsNone() {
        assertNull(find(RadioSeed.artist("a", "Artist"), emptyMap(), songs = (1..20).map { "$it" }))
        assertEquals("the artist and five songs are asked for", 6, asked.size)
        assertNull(find(RadioSeed.song("t", "Song"), emptyMap(), songs = listOf("1")))
        assertEquals("a song stands for itself only", listOf("spotify:track:t"), asked)
    }
}
