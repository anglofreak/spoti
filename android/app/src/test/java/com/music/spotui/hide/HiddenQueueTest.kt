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

package com.music.spotui.hide

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.BuildConfig
import com.music.spotui.MyApplication
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.connect.RemoteList
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.screens.withoutUnwanted
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A song hidden in a list is passed over while that list plays, however it was started, and nowhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenQueueTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState
    private val playlist = SpotifyPlaybackContext.playlist("37i9dQZEVXcJZyENOWUFo7")!!
    private val list = HiddenSongs.of(playlist)
    private val album = PhoneList("Blurryface", albumRoute("Blurryface", "Twenty One Pilots", id = "3cQO7jp5S9qLBoIVtbkSM1"))
    private val songs = songs(12)

    @Before
    fun setUp() = runBlocking {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(context, "", "")
        ChoiceStore.reset()
        File(context.filesDir, "choices").deleteRecursively()
        ChoiceStore.open(context)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        LocalShuffle.set("off")
        SongPlayer.unbindState(state)
        ChoiceStore.reset()
        File(context.filesDir, "choices").deleteRecursively()
        Unit
    }

    private fun songs(count: Int, first: Int = 0) = List(count) { n ->
        val i = first + n
        val id = "hiddenqueuetest%07d".format(i)
        SongsModel(8000 + i, "Hidden queue test $i", "Album", "Artist $i", "", "spotify:track:$id", spotifyTrackId = id, durationMs = 200_000)
    }

    private fun hide(vararg rows: Int, on: Boolean = true, where: String = list) =
        rows.forEach { HiddenSongs.set(context, where, songs[it].spotifyTrackId, on) }

    private fun rows() = state.queue.value.map { it.id - 8000 }
    private fun playing() = state.songId.value - 8000

    private fun play(from: List<SongsModel>, index: Int) {
        val song = from[index]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "")
    }

    /** Starts the list as a page does, which counts rows in the list it shows. */
    private fun start(index: Int, shown: List<SongsModel> = songs, from: SpotifyPlaybackContext? = playlist, page: PhoneList? = null) {
        state.replaceQueueByUser(shown, from, page)
        play(shown, index)
    }

    /** What transitions, preloading and the next button take, one after the other, for one pass of the list. */
    private fun pass(): List<Int> = buildList {
        add(playing())
        repeat(state.queue.value.size - 1) {
            val next = PlaybackTransitionGuard.adjacent(state.queue.value, state.songId.value, state.songIndex.value, true)!!
            state.updateSongState("", next.song.title, next.song.singer, true, next.song.id, next.index, "")
            add(playing())
        }
    }

    @Test
    fun withoutHiddenSongsTheQueueIsTheSameObject() {
        assertTrue(songs === HiddenSongs.without(list, songs))
        start(3)
        assertEquals((0..11).toList(), rows())
    }

    @Test
    fun hiddenSongsArePassedOverInOrder() {
        hide(1, 4, 5)
        start(3)
        assertEquals(listOf(0, 2, 3, 6, 7, 8, 9, 10, 11), rows())
        assertEquals(3, playing())
        assertEquals("the row is the one in the queue", 2, state.songIndex.value)
        assertEquals(listOf(3, 6, 7, 8, 9, 10, 11, 0, 2), pass())
    }

    @Test
    fun theOtherListsPlayThem() {
        hide(1, 4)
        start(0, from = SpotifyPlaybackContext.playlist("37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals((0..11).toList(), rows())
        start(0, from = SpotifyPlaybackContext.likedSongs())
        assertEquals((0..11).toList(), rows())
        start(0, from = null)
        assertEquals((0..11).toList(), rows())
    }

    @Test
    fun everyShuffleLeavesThemOut() {
        hide(1, 4, 5)
        val expected = (0..11).toSet() - setOf(1, 4, 5)
        for (mode in listOf("shuffle", "smart_shuffle", "album_shuffle")) {
            LocalShuffle.set("off")
            LocalShuffle.set(mode)
            start(3)
            assertEquals(mode, expected, rows().take(9).toSet())
            assertFalse(mode, rows().any { it in setOf(1, 4, 5) })
            LocalShuffle.set("off")
            assertEquals("$mode off again", expected.toList(), rows().filter { it in 0..11 })
        }
    }

    @Test
    fun shuffleSwitchedOnLaterLeavesThemOutToo() {
        hide(1, 4)
        start(0)
        LocalShuffle.set("shuffle")
        assertFalse(rows().any { it == 1 || it == 4 })
        LocalShuffle.set("off")
        assertEquals((0..11).toList() - listOf(1, 4), rows())
    }

    @Test
    fun carWidgetAndPlayButtonsStartWithoutThem() {
        hide(0, 1)
        assertEquals(2, state.startOrdered(songs, playlist)!!.id - 8000)
        assertEquals((2..11).toList(), rows())
        state.startShuffled(songs, playlist)
        assertEquals((2..11).toSet(), rows().toSet())
    }

    @Test
    fun aListWithEverySongHiddenDoesNotStart() {
        start(0, from = null)
        val choice = state.latestUserChoice()
        hide(*IntArray(12) { it })
        assertNull(state.startOrdered(songs, playlist))
        assertNull(state.startShuffled(songs, playlist))
        assertFalse(HiddenSongs.anyPlays(list, songs))
        assertEquals("what played goes on", 0, playing())
        assertEquals(choice, state.latestUserChoice())
        assertEquals((0..11).toList(), rows())
    }

    @Test
    fun aTapOnAHiddenSongPlaysNothing() {
        hide(2, 3)
        val hidden = HiddenSongs.hiddenIn(list)
        assertNull(PlaybackTransitionGuard.tapIndex(songs, 2, true, hidden))
        assertEquals(4, PlaybackTransitionGuard.tapIndex(songs, 4, true, hidden))
        // A row without an address gives way to the next one that plays, which is not a hidden one.
        val gone = songs.toMutableList().also { it[1] = it[1].copy(url = "") }
        assertEquals(4, PlaybackTransitionGuard.tapIndex(gone, 1, true, hidden))
        hide(0)
        assertEquals(1, PlaybackTransitionGuard.startIndex(songs, true, hidden = HiddenSongs.hiddenIn(list)))
    }

    @Test
    fun anAlbumPassesOverItsOwnHiddenSongs() {
        hide(2, where = HiddenSongs.album("3cQO7jp5S9qLBoIVtbkSM1"))
        start(0, from = null, page = album)
        assertEquals((0..11).toList() - 2, rows())
        start(0)
        assertEquals("the playlist has the song", (0..11).toList(), rows())
    }

    @Test
    fun hidingWhileTheListPlaysTakesTheSongOutAndShowingBringsItBack() {
        start(3)
        hide(4, 1)
        assertEquals((0..11).toList() - listOf(1, 4), rows())
        assertEquals(3, playing())
        assertEquals(2, state.songIndex.value)
        hide(4, on = false)
        assertEquals((0..11).toList() - 1, rows())
        hide(1, on = false)
        assertEquals((0..11).toList(), rows())
        assertEquals(3, state.songIndex.value)
    }

    @Test
    fun aSongShownAgainComesBackHoweverTheListWasStarted() {
        val all = (0..11).toList()
        val starts = mapOf<String, () -> Unit>(
            "a page" to { start(3) },
            "car, widget" to { play(state.startOrdered(songs, playlist).let { state.queue.value }, 2) },
            "a restart" to {
                state.restoreQueue(songs, playlist, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
                play(songs, 3)
                shadowOf(Looper.getMainLooper()).idle()
            },
        )
        for ((name, begin) in starts) {
            hide(4, 1)
            begin()
            assertEquals(name, all - listOf(1, 4), rows())
            assertEquals(name, 3, playing())
            hide(1, on = false)
            assertEquals(name, all - 4, rows())
            hide(4, on = false)
            assertEquals(name, all, rows())
            assertEquals(name, 3, playing())
            assertEquals(name, 3, state.songIndex.value)
        }
    }

    @Test
    fun aSongShownAgainWhileShuffleIsOnIsStillToCome() {
        LocalShuffle.set("shuffle")
        hide(1, 4)
        play(state.startShuffled(songs, playlist).let { state.queue.value }, 0)
        val before = rows()
        hide(4, on = false)
        assertTrue(rows().indexOf(4) > state.songIndex.value)
        assertEquals("the others keep their order", before, rows() - 4)
        LocalShuffle.set("off")
        assertEquals((0..11).toList() - 1, rows())
        hide(1, on = false)
        assertEquals((0..11).toList(), rows())
    }

    /** A list with the same song twice gets both back, and nothing that was moved goes home. */
    @Test
    fun onlyTheSongShownAgainMoves() {
        val twice = songs.take(6) + songs[2] + songs.drop(6)
        hide(2)
        start(0, shown = twice)
        assertEquals((0..11).toList() - 2, rows())
        assertTrue(PlaybackQueue.enqueue(state, songs(1, first = 40).single()))
        assertEquals(40, rows()[1])
        hide(2, on = false)
        assertEquals(listOf(0, 40, 1, 2, 3, 4, 5, 2, 6, 7, 8, 9, 10, 11), rows())
        assertEquals(0, playing())
    }

    @Test
    fun aPausedSongShownAgainIsThereOnce() {
        start(3)
        state.updatePlayingState(false)
        hide(3)
        hide(3, on = false)
        assertEquals((0..11).toList(), rows())
        play(state.queue.value, 4)
        assertEquals((0..11).toList(), rows())
    }

    @Test
    fun aPausedSongThatIsHiddenStaysUntilTheListenerGoesOn() {
        start(3)
        state.updatePlayingState(false)
        hide(3)
        assertEquals(3, playing())
        assertTrue(3 in rows())
        play(state.queue.value, 4)
        assertEquals(4, playing())
        assertEquals((0..11).toList() - 3, rows())
    }

    @Test
    fun songsAddedByHandPlayAlsoWhenTheyAreHiddenInTheList() {
        hide(5)
        start(0)
        assertTrue(PlaybackQueue.enqueue(state, songs[5]))
        val next = state.queue.value[1]
        assertEquals(5, next.id - 8000)
        state.updateSongState("", next.title, next.singer, true, next.id, 1, "")
        assertEquals(5, playing())
        hide(6)
        assertEquals("the list goes on without the other one", listOf(1, 2, 3, 4, 7), PlaybackQueue.list(state).map { it.id - 8000 }.drop(1).take(5))
    }

    @Test
    fun rowsThatLoadLaterComeWithoutTheirHiddenSongs() {
        hide(2, 8)
        start(0, shown = songs.take(6))
        assertEquals(listOf(0, 1, 3, 4, 5), rows())
        assertTrue(state.followLoadedList(songs, playlist))
        assertEquals((0..11).toList() - listOf(2, 8), rows())
        assertFalse("the same rows again change nothing", state.followLoadedList(songs, playlist))
    }

    @Test
    fun playAgainOnTheListThatPlaysKeepsItsPlace() {
        hide(1)
        LocalShuffle.set("shuffle")
        start(0)
        val order = rows()
        state.continueList(songs, playlist)
        assertEquals(order, rows())
    }

    @Test
    fun aSavedSessionLosesSongsThatWereHiddenMeanwhile() {
        hide(4)
        state.restoreQueue(songs, playlist, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        play(songs, 2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals((0..11).toList() - 4, rows())
        assertEquals(2, playing())
    }

    @Test
    fun choicesReadAfterTheStartCount() {
        assumeFalse("the TV app does not read them", BuildConfig.IS_TV)
        hide(4)
        runBlocking { ChoiceStore.reset() }
        start(2)
        assertEquals((0..11).toList(), rows())
        ChoiceStore.open(context)
        state.checkHidden()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals((0..11).toList() - 4, rows())
    }

    @Test
    fun anotherDevicesRowIsFoundInTheListWithoutHiddenSongs() {
        val plays = songs.filterIndexed { i, _ -> i != 1 && i != 4 }
        val remote = RemoteList(plays, playlist, songs)
        assertEquals(0, remote.rowOf(0))
        assertEquals("the row after the hidden one", 1, remote.rowOf(1))
        assertEquals(2, remote.rowOf(3))
        assertEquals(9, remote.rowOf(11))
        assertEquals(-1, remote.rowOf(-1))
        assertEquals(3, RemoteList(songs, playlist).rowOf(3))
    }

    @Test
    fun onlyRecommendationsLeaveHome() {
        val card = HomeItem.Album("One", "", "", "", "4LH4d3cOWNNsVw41Gqt2kv")
        val rest = HomeItem.Playlist("Two", "", "", "37i9dQZF1DXcBWIGoYBM5M")
        val sections = listOf(HomeSection("Recently played", listOf(card, rest)), HomeSection("For today", listOf(card, rest), true), HomeSection("New", listOf(card), true))
        val now = withoutUnwanted(sections, setOf("spotify:album:4LH4d3cOWNNsVw41Gqt2kv"))
        assertEquals(listOf(listOf(card, rest), listOf(rest)), now.map { it.items })
        assertTrue(sections === withoutUnwanted(sections, emptySet()))
    }
}
