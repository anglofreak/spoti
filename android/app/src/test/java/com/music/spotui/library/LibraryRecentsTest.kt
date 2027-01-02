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
package com.music.spotui.library

import android.app.Application
import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.screens.LibraryFilter
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.buildLibraryUiItems
import com.metrolist.spotify.SpotifyFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What comes first in the Library when it is sorted by "Recents". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryRecentsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun reset() = LibraryRecents.reset()

    /** An entry whose id, like those of the service, has 22 characters. */
    private fun entry(name: String, playlist: Boolean = true) = LibraryEntry(name.padEnd(22, '0'), name, "", "", playlist)

    private fun play(name: String) = LibraryRecents.played(context, SpotifyPlaybackContext("playlist", name.padEnd(22, '0')), null)

    private fun shown(entries: List<LibraryEntry>, tree: FolderTree = FolderTree.EMPTY, order: LibrarySortOrder = LibrarySortOrder.RECENTS) =
        buildLibraryUiItems(entries, emptyList(), LibraryFilter.PLAYLISTS, "", order, tree = tree, played = LibraryRecents.times(context)).map { it.title }

    @Test
    fun aPlayedPlaylistIsFirst() {
        val library = listOf(entry("a"), entry("b"), entry("c"))
        LibraryRecents.loaded(context, library)
        assertEquals(listOf("a", "b", "c"), shown(library))
        play("c")
        assertEquals(listOf("c", "a", "b"), shown(library))
        assertEquals(listOf("a", "b", "c"), shown(library, order = LibrarySortOrder.UPDATED))
        // The times are there after a restart.
        LibraryRecents.reset()
        assertEquals(listOf("c", "a", "b"), shown(library))
    }

    @Test
    fun whatTheServiceNewlyPutsInFrontStaysThere() {
        LibraryRecents.loaded(context, listOf(entry("a"), entry("b")))
        play("b")
        Thread.sleep(2)
        val library = listOf(entry("new"), entry("a"), entry("b"))
        LibraryRecents.loaded(context, library)
        assertEquals(listOf("new", "b", "a"), shown(library))
        // The same answer again changes nothing.
        Thread.sleep(2)
        play("b")
        LibraryRecents.loaded(context, library)
        assertEquals(listOf("b", "new", "a"), shown(library))
    }

    @Test
    fun whatMovedForwardIsFoundBehindPinnedLists() {
        fun moved(before: String, now: String) = LibraryRecents.movedForward(before.split(' '), now.split(' ')).joinToString(" ")
        assertEquals("c", moved("pin a b c", "pin c a b"))
        assertEquals("new", moved("pin a b", "pin new a b"))
        assertEquals("c b", moved("a b c d", "c b a d"))
        assertEquals("", moved("a b c", "a c"))
        // More of the list, and the library of another account.
        assertEquals("", moved("a b", "a b c d"))
        assertEquals("", moved("x y", "a b"))
        assertEquals("", moved("", "a b"))
    }

    @Test
    fun aFolderStandsWhereItsLatestPlaylistWould() {
        val library = listOf(entry("a"), entry("b"))
        val tree = FolderTree.build(listOf(SpotifyFolders.startUri("f1", "Folder"), "spotify:playlist:${entry("b").spotifyId}", SpotifyFolders.endUri("f1")))
        play("b")
        assertEquals(listOf("Folder", "a"), shown(library, tree))
    }

    @Test
    fun listsAreKnownByTheirPage() {
        fun id(route: String, name: String = "") = LibraryRecents.idOf(null, PhoneList(name, route))
        assertEquals("x1", id(artistRoute("A & B?", "x1")))
        assertEquals("x2", id(albumRoute("id=1", "Artist", "2020", "x2")))
        assertEquals("smart:1", id(smartRoute("smart:1")))
        assertNull(id("radio"))
        // A page that knows only a song of the album.
        val album = entry("Songs", playlist = false)
        LibraryRecents.loaded(context, listOf(album))
        assertEquals(album.spotifyId, id(albumRoute("Songs", "Artist", id = "spotify:track:1"), "Songs"))
        assertEquals(HomeCache.LIKED_SONGS_ID, LibraryRecents.idOf(SpotifyPlaybackContext.likedSongs(), null))
    }
}
