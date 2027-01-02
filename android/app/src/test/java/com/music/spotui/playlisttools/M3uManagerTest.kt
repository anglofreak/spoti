/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/playlist/M3uManagerTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.playlisttools

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test

class M3uManagerTest {

    @Test
    fun `percent-encoded entries and file addresses are read as paths`() {
        assertEquals("/storage/emulated/0/Music/My Song.mp3", decodeFilePath("file:///storage/emulated/0/Music/My%20Song.mp3"))
        assertEquals("/storage/emulated/0/Music/My Song.mp3", decodeFilePath("file://localhost/storage/emulated/0/Music/My%20Song.mp3"))
        assertEquals("Music/Canción + más.mp3", decodeFilePath("Music/Canci%C3%B3n%20+%20m%C3%A1s.mp3"))
        assertEquals("Music/100% Hits 🎵.mp3", decodeFilePath("Music/100% Hits 🎵.mp3"))
        assertEquals("Music/%FF.mp3", decodeFilePath("Music/%FF.mp3"))
    }

    @Test
    fun `line breaks in names do not break the file`() {
        assertEquals("#EXTM3U\n#PLAYLIST:Empty list\n", M3uManager.exportPlaylist("Empty\r\nlist", emptyList()))
        val song = SongsModel(1, "Track\nOne", "Album", "Artist", "", "", spotifyTrackId = "4cOdK2wGLETKBW3PvgPWqT", durationMs = 213_900)
        assertEquals(
            "#EXTM3U\n#PLAYLIST:Mix\n#EXTINF:213,Artist - Track One\nhttps://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT\n",
            M3uManager.exportPlaylist("Mix", listOf(song)),
        )
    }
}
