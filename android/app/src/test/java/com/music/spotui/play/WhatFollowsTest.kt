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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.preview.ReelTaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the answers of several sources become the next songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WhatFollowsTest {
    private fun song(name: String, artist: String = "by $name") =
        SongsModel(id = name.hashCode(), title = name, album = "", singer = artist, coverUri = "", url = name, spotifyTrackId = name, durationMs = 200_000)

    private fun answer(seed: String, weight: Double, vararg songs: SongsModel) = WhatFollows.Answer(Reason.like(seed, seed), songs.toList(), weight)

    private fun mixed(vararg answers: WhatFollows.Answer, queue: List<SongsModel> = emptyList(), heard: Set<String> = emptySet(), taste: ReelTaste = ReelTaste.None) =
        WhatFollows.mix(answers.toList(), queue, heard, taste)

    @Test
    fun aSongThatSeveralSourcesNameComesFirst() {
        val found = mixed(answer("one", 1.0, song("a"), song("b"), song("both")), answer("two", 0.8, song("c"), song("both")))
        assertEquals(listOf("both", "a", "b", "c"), found.map { it.first.title })
        assertEquals("the closest source is the reason", listOf("one", "one", "one", "two"), found.map { it.second.name })
    }

    @Test
    fun whatTheQueueHoldsOrWasHeardLatelyDoesNotComeAgain() {
        val queue = listOf(song("x", "Artist"))
        val found = mixed(answer("one", 1.0, song("X (Remastered 2011)", "Artist"), song("heard"), song("x", "Artist"), song("new")), queue = queue, heard = setOf("heard"))
        assertEquals("a song that was heard only follows the new ones", listOf("new", "heard"), found.map { it.first.title })
    }

    @Test
    fun anArtistDoesNotComeAgainAtOnce() {
        val same = (1..5).map { song("same $it", "Same") }
        val others = (1..8).map { song("other $it") }
        val found = mixed(answer("one", 1.0, *(same + others).toTypedArray()), queue = listOf(song("now", "Same"))).map { it.first.singer }
        assertFalse(found.first() == "Same")
        val at = found.indices.filter { found[it] == "Same" }
        assertEquals(3, at.size)
        assertTrue(at.zipWithNext().all { (one, next) -> next - one > 3 })
    }

    @Test
    fun artistsWhoseSongsWerePassedOverGoToTheBack() {
        val songs = (1..12).map { song("$it") }
        val taste = WhatFollows.Taste(mapOf("by 2" to -2.0), passed = listOf(song("1"), song("other", "by 3")))
        val found = mixed(answer("one", 1.0, *songs.toTypedArray()), taste = taste).map { it.first.title }
        assertFalse("1" in found)
        assertEquals("2", found.last())
        assertTrue(found.indexOf("3") >= 4)
        assertEquals("4", found.first())
    }
}
