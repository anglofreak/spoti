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
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.stream.Tune
import java.io.File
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

/** Tests Album shuffle: album contiguity, single-song albums mixed in, skip rules, and scale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumShuffleTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val history = File(context.filesDir, "nbplay/history.tsv")
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        Tune.prefs(context).edit().clear().commit()
        history.delete()
        PlayHistory.resetForTest()
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        LocalShuffle.set("off")
        Tune.prefs(context).edit().clear().commit()
        history.delete()
        PlayHistory.resetForTest()
        SongPlayer.unbindState(state)
    }

    private fun song(id: Int, album: String, artist: String, cover: String = "cover:$album") = SongsModel(
        id = id,
        title = "Track $id",
        album = album,
        singer = artist,
        coverUri = cover,
        url = "spotify:track:albumshuf$id",
        durationMs = 180_000,
    )

    /** A new album shuffle of [list], from [first] on when it is given. */
    private fun albumOrder(list: List<SongsModel>, first: SongsModel? = null): List<SongsModel> {
        LocalShuffle.set("album_shuffle")
        return if (first == null) LocalShuffle.order(list) else LocalShuffle.mixed(list, first.id)
    }

    @Test
    fun playsEachAlbumInItsOwnOrderAndMixesSingleSongAlbumsBetween() {
        val list = buildList {
            var id = 1
            for (a in 1..6) {
                for (t in 1..4) add(song(id++, "Album $a", "Artist $a"))
            }
            for (s in 1..6) {
                add(song(id++, "Single $s", "Solo $s"))
            }
        }
        val ordered = albumOrder(list)
        assertEquals(list.size, ordered.size)
        assertEquals(list.map { it.id }.toSet(), ordered.map { it.id }.toSet())

        // Every multi-song album appears as one contiguous run in its exact original track order.
        for (a in 1..6) {
            val expected = list.filter { it.album == "Album $a" }.map { it.id }
            val start = ordered.indexOfFirst { it.album == "Album $a" }
            assertEquals(expected, ordered.subList(start, start + expected.size).map { it.id })
        }
    }

    @Test
    fun followsTheOrderOfTheRecordWhereItIsKnown() {
        fun placed(id: Int, album: String, place: Int) = song(id, album, "Artist $album").copy(albumPlace = place)
        // Liked Songs lists the newest first, so an album that was saved whole stands there backwards.
        val list = listOf(placed(1, "A", 2001), placed(2, "A", 1002), placed(3, "B", 1002), placed(4, "A", 1001), placed(5, "B", 0), placed(6, "B", 1001))
        val ordered = albumOrder(list).map { it.id }
        assertEquals(listOf(4, 2, 1), ordered.filter { it in listOf(1, 2, 4) })
        // One song of the other album does not say its place, so that album stays as the list has it.
        assertEquals(listOf(3, 5, 6), ordered.filter { it in listOf(3, 5, 6) })
        assertEquals(listOf(2, 1), albumOrder(list, list[1]).take(2).map { it.id })
        assertEquals(4, albumOrder(list, list[1]).last().id)
    }

    @Test
    fun startsMidAlbumFinishesThatAlbumThenShufflesRest() {
        val list = listOf(
            song(1, "A", "Artist A"), song(2, "A", "Artist A"), song(3, "A", "Artist A"),
            song(4, "B", "Artist B"), song(5, "B", "Artist B"),
            song(6, "C", "Artist C"), song(7, "C", "Artist C"),
        )
        val ordered = albumOrder(list, list[1]) // starts at Track 2 of Album A
        assertEquals(listOf(2, 3), ordered.take(2).map { it.id })
        assertEquals(1, ordered.last().id)
        assertEquals(list.map { it.id }.toSet(), ordered.map { it.id }.toSet())
    }

    @Test
    fun respectsSkipRulesOnceAndRecent() {
        Tune.prefs(context).edit()
            .putBoolean(ShuffleRules.KEY_ONCE, true)
            .putInt(ShuffleRules.KEY_RECENT, 50)
            .commit()
        val recentAlbum = listOf(song(1, "Recent", "Artist R"), song(2, "Recent", "Artist R"))
        val freshAlbum = listOf(song(3, "Fresh", "Artist F"), song(4, "Fresh", "Artist F"))
        val duplicate = song(3, "Fresh", "Artist F")
        recentAlbum.forEach { s ->
            PlayHistory.record(
                PlayHistory.Entry().apply {
                    ts = System.currentTimeMillis()
                    sid = "albumshuf${s.id}"
                    id = s.id
                    durMs = 180_000L
                    playedMs = 175_000L
                    title = s.title
                    artist = s.singer
                    album = s.album
                },
            )
        }
        val ordered = albumOrder(recentAlbum + freshAlbum + duplicate)
        // Duplicate removed, Fresh album comes before Recent album.
        assertEquals(listOf(3, 4, 1, 2), ordered.map { it.id })
    }

    @Test
    fun switchesBetweenOffShuffleAndAlbumShuffleAndRestoresOriginal() {
        val list = buildList {
            var id = 1
            for (a in 1..5) {
                for (t in 1..3) add(song(id++, "Album $a", "Artist $a"))
            }
        }
        state.replaceQueueByUser(list)
        state.updateSongState(list[0].coverUri, list[0].title, list[0].singer, true, list[0].id, 0, list[0].album)

        assertTrue(LocalShuffle.set("album_shuffle"))
        assertEquals("album_shuffle", LocalShuffle.wire())
        assertTrue(LocalShuffle.enabled())
        assertTrue(state.shuffle.value)
        assertEquals(listOf(1, 2, 3), state.queue.value.take(3).map { it.id })

        // Turning off restores exact original list order.
        assertTrue(LocalShuffle.set("off"))
        assertEquals(list.map { it.id }, state.queue.value.map { it.id })
        assertFalse(state.shuffle.value)
    }

    @Test
    fun offeredChoicesKeepCyclingUnchangedAndListChoicesAddAlbumShuffle() {
        assertFalse(SpotifyShuffleMode.ALBUM_SHUFFLE in SpotifyShuffleMode.offered(context))
        assertTrue(SpotifyShuffleMode.ALBUM_SHUFFLE in SpotifyShuffleMode.listChoices(context, includeAlbum = true))
        assertFalse(SpotifyShuffleMode.ALBUM_SHUFFLE in SpotifyShuffleMode.listChoices(context, includeAlbum = false))
    }

    @Test
    fun handlesFiveThousandSongsQuickly() {
        val list = List(5_000) { i ->
            val albumIdx = i / 10
            song(i + 1, "Album $albumIdx", "Artist ${albumIdx % 50}")
        }
        val startNs = System.nanoTime()
        val ordered = albumOrder(list, list[0])
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertEquals(5_000, ordered.size)
        assertTrue("Expected fast album shuffle on 5,000 tracks, took ${elapsedMs} ms", elapsedMs < 500L)
    }
}
