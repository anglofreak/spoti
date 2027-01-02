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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ArtistPageCache
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.modes.AppModes
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What follows when a list has ended, with Autoplay as it is after an install. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListEndTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        ListEnd.repository = AppRepository(Api(context))
    }

    @After
    fun tearDown() {
        ListEnd.repository = null
        ListEnd.following = WhatFollows::after
        ArtistPageCache.clear()
        AlbumPageCache.clear()
        SongPlayer.unbindState(state)
        // All tests of a process share the player, which would go on naming songs of the ended list.
        SongPlayer::class.java.getDeclaredField("listEndCue").apply { isAccessible = true }.set(null, null)
        SongPlayer.currentRequest = ""
    }

    @Test
    fun autoplayIsOnUntilTheListenerTurnsItOff() {
        assertTrue(ListEnd.autoplay(context))
        ListEnd.setAutoplay(context, false)
        assertFalse(ListEnd.autoplay(context))
    }

    @Test
    fun withoutAConnectionTheListStopsAtOnce() {
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        playLastOf(songs(3))

        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))

        // The request runs on another thread; the player's own clock moves by one second at most.
        repeat(20) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
        assertEquals(0, state.songIndex.value)
        assertFalse(state.playingState.value)
    }

    @Test
    fun aListWithoutCatalogSongsStops() {
        playLastOf(songs(3).map { it.copy(url = "episode:${it.id}", spotifyTrackId = "") })

        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))

        assertEquals(0, state.songIndex.value)
        assertFalse(state.playingState.value)
    }

    @Test
    fun theOtherSongsOfAnArtistFollowTheirPopularSongs() {
        AppModes.setModes(context, spotify = true, local = false)
        ListEnd.setAutoplay(context, false)
        val popular = songs(3)
        // The first release holds a popular song again, the second one a song of somebody else.
        val single = listOf(popular[0].copy(id = 1, spotifyTrackId = "again"))
        val album = songs(5).map { it.copy(id = it.id + 100, title = "Album ${it.id}") } + songs(1).map { it.copy(id = 2, title = "Guest", singer = "Somebody") }
        val older = songs(2).map { it.copy(id = it.id + 200, title = "Older ${it.id}") }
        keepArtist(popular, releases = listOf("single" to single, "album" to album, "older" to older))
        startOf(popular)

        ListEnd.topUp(state, context)
        settle { state.queue.value.size > 3 }

        assertEquals(popular.map { it.id } + album.dropLast(1).map { it.id }, state.queue.value.map { it.id })
        assertEquals("the queue stays the artist's list", "Artist", state.phoneList?.name)
        assertFalse(state.isRecommended(album[0].id))

        // At the end of the album the next release follows, and after it the list ends.
        select(state.queue.value.lastIndex)
        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))
        settle { state.queue.value.size > 8 }
        assertEquals(older.map { it.id }, state.queue.value.takeLast(2).map { it.id })
        settle { state.songId.value == older[0].id }
        assertEquals(older[0].id, state.songId.value)

        select(state.queue.value.lastIndex)
        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))
        assertEquals(0, state.songIndex.value)
        assertFalse(state.playingState.value)
    }

    @Test
    fun aListThatIsNoArtistsPageDoesNotGoOnWithAnArtist() {
        ListEnd.setAutoplay(context, false)
        keepArtist(songs(3), releases = listOf("album" to songs(5).map { it.copy(id = it.id + 100, title = "Album ${it.id}") }))
        playLastOf(songs(3))

        assertTrue(ListEnd.reachedEnd(state, context, automatic = true))
        settle { false }

        assertEquals(3, state.queue.value.size)
        assertEquals(0, state.songIndex.value)
    }

    @Test
    fun twoSongsOfAutoplayPassedOverInARowBringOthers() {
        AppModes.setModes(context, spotify = true, local = false)
        val first = songs(6).map { it.copy(id = it.id + 100, spotifyTrackId = "first${it.id}", title = "First ${it.id}") }
        val second = songs(4).map { it.copy(id = it.id + 200, spotifyTrackId = "second${it.id}", title = "Second ${it.id}") }
        val asked = ArrayList<Pair<List<String>, List<SongsModel>>>()
        ListEnd.following = { _, seeds, _, _, passed ->
            asked += seeds.map { it.first } to passed
            (if (asked.size == 1) first else second).map { it to Reason.like("", seeds[0].first) }
        }
        playLastOf(songs(6))

        ListEnd.topUp(state, context)
        settle { state.queue.value.size > 6 }
        assertEquals("the last three songs and one of the others", listOf("listend5", "listend4", "listend3"), asked[0].first.take(3))
        assertEquals(4, asked[0].first.size)

        // One that is passed over and one that is heard change nothing.
        for ((at, position) in listOf(6 to 5_000L, 7 to 190_000L, 8 to 5_000L)) leave(at, position)
        settle { false }
        assertEquals(12, state.queue.value.size)

        leave(9, 5_000)
        settle { asked.size == 2 && state.queue.value.size != 12 }
        assertEquals("what was heard stays", (songs(6) + first.take(5) + second).map { it.id }, state.queue.value.map { it.id })
        assertEquals(first[4].id, state.songId.value)
        assertEquals(listOf(first[0], first[2], first[3]), asked[1].second)
        assertFalse("songs that were passed over say nothing of what comes", asked[1].first.any { it in listOf(first[0], first[2], first[3]).map(SongsModel::spotifyTrackId) })
        assertTrue(state.isRecommended(second[0].id))
    }

    /** Leaves the song in [row] at [positionMs] for the one after it. */
    private fun leave(row: Int, positionMs: Long) {
        val song = state.queue.value[row]
        select(row + 1)
        ListEnd.left(state, context, song, positionMs, song.durationMs.toLong())
    }

    private fun startOf(list: List<SongsModel>) {
        playLastOf(list)
        state.nameStartedList(PhoneList("Artist", artistRoute("Artist", "artist-id")))
    }

    private fun select(index: Int) {
        val song = state.queue.value[index]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "")
    }

    private fun keepArtist(popular: List<SongsModel>, releases: List<Pair<String, List<SongsModel>>>) {
        val albums = releases.map { (id, _) -> AlbumsModel(id.hashCode(), "Artist", "", id, "2020", spotifyId = id) }
        ArtistPageCache.put(
            ArtistOverviewModel(
                id = "artist-id", name = "Artist", topTracks = popular.map { ArtistTrackUi(it) },
                popularReleases = albums.take(2), discography = albums,
            ),
        )
        for ((id, songs) in releases) AlbumPageCache.put(id, "Artist", AlbumPage(songs, AlbumDetails(id = id)))
    }

    private fun settle(reached: () -> Boolean) {
        repeat(60) {
            if (reached()) return
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        }
    }

    private fun playLastOf(list: List<SongsModel>) {
        state.replaceQueueByUser(list)
        val song = list.last()
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, list.lastIndex, "")
    }

    private fun songs(count: Int) = List(count) { i ->
        SongsModel(
            id = 9000 + i,
            title = "List end $i",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:listend$i",
            spotifyTrackId = "listend$i",
            durationMs = 200_000,
        )
    }
}
