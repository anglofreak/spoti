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
import com.music.spotui.hide.TasteProfile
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

/** Plays that do not count for the taste profile stay in the history and are not learned from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LeftOutPlaysTest {
    private val context = RuntimeEnvironment.getApplication()
    private val history get() = File(context.filesDir, "nbplay/history.tsv")

    @Before
    fun setUp() {
        PrivateSession.resetForTest(context)
        PlayHistory.resetForTest()
        history.delete()
        listOf("sid1", "sid2").forEach { TasteProfile.set(context, "spotify:track:$it", false) }
    }

    @After
    fun tearDown() = setUp()

    private fun play(n: Int, left: Boolean = false) = PlayHistory.record(
        PlayHistory.Entry().apply {
            ts = System.currentTimeMillis() + n
            sid = "sid$n"
            id = n
            durMs = 200_000L
            playedMs = 190_000L
            title = "Title $n"
            artist = "Artist $n"
            album = "Album $n"
            leftOut = left
        },
    )

    @Test
    fun aPlayThatIsLeftOutStaysInTheHistoryAndTeachesNothing() {
        play(1)
        play(2, left = true)
        // Read again from the file, as after a start of the app.
        PlayHistory.resetForTest()
        assertEquals(listOf("sid1", "sid2"), PlayHistory.recent(10).map { it.sid })
        assertEquals(listOf("sid1"), PlayHistory.recentLiked(10).map { it.sid })
        assertEquals(setOf("artist 1"), PlayHistory.artistAffinity(emptySet()).keys)
        assertEquals("a song just heard is not suggested again", setOf("sid1", "sid2"), PlayHistory.recentSids(10))
    }

    @Test
    fun excludingASongLeavesItsEarlierPlaysOutUntilItIsIncluded() {
        play(1)
        play(2)
        TasteProfile.set(context, "spotify:track:sid1", true)
        assertEquals(listOf("sid2"), PlayHistory.recentLiked(10).map { it.sid })
        TasteProfile.set(context, "spotify:track:sid1", false)
        assertEquals(listOf("sid1", "sid2"), PlayHistory.recentLiked(10).map { it.sid })
    }

    @Test
    fun withoutChoicesALineLooksAsBefore() {
        play(1)
        val line = history.readLines().single()
        assertEquals(8, line.split("\t").size)
        assertFalse(PlayHistory.leftOut(line))
        assertTrue(PlayHistory.leftOut("$line\tx"))
    }
}
