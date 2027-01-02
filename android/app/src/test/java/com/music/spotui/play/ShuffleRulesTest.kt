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
import com.music.spotui.stream.Tune
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The two rules for a new shuffle: each song once, and the songs played last at the end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuffleRulesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val history = File(context.filesDir, "nbplay/history.tsv")

    @Before
    @After
    fun clean() {
        Tune.prefs(context).edit().clear().commit()
        history.delete()
        PlayHistory.resetForTest()
        LocalShuffle.set("off")
    }

    private fun song(id: Int, title: String = "Song $id", artist: String = "Artist $id", ms: Int = 200_000) = SongsModel(
        id = id, title = title, album = "Album", singer = artist, coverUri = "", url = "spotify:track:rules$id", durationMs = ms,
    )

    private fun played(vararg ids: Int) = ids.forEach { n ->
        PlayHistory.record(
            PlayHistory.Entry().apply {
                ts = System.currentTimeMillis()
                sid = "rules$n"
                id = n
                durMs = 200_000L
                playedMs = 190_000L
                title = "Song $n"
                artist = "Artist $n"
                album = "Album"
            },
        )
    }

    private fun rules(once: Boolean = false, recent: Int = 0) = Tune.prefs(context).edit()
        .putBoolean(ShuffleRules.KEY_ONCE, once).putInt(ShuffleRules.KEY_RECENT, recent).commit()

    @Test
    fun withoutRulesEveryRowOfTheListPlays() {
        val list = listOf(song(1), song(2), song(1), song(3))
        assertSame(list, ShuffleRules.current().once(list, null))
        played(1, 2)
        assertTrue(ShuffleRules.current().recent(list).isEmpty())
        assertEquals(listOf(1, 1, 2, 3), LocalShuffle.order(list).map { it.id }.sorted())
    }

    @Test
    fun aSongPlaysOnceAlsoWhenItIsOnTwoReleases() {
        rules(once = true)
        val list = listOf(
            song(1, "Halo", "Beyoncé"),
            song(2),
            song(1, "Halo", "Beyoncé"),
            // The same recording on a compilation, and a longer version of the song.
            song(3, " halo", "Beyoncé, Someone", ms = 201_500),
            song(4, "Halo", "Beyoncé", ms = 260_000),
            song(5, "Halo", "Another Artist"),
        )
        assertEquals(listOf(1, 2, 4, 5), ShuffleRules.current().once(list, null).map { it.id })
        assertEquals(listOf(1, 2, 4, 5), LocalShuffle.order(list).map { it.id }.sorted())
    }

    @Test
    fun theSongThatPlaysFirstStaysRatherThanItsCopy() {
        rules(once = true)
        val list = listOf(song(1, "Halo", "Beyoncé"), song(2), song(3, "Halo", "Beyoncé"))
        assertEquals(listOf(2, 3), ShuffleRules.current().once(list, list[2]).map { it.id })
        assertEquals(listOf(3, 2), LocalShuffle.mixed(list, 3).map { it.id })
    }

    @Test
    fun songsPlayedLastGoToTheEnd() {
        rules(recent = 50)
        played(3, 7, 9)
        val list = List(12) { song(it) } + song(40, "Song 7", "Artist 7")
        repeat(5) {
            val order = LocalShuffle.order(list).map { it.id }
            assertEquals("nothing is left out", list.map { it.id }.sorted(), order.sorted())
            assertEquals("also another release of a song that was played", setOf(3, 7, 9, 40), order.takeLast(4).toSet())
        }
        assertEquals("the song that was picked plays first", 7, LocalShuffle.mixed(list, 7).first().id)
    }

    @Test
    fun onlyAsManySongsCountAsWereChosen() {
        rules(recent = 50)
        played(*IntArray(60) { it })
        // Each song counts once, however often it was played.
        played(59, 59, 59)
        assertEquals((10..59).toSet(), ShuffleRules.current().recent(List(80) { song(it) }).map { it.id }.toSet())
    }

    @Test
    fun switchingShuffleOffBringsBackTheWholeList() = withState { state ->
        rules(once = true)
        val list = List(20) { song(it) } + song(5) + song(6) + song(40, "Song 7", "Artist 7")
        start(state, list, 2)
        assertEquals((0..19).toList(), state.queue.value.map { it.id }.sorted())
        assertNotEquals((0..19).toList(), state.queue.value.map { it.id })
        LocalShuffle.set("off")
        assertEquals(list.map { it.id }, state.queue.value.map { it.id })
    }

    @Test
    fun rowsThatLoadLaterAddNoCopies() = withState { state ->
        rules(once = true)
        val full = List(30) { song(it) } + song(40, "Song 7", "Artist 7") + song(3)
        // The list starts from the copy, before the rest of it is there.
        val part = listOf(song(40, "Song 7", "Artist 7")) + List(10) { song(it) }
        start(state, part, 0)
        val before = state.queue.value.map { it.id }
        assertEquals((0..9).toSet() - 7 + 40, before.toSet())
        assertTrue(state.followLoadedList(full))
        val ids = state.queue.value.map { it.id }
        assertEquals((0..29).toSet() - 7 + 40, ids.toSet())
        assertEquals("each song once", ids.toSet().size, ids.size)
        assertEquals("the song that plays stays", 40, state.songId.value)
    }

    @Test
    fun aRuleChosenMeanwhileWaitsForTheNextShuffle() = withState { state ->
        val list = List(12) { song(it) } + song(3)
        start(state, list, 0)
        rules(once = true)
        assertEquals(13, state.queue.value.size)
        LocalShuffle.reshuffle()
        assertEquals(12, state.queue.value.size)
        rules(once = false)
        LocalShuffle.reshuffle()
        assertEquals("the copy is back", 13, state.queue.value.size)
    }

    /** Starts [list] shuffled from its row [index], as a list screen does. */
    private fun start(state: CurrentSongState, list: List<SongsModel>, index: Int) {
        LocalShuffle.set("shuffle")
        state.replaceQueueByUser(list)
        val song = list[index]
        state.updateSongState("", song.title, song.singer, true, song.id, index, "")
    }

    private fun withState(block: (CurrentSongState) -> Unit) {
        // The session writer saves through MyApplication.instance; the test context stands behind it.
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        val state = CurrentSongState()
        SongPlayer.bindState(state)
        try {
            block(state)
        } finally {
            SongPlayer.unbindState(state)
        }
    }
}
