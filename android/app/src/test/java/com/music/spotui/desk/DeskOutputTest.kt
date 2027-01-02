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

package com.music.spotui.desk

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvRemoteState
import com.music.spotui.tvsync.asOutput
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The phone shows what a linked computer plays, at the place where the computer is, at any speed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeskOutputTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val computer = LinkedDesk("pair", "desk", "Desk", "", linkedAtMs = 1L).asOutput()
    private val a = song("4uLU6hMCjMI75M1A2tKUQC", "A")
    private val b = song("7GhIk7Il098yCjg4BQjzvb", "B")
    private val c = song("1301WleyT98MSxVHPZCA6M", "C")
    private val state = CurrentSongState()

    private fun song(id: String, title: String) =
        DeskRows.song(JSONObject().put("spotifyTrackId", id).put("title", title).put("singer", "Singer").put("durationMs", 200_000))!!

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        SongPlayer.currentRequest = ""
        SongPlayer.bindState(state)
    }

    @After
    fun tearDown() {
        TvCast.leaveComputer("pair")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        SongPlayer::class.java.getDeclaredField("boundState").apply { isAccessible = true }.set(null, null)
        SongPlayer.appCtx = null
    }

    private fun told(song: SongsModel, queue: List<SongsModel> = emptyList(), change: JSONObject.() -> Unit = {}): TvRemoteState = TvRemoteState.fromJson(
        JSONObject().put("title", song.title).put("artist", song.singer).put("spotifyTrackId", song.spotifyTrackId).put("durationMs", song.durationMs)
            .put("playing", true).put("here", true).put("at", linkNow()).put("positionMs", 10_000).put("rate", 1.0)
            .apply {
                if (queue.isNotEmpty()) put("queue", DeskRows.toJson(queue)).put("queueIndex", queue.indexOf(song))
                change()
            },
        computer = true,
    )

    private fun hear(state: TvRemoteState, may: Boolean = true) = TvCast.onComputerState(context, computer, state) { may }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun aComputerThatPlaysBecomesTheOutputWithItsList() {
        hear(told(b, listOf(a, b, c)), may = false)
        assertNull(TvCast.activePairId.value)
        hear(told(b, listOf(a, b, c)))
        assertEquals("pair", TvCast.activePairId.value)
        assertEquals("Desk", TvCast.tvName.value)
        assertEquals(listOf(a, b, c), state.queue.value)
        assertEquals(b.id, state.songId.value)
        assertTrue(TvCast.isPlaying() == true)
    }

    @Test
    fun oneThatIsPausedOrShowsAnotherDeviceDoesNot() {
        hear(told(a, listOf(a)) { put("playing", false) })
        hear(told(a, listOf(a)) { put("here", false) })
        assertNull(TvCast.activePairId.value)
    }

    @Test
    fun thePlaceIsCountedFromTheMomentItWasReadAtTheSpeedOfTheSong() {
        // The clock of a test begins at zero, which stands for a state that does not say its moment.
        pass(1_000)
        val since = linkNow() - 400.0
        hear(told(a, listOf(a, b)) { put("at", since).put("rate", 1.25) })
        assertEquals(10_500.0, TvCast.positionMs()!!.toDouble(), 20.0)
        assertEquals(1.25f, TvCast.speed())
        pass(4_000)
        assertEquals(15_500.0, TvCast.positionMs()!!.toDouble(), 20.0)
        hear(told(a) { put("buffering", true).put("positionMs", 15_600) })
        pass(1_000)
        assertEquals(15_600L, TvCast.positionMs())
        hear(told(a) { put("playing", false).put("positionMs", 16_000) })
        pass(1_000)
        assertEquals(16_000L, TvCast.positionMs())
        assertFalse(TvCast.isPlaying() == true)
        // The place never passes the end of the song.
        hear(told(a) { put("positionMs", 199_000) })
        pass(9_000)
        assertEquals(200_000L, TvCast.positionMs())
    }

    @Test
    fun theExactPlaceDoesNotStopAtTheEnd() {
        val told = TvRemoteState(playing = true, positionMs = 1_000, durationMs = 1_500, rate = 0.8f, at = 100.0)
        assertEquals(1_800.0, told.exactAt(1_100.0), 0.01)
        assertEquals(1_500L, told.positionAt(1_100.0, told.at))
        assertEquals(1_000.0, told.copy(buffering = true).exactAt(1_100.0), 0.0)
        assertEquals(1_000L, told.positionAt(50.0, told.at))
    }

    @Test
    fun thePhoneFollowsToTheNextSongAndToAnotherList() {
        hear(told(a, listOf(a, b)))
        hear(told(b))
        assertEquals(b.id, state.songId.value)
        assertEquals(listOf(a, b), state.queue.value)
        hear(told(c, listOf(c, a)))
        assertEquals(listOf(c, a), state.queue.value)
        assertEquals(c.id, state.songId.value)
    }

    @Test
    fun aShorterListWithTheSameSongsKeepsTheLongerOneHere() {
        assertTrue(TvCast.goesOnAlike(listOf(a, b, c), 1, listOf(a, b), 1))
        assertTrue(TvCast.goesOnAlike(listOf(a, b, c), 0, listOf(c, a, b), 1))
        assertFalse(TvCast.goesOnAlike(listOf(a, b), 0, listOf(a, b, c), 0))
        assertFalse(TvCast.goesOnAlike(listOf(a, b, c), 0, listOf(a, c), 0))
    }

    @Test
    fun theSongStaysHerePausedWhenTheMusicMovesToAnotherDevice() {
        hear(told(a, listOf(a, b)))
        pass(1_000)
        hear(told(a) { put("positionMs", 30_000) })
        hear(told(a) { put("here", false) })
        assertNull(TvCast.activePairId.value)
        assertEquals(a.id, state.songId.value)
        assertFalse(SongPlayer.playsOrWaits())
        assertEquals(30_000.0, SongPlayer.getCurrentPosition().toDouble(), 50.0)
    }

    @Test
    fun aBrokenConnectionIsBridgedForAMoment() {
        hear(told(a, listOf(a, b)))
        TvCast.onComputerAway("pair")
        pass(5_000)
        assertEquals("pair", TvCast.activePairId.value)
        hear(told(b))
        pass(20_000)
        assertEquals("pair", TvCast.activePairId.value)
        TvCast.onComputerAway("pair")
        pass(9_000)
        assertNull(TvCast.activePairId.value)
    }

    @Test
    fun anUnlinkedComputerIsNoOutputAnyMore() {
        hear(told(a, listOf(a, b)))
        TvCast.endComputer("other")
        pass(1)
        assertEquals("pair", TvCast.activePairId.value)
        TvCast.endComputer("pair")
        pass(1)
        assertNull(TvCast.activePairId.value)
    }

    @Test
    fun rowsThatCannotBeReadDoNotMoveTheCurrentOne() {
        val rows = JSONArray().put(JSONObject().put("title", "An advertisement")).put(DeskRows.toJson(listOf(a)).get(0)).put(DeskRows.toJson(listOf(b)).get(0))
        hear(TvRemoteState.fromJson(JSONObject().put("playing", true).put("spotifyTrackId", b.spotifyTrackId).put("queue", rows).put("queueIndex", 2), computer = true))
        assertEquals(listOf(a, b), state.queue.value)
        assertEquals(b.id, state.songId.value)
    }
}
