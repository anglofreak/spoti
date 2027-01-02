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
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The songs of "Your mix": all styles of the listener in turn, without an end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TasteMixTest {
    private val repository = AppRepository(Api(RuntimeEnvironment.getApplication()))

    /** Songs by artists of [style], as the catalog recommends them for any song of that style. */
    private fun style(style: String, count: Int = 20) = List(count) { i ->
        SongsModel(
            id = (style + i).hashCode(), title = "$style $i", album = "", singer = "$style artist ${i % 5}", coverUri = "",
            url = "spotify:track:$style$i", spotifyTrackId = "$style$i",
        )
    }

    private fun styleOf(song: SongsModel) = song.title.substringBefore(' ')

    private fun mix(vararg favourites: String, answers: (String) -> List<SongsModel> = { style(it.trimEnd(Char::isDigit)) }) =
        TasteMix({ favourites.toList() }, { _, id -> answers(id) }, Random(1))

    @Test
    fun allStylesTakeTurns() = runBlocking {
        val start = style("rock").first()
        val songs = mix("jazz0", "bass0", "rap0").next(repository, listOf(start))

        assertEquals(setOf("rock", "jazz", "bass", "rap"), songs.map(::styleOf).toSet())
        // No style comes a second time before each has had its turn.
        assertEquals(4, songs.take(4).map(::styleOf).toSet().size)
        assertEquals("each song once", songs.size, songs.map { it.id }.toSet().size)
        assertTrue("the song it was started with is not repeated", songs.none { it.id == start.id })
    }

    @Test
    fun songsOfOneStyleAreNotTakenForSeveralStyles() = runBlocking {
        val songs = mix("rock1", "rock2", "rock3", "rock4", "jazz0", "bass0", "rap0").next(repository, style("rock").take(1))
        assertEquals("rock is one style of four", 2, songs.count { styleOf(it) == "rock" })
    }

    @Test
    fun theMixGoesOnWithoutAnEnd() = runBlocking {
        // Every song leads to songs that were not there before, as in the catalog.
        var asked = 0
        val mix = mix("jazz0", "bass0") { id -> style(id.trimEnd(Char::isDigit) + "x".repeat(asked++ % 40)) }
        var queue = style("rock").take(1)
        repeat(20) {
            val more = mix.next(repository, queue)
            assertTrue("round $it has songs", more.isNotEmpty())
            queue = queue + more
        }
        assertEquals(queue.size, queue.map { it.id }.toSet().size)
    }

    @Test
    fun aMixWithoutAConnectionGoesOnLater() = runBlocking {
        var connected = false
        val mix = mix("jazz0", "bass0") { if (connected) style(it.trimEnd(Char::isDigit)) else emptyList() }
        val queue = style("rock").take(1)
        assertTrue(mix.next(repository, queue).isEmpty())
        connected = true
        assertEquals(setOf("rock", "jazz", "bass"), mix.next(repository, queue).map(::styleOf).toSet())
    }

    @Test
    fun onlyAMixIsFollowedByOne() {
        assertNotNull(TasteMix.after(PhoneList("Your mix", TasteMix.ROUTE)))
        assertNull(TasteMix.after(PhoneList("Artist", artistRoute("Artist", "id"))))
        assertNull(TasteMix.after(null))
    }

    @Test
    fun eachArtistGivesOneSong() {
        val songs = TasteMix.woven(listOf("a" to "One", "b" to "Two"), listOf("c" to "One, Guest", "" to "Three", "d" to "Four"))
        assertEquals(listOf("a", "b", "d"), TasteMix.onePerArtist(songs))
    }
}
