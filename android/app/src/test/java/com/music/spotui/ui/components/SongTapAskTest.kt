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

package com.music.spotui.ui.components

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.PlaybackQueue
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

/** Tests Ask when tapping a song: off by default, exclusions, and Play now / Play next / Add to queue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongTapAskTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongTapAsk.resetForTest(context)
        state = CurrentSongState()
        SongPlayer.bindState(state)
    }

    @After
    fun tearDown() {
        SongTapAsk.resetForTest(context)
        SongPlayer.unbindState(state)
    }

    private fun song(id: Int, url: String = "spotify:track:tapask$id") = SongsModel(
        id = id,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = url,
        durationMs = 180_000,
    )

    private fun startPlaying(vararg songs: SongsModel) {
        val list = songs.toList()
        state.replaceQueueByUser(list)
        val first = list.first()
        state.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
    }

    @Test
    fun offByDefaultPlaysAtOnceWithoutOpeningSheet() {
        assertFalse(SongTapAsk.enabled(context))
        startPlaying(song(1), song(2))
        var played = false
        SongTapAsk.handle(song(3)) { played = true }
        assertTrue(played)
        assertNull(SongTapAsk.pending)
    }

    @Test
    fun whenOnAsksAndExecutesPlayNowPlayNextAndAddToQueue() {
        SongTapAsk.setEnabled(context, true)
        startPlaying(song(1), song(2))

        // Play now
        var played = false
        SongTapAsk.handle(song(10)) { played = true }
        assertFalse(played)
        assertNotNull(SongTapAsk.pending)
        SongTapAsk.choosePlayNow()
        assertTrue(played)
        assertNull(SongTapAsk.pending)

        // Play next
        SongTapAsk.handle(song(11)) { played = false }
        SongTapAsk.choosePlayNext()
        assertEquals(listOf(11), PlaybackQueue.snapshot(state).pending.map { it.song.id })

        // Add to queue
        SongTapAsk.handle(song(12)) { played = false }
        SongTapAsk.chooseAddToQueue()
        assertEquals(listOf(11, 12), PlaybackQueue.snapshot(state).pending.map { it.song.id })
    }

    @Test
    fun skipsPromptForPlayingSongEmptyQueueEpisodesAndRadio() {
        SongTapAsk.setEnabled(context, true)

        // Empty queue plays immediately.
        var count = 0
        SongTapAsk.handle(song(1)) { count++ }
        assertEquals(1, count)
        assertNull(SongTapAsk.pending)

        startPlaying(song(1), song(2))

        // Tapping the currently playing song plays/toggles immediately.
        SongTapAsk.handle(song(1)) { count++ }
        assertEquals(2, count)
        assertNull(SongTapAsk.pending)

        // Tapping a podcast episode plays immediately.
        SongTapAsk.handle(song(50, url = "episode:abc123")) { count++ }
        assertEquals(3, count)
        assertNull(SongTapAsk.pending)

        // Tapping a radio station plays immediately.
        SongTapAsk.handle(song(51, url = "radio:ext/st1")) { count++ }
        assertEquals(4, count)
        assertNull(SongTapAsk.pending)
    }
}
