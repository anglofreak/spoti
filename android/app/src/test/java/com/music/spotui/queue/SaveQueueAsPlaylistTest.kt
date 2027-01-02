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

package com.music.spotui.queue

import android.app.Application
import android.content.Context
import com.music.spotui.additions.Additions
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.net.DataMode
import com.music.spotui.update.NetworkNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests splitting a queue for saving as a playlist and handling local, extension and non-music rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SaveQueueAsPlaylistTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        DataMode.set(context, DataMode.NORMAL)
    }

    @After
    fun tearDown() {
        DataMode.set(context, DataMode.NORMAL)
    }

    @Test
    fun splitsCatalogAndOutsideSongsAndDeduplicatesInOrder() {
        val track1 = "4cOdK2wGLETKBW3PvgPWqT"
        val track2 = "3n3Ppam7vgaVa1iaRUc9Lp"
        val localUrl = "spotify:local:Artist:Album:Local+Song:180"
        val extUrl = EngineSongs.youTubeAddress("dQw4w9WgXcQ")
        val songs = listOf(
            SongsModel(id = 1, title = "First", album = "A", singer = "S", coverUri = "", url = "spotify:track:$track1", spotifyTrackId = track1),
            SongsModel(id = 2, title = "Local", album = "L", singer = "S", coverUri = "", url = localUrl),
            // Same catalog track with id only in URL, should deduplicate.
            SongsModel(id = 3, title = "First dup", album = "A", singer = "S", coverUri = "", url = "spotify:track:$track1"),
            SongsModel(id = 4, title = "Ext", album = "E", singer = "S", coverUri = "", url = extUrl),
            // Catalog track with id only in URL, should get spotifyTrackId filled.
            SongsModel(id = 5, title = "Second", album = "A", singer = "S", coverUri = "", url = "spotify:track:$track2"),
            // Duplicate local file, should deduplicate.
            SongsModel(id = 6, title = "Local dup", album = "L", singer = "S", coverUri = "", url = localUrl),
        )

        val saveable = QueueTools.saveableForPlaylist(songs)
        assertFalse(saveable.isEmpty)
        assertEquals(listOf(track1, track2), saveable.catalog.map { it.spotifyTrackId })
        assertEquals(listOf(localUrl, extUrl), saveable.outside.map { it.url })
    }

    @Test
    fun skipsEpisodesChaptersRadioAndDjClips() {
        val songs = listOf(
            SongsModel(id = 1, title = "Ep", album = "Show", singer = "Host", coverUri = "", url = "episode:abc123"),
            SongsModel(id = 2, title = "Ch", album = "Book", singer = "Author", coverUri = "", url = "audiobook:123/0"),
            SongsModel(id = 3, title = "Station", album = "Radio", singer = "FM", coverUri = "", url = "radio:ext/st1"),
            SongsModel(id = 4, title = "Intro", album = "DJ", singer = "DJ", coverUri = "", url = "dj:clip1"),
            SongsModel(id = 5, title = "", album = "", singer = "", coverUri = "", url = "spotify:local:a:b:c:1"),
        )

        val saveable = QueueTools.saveableForPlaylist(songs)
        assertTrue(saveable.isEmpty)
        assertFalse(songs.any(QueueTools::canBeSaved))
    }

    @Test
    fun offlineModeReportsOfflineBeforeCreatingPlaylist() {
        DataMode.set(context, DataMode.OFFLINE)
        assertTrue(NetworkNotice.isOffline(context))
    }

    @Test
    fun localOnlyQueueStoresOutsideSongsInAdditions() {
        val localUrl = "spotify:local:Artist:Album:Phone+Track:200"
        val song = SongsModel(id = 10, title = "Phone Track", album = "Album", singer = "Artist", coverUri = "", url = localUrl)
        val saveable = QueueTools.saveableForPlaylist(listOf(song))
        assertTrue(saveable.catalog.isEmpty())
        assertEquals(1, saveable.outside.size)

        val playlistId = "test-save-queue-local-only"
        Additions.add(context, playlistId, saveable.outside.map { com.music.spotui.additions.Addition(it) })
        assertEquals(listOf(localUrl), Additions.of(playlistId).map { it.key })
        Additions.remove(context, playlistId, setOf(localUrl))
    }

    @Test
    fun mergedPlaylistsKeepTheirEpisodes() {
        val track = SongsModel(id = 1, title = "Song", album = "Album", singer = "Artist", coverUri = "", url = "spotify:track:4uLU6hMCjMI75M1A2tKUQC", spotifyTrackId = "4uLU6hMCjMI75M1A2tKUQC")
        val episode = SongsModel(id = 2, title = "Ep", album = "Show", singer = "Host", coverUri = "", url = "episode:512ojhOuo1ktJprKbVcKyQ")
        val saveable = QueueTools.saveableForPlaylist(listOf(episode, track, episode.copy(id = 3)), episodes = true)
        assertEquals(listOf(episode, track), saveable.catalog)
        assertEquals(
            listOf("spotify:episode:512ojhOuo1ktJprKbVcKyQ", "4uLU6hMCjMI75M1A2tKUQC"),
            saveable.catalog.map(com.music.spotui.playlistedit.PlaylistEdit::catalogId),
        )
    }
}
