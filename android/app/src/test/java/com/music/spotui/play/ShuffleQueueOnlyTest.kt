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
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.Tune
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests shuffling only the upcoming queue without changing shuffle mode or playing position. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuffleQueueOnlyTest {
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

    private fun songs(count: Int, first: Int = 1) = List(count) { n ->
        val i = first + n
        SongsModel(
            id = 8000 + i,
            title = "Track $i",
            album = "Album",
            singer = "Artist ${i % 19}",
            coverUri = "",
            url = "spotify:track:mixonce$i",
            durationMs = 180_000,
        )
    }

    private fun start(list: List<SongsModel>, index: Int) {
        state.replaceQueueByUser(list)
        val playing = list[index]
        state.updateSongState(playing.coverUri, playing.title, playing.singer, true, playing.id, index, "")
    }

    @Test
    fun mixesUpcomingOnlyAndKeepsShuffleOffAndPosition() {
        val list = songs(25)
        start(list, 3)
        val beforeIds = state.queue.value.map { it.id }

        assertTrue(PlaybackQueue.shuffleUpcoming(state))

        val afterIds = state.queue.value.map { it.id }
        assertEquals("off", LocalShuffle.wire())
        assertFalse(state.shuffle.value)
        assertEquals(3, state.songIndex.value)
        assertEquals(beforeIds.take(4), afterIds.take(4))
        assertEquals(beforeIds.drop(4).toSet(), afterIds.drop(4).toSet())
        assertNotEquals(beforeIds.drop(4), afterIds.drop(4))
    }

    @Test
    fun keepsShuffleOnWhenAlreadyEnabled() {
        val list = songs(25)
        start(list, 0)
        LocalShuffle.set("shuffle")
        val beforeIds = state.queue.value.map { it.id }

        assertTrue(PlaybackQueue.shuffleUpcoming(state))

        val afterIds = state.queue.value.map { it.id }
        assertEquals("shuffle", LocalShuffle.wire())
        assertTrue(state.shuffle.value)
        assertEquals(0, state.songIndex.value)
        assertEquals(beforeIds.first(), afterIds.first())
        assertEquals(beforeIds.drop(1).toSet(), afterIds.drop(1).toSet())
        assertNotEquals(beforeIds.drop(1), afterIds.drop(1))
    }

    @Test
    fun mixesManualAndContextSectionsSeparately() {
        val list = songs(15, first = 1)
        start(list, 2)
        val manual = songs(6, first = 100)
        manual.forEach { PlaybackQueue.enqueue(state, it) }

        val beforeQueue = state.queue.value.map { it.id }
        assertTrue(PlaybackQueue.shuffleUpcoming(state))

        val pendingAfter = PlaybackQueue.snapshot(state).pending.map { it.song.id }
        val afterQueue = state.queue.value.map { it.id }
        // Playing song and earlier rows stay in place.
        assertEquals(2, state.songIndex.value)
        assertEquals(beforeQueue.take(3), afterQueue.take(3))
        // Hand-added rows stay right after playing song, mixed among themselves.
        assertEquals(manual.map { it.id }.toSet(), pendingAfter.toSet())
        assertNotEquals(manual.map { it.id }, pendingAfter)
        assertEquals(pendingAfter, afterQueue.subList(3, 3 + manual.size))
        // Upcoming context rows stay after hand-added rows, mixed among themselves.
        val beforeContext = list.drop(3).map { it.id }
        val afterContext = afterQueue.drop(3 + manual.size)
        assertEquals(beforeContext.toSet(), afterContext.toSet())
        assertNotEquals(beforeContext, afterContext)
    }

    @Test
    fun respectsShuffleRulesRecentSongsAtEnd() {
        Tune.prefs(context).edit().putInt(ShuffleRules.KEY_RECENT, 50).commit()
        val list = songs(12)
        // Mark songs 1..5 (upcoming indices 1..5) as recently played.
        list.subList(1, 6).forEach { song ->
            PlayHistory.record(
                PlayHistory.Entry().apply {
                    ts = System.currentTimeMillis()
                    sid = "mixonce${song.id}"
                    id = song.id
                    durMs = 180_000L
                    playedMs = 170_000L
                    title = song.title
                    artist = song.singer
                    album = song.album
                },
            )
        }
        start(list, 0)

        assertTrue(PlaybackQueue.shuffleUpcoming(state))

        val upcomingIds = state.queue.value.drop(1).map { it.id }
        val recentIds = list.subList(1, 6).map { it.id }.toSet()
        // All non-recent upcoming songs come before all recent ones.
        assertTrue(upcomingIds.take(6).none { it in recentIds })
        assertTrue(upcomingIds.drop(6).all { it in recentIds })
    }

    @Test
    fun returnsFalseWhenFewerThanTwoUpcomingSongs() {
        val list = songs(2)
        start(list, 0) // only 1 upcoming
        assertFalse(PlaybackQueue.shuffleUpcoming(state))
        assertEquals(list.map { it.id }, state.queue.value.map { it.id })
    }

    @Test
    fun keepsEverySongAlsoWhenShufflePlaysEachOnce() {
        Tune.prefs(context).edit().putBoolean(ShuffleRules.KEY_ONCE, true).commit()
        val list = songs(8) + songs(8)
        start(list, 0)
        val added = songs(3, first = 200) + songs(3, first = 200)
        added.forEach { PlaybackQueue.enqueue(state, it) }

        assertTrue(PlaybackQueue.shuffleUpcoming(state))

        assertEquals(added.map { it.id }.sorted(), PlaybackQueue.snapshot(state).pending.map { it.song.id }.sorted())
        assertEquals((list + added).map { it.id }.sorted(), state.queue.value.map { it.id }.sorted())
    }

    @Test
    fun twoSongsChangePlacesAndTheListCanStillBeUnshuffled() {
        val list = songs(3)
        start(list, 0)
        assertTrue(PlaybackQueue.shuffleUpcoming(state))
        assertEquals(listOf(8001, 8003, 8002), state.queue.value.map { it.id })

        val long = songs(30, first = 100)
        start(long, 0)
        LocalShuffle.set("shuffle")
        assertTrue(PlaybackQueue.shuffleUpcoming(state))
        LocalShuffle.set("off")
        assertEquals(long.map { it.id }, state.queue.value.map { it.id })
    }
}
