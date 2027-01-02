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

package com.music.spotui.preview

import java.util.Random
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The feed that a computer shows is the phone's own, and what happens there teaches it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskReelTest {
    private val engine = ReelEngine(Random(7))

    private fun song(n: Int, title: String = "Song $n") = ReelItem("a" + n.toString().padStart(21, '0'), title, "Artist $n", "Album", "", 180_000, false)

    @Test
    fun theComputerGetsWhatComesNextWithoutWhatIsKnown() {
        val songs = (1..5).map(::song)
        engine.restoreFeed(songs)
        engine.markSeen(songs[0].id)
        engine.liked += songs[1].id
        engine.rejected += songs[2].id
        val found = listOf(song(6), song(7, "Song 4").copy(artist = "Artist 4"), song(3))
        assertEquals(listOf(songs[3], songs[4], found[0]).map { it.id }, DeskReel.next(engine, found).map { it.id })
    }

    @Test
    fun aViewOnTheComputerCountsHere() {
        val songs = (1..3).map(::song)
        engine.restoreFeed(songs)
        DeskReel.learn(engine, songs[0], JSONObject().put("share", 0.1))
        DeskReel.learn(engine, songs[1], JSONObject().put("share", 2.5).put("liked", true))
        DeskReel.learn(engine, songs[2], JSONObject().put("refused", true))
        assertTrue(songs.all { engine.wasSeen(it.id) })
        assertTrue(songs[1].id in engine.liked)
        assertTrue(songs[2].id in engine.rejected)
        assertFalse(songs[0].id in engine.liked)
        assertTrue(DeskReel.next(engine, songs).isEmpty())
    }
}
