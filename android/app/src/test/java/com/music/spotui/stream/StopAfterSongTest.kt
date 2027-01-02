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
package com.music.spotui.stream

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.TrackRepeat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The sleep timer for a song that waits in the queue ("Stop after this song"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StopAfterSongTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val songs = List(5) { song(it + 1) }

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SleepTimer.off(context)
        state.setTrackRepeat(TrackRepeat.OFF)
        state.updateQueue(songs)
        play(0)
    }

    @After
    fun tearDown() = SleepTimer.off(context)

    @Test
    fun theTimerWaitsForTheChosenSongAndThenBelongsToIt() {
        choose(songs[2])
        assertEquals(SleepTimer.END_OF_SONG, SleepTimer.mode())
        assertEquals("Song 3", SleepTimer.titleAhead())
        assertEquals("the end is not known yet, so nothing fades", -1L, SleepTimer.remainingMs())
        assertTrue(SleepTimer.isAfterSong(state, songs[2]))
        assertFalse(SleepTimer.isAfterSong(state, songs[0]))
        play(1)
        assertEquals("Song 3", SleepTimer.titleAhead())
        play(2)
        assertNull("the chosen song plays", SleepTimer.titleAhead())
        assertEquals(SleepTimer.END_OF_SONG, SleepTimer.mode())
        assertTrue(SleepTimer.isAfterSong(state, songs[2]))
    }

    @Test
    fun theCurrentSongIsTheEndOfThisSong() {
        choose(songs[0])
        assertEquals(SleepTimer.END_OF_SONG, SleepTimer.mode())
        assertNull(SleepTimer.titleAhead())
        assertTrue(SleepTimer.isAfterSong(state, songs[0]))
    }

    @Test
    fun onlyTheChosenSongKeepsFromBlendingIntoTheNext() {
        choose(songs[1])
        assertEquals("the songs before it blend as ever", 12_000, SoundFx.fade(context, 12_000, state))
        state.updateSongState("", "Song 2", "Artist", true, 2, 1, "Album")
        assertEquals(0, SoundFx.fade(context, 12_000, state))
    }

    @Test
    fun aSongThatLeavesTheQueueTakesTheChoiceWithIt() {
        choose(songs[2])
        state.updateQueue(songs - songs[2])
        Tune.tick(context, state)
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
    }

    @Test
    fun anotherListEndsTheChoice() {
        choose(songs[2])
        state.updateQueue(List(3) { song(it + 20) })
        state.updateSongState("", "Song 20", "Artist", true, 20, 0, "Album")
        Tune.tick(context, state)
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
    }

    @Test
    fun theChoiceFollowsTheSongWhenRowsMoveOrGetTheirCover() {
        choose(songs[2])
        state.updateQueue(listOf(songs[0], songs[2], songs[1], songs[3]))
        Tune.tick(context, state)
        assertTrue(SleepTimer.isAfterSong(state, songs[2]))
        state.updateQueue(state.queue.value.map { it.copy(coverUri = "https://i.scdn.co/image/a") })
        Tune.tick(context, state)
        assertTrue(SleepTimer.isAfterSong(state, songs[2]))
        assertEquals("Song 3", SleepTimer.titleAhead())
    }

    @Test
    fun oneOfTwoRowsWithTheSameSongIsTheChosenOne() {
        val again = songs[1].copy()
        val queue = listOf(songs[0], songs[1], songs[2], again)
        state.updateQueue(queue)
        choose(again)
        assertFalse(SleepTimer.isAfterSong(state, songs[1]))
        play(1)
        assertEquals("the first of them plays, the second is meant", "Song 2", SleepTimer.titleAhead())
        assertEquals("the first copy still blends into the next song", 12_000, SoundFx.fade(context, 12_000, state))
        state.updateQueue(queue.dropLast(1) + songs[3])
        Tune.tick(context, state)
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
    }

    @Test
    fun skippingManuallyPastTheChosenSongNearTheEndDoesNotPauseTheNewSong() {
        choose(songs[1])
        // Simulate Song 0 having been near its end right before the listener tapped Song 3.
        val endField = Tune::class.java.getDeclaredField("songEnd").apply { isAccessible = true }
        val songEnd = endField.get(null) as SleepTimer.SongEnd
        songEnd.seen(5_000L, true, android.os.SystemClock.elapsedRealtime())
        var paused = 0
        com.music.spotui.di.SongPlayer.appCtx = context
        com.music.spotui.di.SongPlayer.setOnNativePlayingChanged { if (!it) paused++ }
        try {
            play(3)
        } finally {
            com.music.spotui.di.SongPlayer.setOnNativePlayingChanged(null)
            com.music.spotui.di.SongPlayer.appCtx = null
        }
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
        assertEquals("tapped song is not paused by finishSleep", 0, paused)
    }

    @Test
    fun consumeSongStopClearsTimerAndRestoresVolumeAtRealEnd() {
        choose(songs[0])
        SoundFx.master = 0.25
        assertTrue(Tune.consumeSongStop(state))
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
        assertEquals(1.0, SoundFx.master, 0.0)
        assertFalse("consumed only once", Tune.consumeSongStop(state))
    }

    @Test
    fun consumeSkippedAheadCatchesUnavailableChosenSongEvenWithRepeatListOn() {
        state.setTrackRepeat(TrackRepeat.LIST)
        choose(songs[2])
        assertFalse("normal step before chosen song", Tune.consumeSkippedAhead(state, 0, 1))
        assertEquals(SleepTimer.END_OF_SONG, SleepTimer.mode())
        assertTrue("automatic advance skipped over row 2", Tune.consumeSkippedAhead(state, 1, 3))
        assertEquals(SleepTimer.OFF, SleepTimer.mode())

        // Wrapped around when last row is chosen and unplayable.
        play(3)
        choose(songs[4])
        assertTrue("wrapped past row 4 back to row 0", Tune.consumeSkippedAhead(state, 3, 0))
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
    }

    @Test
    fun sleepRemainingWaitsWhileRepeatNHasReplaysLeft() {
        choose(songs[0])
        state.repeatTimes(2)
        // While Repeat N has remaining plays, the end of this play is not the final stop yet.
        assertEquals(-1L, SleepTimer.remainingMs())
        state.endRepeatCount()
    }

    @Test
    fun completeCurrentStopsAfterChosenSongAndCuesNextSongPausedEvenWithRepeatOne() {
        val service = com.music.spotui.ui.notification.PlaybackService().apply {
            android.content.ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(this, context)
            currentSongState = state
        }
        val complete = service.javaClass.getDeclaredMethod(
            "completeCurrent", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            String::class.java, String::class.java,
        ).apply { isAccessible = true }
        val cueField = com.music.spotui.di.SongPlayer::class.java.getDeclaredField("listEndCue").apply { isAccessible = true }
        com.music.spotui.di.SongPlayer.appCtx = context
        try {
            // Normal song with Repeat ONE on: stops after this song and cues Song 2 paused.
            state.setTrackRepeat(TrackRepeat.ON)
            choose(songs[0])
            complete.invoke(service, songs[0].id, false, "", "")
            assertEquals(SleepTimer.OFF, SleepTimer.mode())
            assertEquals("next song is selected", songs[1].id, state.songId.value)
            assertEquals(1, state.songIndex.value)
            assertFalse("playback is paused", state.playingState.value)
            assertEquals("Play will start the next song", songs[1].url, cueField.get(null))

            // Last song with Repeat LIST on: stops after this song and cues row 0 paused.
            state.setTrackRepeat(TrackRepeat.LIST)
            play(songs.lastIndex)
            choose(songs.last())
            complete.invoke(service, songs.last().id, false, "", "")
            assertEquals(SleepTimer.OFF, SleepTimer.mode())
            assertEquals("wraps to first song paused", songs[0].id, state.songId.value)
            assertEquals(0, state.songIndex.value)
            assertFalse(state.playingState.value)
            assertEquals(songs[0].url, cueField.get(null))
        } finally {
            cueField.set(null, null)
            com.music.spotui.di.SongPlayer.appCtx = null
        }
    }

    @Test
    fun goingPastTheSongEndsTheChoiceUnlessTheListRepeats() {
        choose(songs[1])
        play(3)
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
        play(0)
        choose(songs[1])
        state.setTrackRepeat(TrackRepeat.LIST)
        play(3)
        assertEquals("the list comes round to it", "Song 2", SleepTimer.titleAhead())
        state.setTrackRepeat(TrackRepeat.OFF)
    }

    @Test
    fun songsThatPlayedAndSongsFromElsewhereCannotBeChosen() {
        play(2)
        assertEquals(-1, SleepTimer.rowAhead(state, songs[0]))
        assertEquals(-1, SleepTimer.rowAhead(state, song(99)))
        choose(songs[0])
        assertEquals(SleepTimer.OFF, SleepTimer.mode())
        assertEquals(2, SleepTimer.rowAhead(state, songs[2]))
    }

    @Test
    fun aTimerInMinutesReplacesTheChoiceAndTheOtherWayRound() {
        choose(songs[2])
        SleepTimer.start(context, 10)
        assertNull(SleepTimer.titleAhead())
        assertEquals(SleepTimer.MINUTES, SleepTimer.mode())
        choose(songs[2])
        assertEquals("Song 3", SleepTimer.titleAhead())
        SleepTimer.off(context)
        assertNull(SleepTimer.titleAhead())
        assertEquals("without a timer nothing looks at the song again", -1L, Tune.nextTickDelayMs(context, state, true))
    }

    private fun choose(song: SongsModel) = SleepTimer.afterSong(context, state, song)

    /** Song [row] of the queue plays now, and the timer looks at it. */
    private fun play(row: Int) {
        val song = state.queue.value[row]
        state.updateSongState("", song.title, "Artist", true, song.id, row, "Album")
        Tune.tick(context, state)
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
