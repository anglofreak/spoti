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
package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.QueueDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Playing a song a chosen number of times, and the repeat mode that comes back afterwards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RepeatTimesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val songs = List(3) { song(it + 1) }

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state.setTrackRepeat(TrackRepeat.OFF)
        state.updateQueue(songs)
        play(0)
    }

    @Test
    fun theSongPlaysAgainAsOftenAsChosenAndTheQueueGoesOn() {
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(2)
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
        assertTrue("nothing blends or loads ahead", state.repeat.value)
        assertTrue(state.consumeTrackReplay())
        assertEquals(1, state.replaysLeft.value)
        assertTrue(state.repeat.value)
        assertTrue(state.consumeTrackReplay())
        assertEquals("the last play begins", 0, state.replaysLeft.value)
        assertFalse("the next song may blend into it", state.repeat.value)
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
        assertFalse(state.consumeTrackReplay())
    }

    @Test
    fun aModeThatRepeatsTheSongComesBackWithTheNextOne() {
        for (before in listOf(TrackRepeat.ON, TrackRepeat.ONCE)) {
            play(0)
            state.setTrackRepeat(before)
            state.repeatTimes(2)
            assertTrue(state.consumeTrackReplay())
            assertTrue(state.consumeTrackReplay())
            assertFalse("the queue goes on", state.consumeTrackReplay())
            play(1)
            assertEquals(before, state.trackRepeat.value)
        }
    }

    @Test
    fun skippingEndsIt() {
        state.repeatTimes(5)
        play(1)
        assertEquals(0, state.replaysLeft.value)
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        assertFalse(state.consumeTrackReplay())
    }

    @Test
    fun anotherListEndsIt() {
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(5)
        state.startOrdered(songs.reversed())
        assertEquals(0, state.replaysLeft.value)
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
    }

    @Test
    fun theSameSongAnnouncedAgainKeepsTheCount() {
        state.repeatTimes(3)
        play(0)
        assertEquals(3, state.replaysLeft.value)
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
    }

    @Test
    fun aTapEndsItAndOtherTapsStepAsBefore() {
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(3)
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
        assertEquals(0, state.replaysLeft.value)
        val steps = List(4) { state.cycleTrackRepeat(); state.trackRepeat.value }
        assertEquals(listOf(TrackRepeat.ON, TrackRepeat.ONCE, TrackRepeat.OFF, TrackRepeat.LIST), steps)
    }

    @Test
    fun aModeSetElsewhereEndsTheCountAndStays() {
        state.repeatTimes(3)
        state.setTrackRepeat(TrackRepeat.ON)
        assertEquals("a car, a widget or another device asked for it", TrackRepeat.ON, state.trackRepeat.value)
        assertEquals(0, state.replaysLeft.value)
        state.repeatTimes(3)
        state.adoptRemoteTrackRepeat(TrackRepeat.ON)
        assertEquals(0, state.replaysLeft.value)
    }

    @Test
    fun anotherNumberKeepsTheModeBefore() {
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(3)
        state.repeatTimes(10)
        assertEquals(10, state.replaysLeft.value)
        state.cycleTrackRepeat()
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
    }

    /** Otherwise a song would repeat without end after the app was closed while it was counted. */
    @Test
    fun theSavedSessionAndOtherDevicesGetTheModeBefore() {
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(3)
        assertEquals(TrackRepeat.LIST, state.keptRepeat)
        state.restoreQueue(songs, null, false, state.keptRepeat, details = QueueDetails())
        assertEquals(TrackRepeat.LIST, state.trackRepeat.value)
        assertEquals(0, state.replaysLeft.value)
    }

    /** The player of an episode has no button for the repeat mode, so what is set for songs must not play it again. */
    @Test
    fun theRepeatModeOfMusicLeavesEpisodesAlone() {
        val episodes = List(2) { song(it + 1).copy(url = "episode:e${it + 1}") }
        state.updateQueue(episodes)
        play(0)
        for (mode in TrackRepeat.entries) {
            state.setTrackRepeat(mode)
            assertFalse("$mode", state.repeat.value)
            assertFalse("$mode", state.repeatList)
            assertFalse("$mode", state.consumeTrackReplay())
            assertEquals("the choice for songs stays", mode, state.trackRepeat.value)
        }
        state.repeatTimes(1)
        assertTrue("a chosen number counts for an episode too", state.repeat.value)
        assertTrue(state.consumeTrackReplay())
        state.setTrackRepeat(TrackRepeat.LIST)
        state.updateQueue(episodes + song(3))
        play(0)
        assertTrue("a playlist of songs and episodes starts again", state.repeatList)
    }

    @Test
    fun withoutACountTheModesWorkAsBefore() {
        state.setTrackRepeat(TrackRepeat.ONCE)
        assertTrue(state.consumeTrackReplay())
        assertEquals(TrackRepeat.OFF, state.trackRepeat.value)
        state.setTrackRepeat(TrackRepeat.ON)
        repeat(3) { assertTrue(state.consumeTrackReplay()) }
        play(1)
        assertEquals(TrackRepeat.ON, state.trackRepeat.value)
    }

    @Test
    fun aSingleSongQueueRestoresRepeatOneWhenTheCountFinishes() {
        state.updateQueue(listOf(songs[0]))
        play(0)
        state.setTrackRepeat(TrackRepeat.ON)
        state.repeatTimes(2)
        assertTrue(state.consumeTrackReplay())
        assertTrue(state.consumeTrackReplay())
        assertFalse("count finished: does not replay again", state.consumeTrackReplay())
        assertEquals("repeat mode before is back even without moving to another row", TrackRepeat.ON, state.trackRepeat.value)
        assertEquals(0, state.replaysLeft.value)
    }

    private fun play(row: Int) {
        val song = state.queue.value[row]
        state.updateSongState("", song.title, "Artist", true, song.id, row, "Album")
    }

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:${id.toString().padStart(22, '0')}",
        spotifyTrackId = id.toString().padStart(22, '0'),
        durationMs = 200_000,
    )
}
