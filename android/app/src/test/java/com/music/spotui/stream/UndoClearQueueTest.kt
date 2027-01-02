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
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LocalShuffle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests clearing the hand-added queue and restoring it with Undo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UndoClearQueueTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        LocalShuffle.set("off")
        SongPlayer.unbindState(state)
    }

    private fun song(id: Int) = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:undoclear$id",
        durationMs = 180_000,
    )

    private fun start(list: List<SongsModel>, index: Int) {
        state.replaceQueueByUser(list)
        val playing = list[index]
        state.updateSongState(playing.coverUri, playing.title, playing.singer, true, playing.id, index, "")
    }

    @Test
    fun undoRestoresClearedSongsInExactOrder() {
        val base = (1..4).map(::song)
        start(base, 0)
        val added = listOf(song(10), song(11), song(10))
        added.forEach { PlaybackQueue.enqueue(state, it) }
        assertEquals(listOf(1, 10, 11, 10, 2, 3, 4), state.queue.value.map { it.id })

        val cleared = PlaybackQueue.clearManualForUndo(state)
        assertNotNull(cleared)
        assertEquals(3, cleared!!.count())
        assertEquals(listOf(1, 2, 3, 4), state.queue.value.map { it.id })
        assertTrue(PlaybackQueue.snapshot(state).pending.isEmpty())

        assertTrue(PlaybackQueue.restoreManual(cleared))
        assertEquals(listOf(1, 10, 11, 10, 2, 3, 4), state.queue.value.map { it.id })
        assertEquals(listOf(10, 11, 10), PlaybackQueue.snapshot(state).pending.map { it.song.id })
        // A second undo does nothing.
        assertFalse(PlaybackQueue.restoreManual(cleared))
    }

    @Test
    fun undoWorksWhenPlayingSongChangedMeanwhile() {
        val base = (1..5).map(::song)
        start(base, 0)
        PlaybackQueue.enqueue(state, song(20))
        PlaybackQueue.enqueue(state, song(21))

        val cleared = PlaybackQueue.clearManualForUndo(state)!!
        assertEquals(listOf(1, 2, 3, 4, 5), state.queue.value.map { it.id })

        // Playback moves on to song 3 before Undo is tapped.
        val next = base[2]
        state.updateSongState(next.coverUri, next.title, next.singer, true, next.id, 2, "")

        assertTrue(PlaybackQueue.restoreManual(cleared))
        assertEquals(listOf(1, 2, 3, 20, 21, 4, 5), state.queue.value.map { it.id })
        assertEquals(2, state.songIndex.value)
        assertEquals(listOf(20, 21), PlaybackQueue.snapshot(state).pending.map { it.song.id })
    }

    @Test
    fun undoKeepsNewlyAddedSongsBehindRestoredOnes() {
        val base = (1..3).map(::song)
        start(base, 0)
        PlaybackQueue.enqueue(state, song(30))
        PlaybackQueue.enqueue(state, song(31))

        val cleared = PlaybackQueue.clearManualForUndo(state)!!
        PlaybackQueue.enqueue(state, song(32))

        assertTrue(PlaybackQueue.restoreManual(cleared))
        assertEquals(listOf(1, 30, 31, 32, 2, 3), state.queue.value.map { it.id })
        assertEquals(listOf(30, 31, 32), PlaybackQueue.snapshot(state).pending.map { it.song.id })
    }

    @Test
    fun undoWorksWhileHandAddedSongIsPlaying() {
        val base = (1..3).map(::song)
        start(base, 0)
        PlaybackQueue.enqueue(state, song(40))
        PlaybackQueue.enqueue(state, song(41))
        PlaybackQueue.enqueue(state, song(42))

        // Start playing the first hand-added song (40).
        state.updateSongState("", "Song 40", "Artist", true, 40, 1, "")
        assertEquals(listOf(41, 42), PlaybackQueue.snapshot(state).pending.map { it.song.id })

        val cleared = PlaybackQueue.clearManualForUndo(state)!!
        assertEquals(listOf(1, 40, 2, 3), state.queue.value.map { it.id })
        assertTrue(PlaybackQueue.snapshot(state).pending.isEmpty())

        assertTrue(PlaybackQueue.restoreManual(cleared))
        assertEquals(listOf(1, 40, 41, 42, 2, 3), state.queue.value.map { it.id })
        assertEquals(1, state.songIndex.value)
        assertEquals(listOf(41, 42), PlaybackQueue.snapshot(state).pending.map { it.song.id })
    }

    @Test
    fun clearWithNothingWaitingReturnsNull() {
        start((1..3).map(::song), 0)
        assertNull(PlaybackQueue.clearManualForUndo(state))
    }
}
