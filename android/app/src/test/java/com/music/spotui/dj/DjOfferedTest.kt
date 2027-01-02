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

package com.music.spotui.dj

import android.app.Application
import android.content.Context
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.library.AiArtists
import com.music.spotui.library.FirstArtists
import com.music.spotui.library.SongArtists
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The sets of the DJ, on this phone and for a linked computer, come without songs of listed artists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DjOfferedTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val engine = DjEngine::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
    private val planner = DjEngine::class.java.getDeclaredMethod("planner").apply { isAccessible = true }.invoke(engine) as DjPlanner
    private val reader = SongArtists.reader
    private var asked = 0

    private fun song(n: Int) = "3%09dsongoftheday".format(n)
    private fun artist(n: Int) = "3%09dartistnumber".format(n)

    /** Two of three songs are by listed artists. */
    private fun listed(n: Int) = n % 3 != 0

    @Before
    fun setUp() {
        AiArtists.reopen()
        AiArtists.source = { (0..89).filter(::listed).joinToString("\n") { "x,${artist(it)}" }.byteInputStream() }
        FirstArtists.catalogOpen = { true }
        SongArtists.reader = { ids ->
            asked++
            Result.success(ids.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist(artist(it.substring(1, 10).toInt()), "x"))) })
        }
    }

    @After
    fun tearDown() {
        SongArtists.reader = reader
        AiArtists.reopen()
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        File(context.noBackupFilesDir, "ai-artists").delete()
    }

    private fun plan(songs: Iterable<Int>): List<Int> {
        val candidates = songs.mapTo(ArrayList()) { n ->
            DjPlanner.Candidate(DjTrack(song(n), "Title number $n", "Artist $n", "Album $n", "", 200_000, false)).apply { sources = DjPlanner.SRC_RADIO }
        }
        val plan = DjEngine::class.java.getDeclaredMethod(
            "planOffered", DjPlanner::class.java, List::class.java, DjMood::class.java, DjPlanner.Session::class.java, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val set = plan.invoke(engine, planner, candidates, DjMood.preset("For you"), DjPlanner.Session(), -1) as DjPlanner.Segment
        return set.picks.map { it.track.sid.substring(1, 10).toInt() }
    }

    private fun turnOn() {
        AiArtists.set(context, true)
        runBlocking { AiArtists.settle() }
    }

    @Test
    fun withTheSwitchOffNothingIsLookedUp() {
        assertTrue(plan(0..89).isNotEmpty())
        assertEquals(0, asked)
    }

    @Test
    fun aSetHasNoSongOfAListedArtistAndIsNotShorter() {
        val before = plan(0..89).size
        turnOn()
        repeat(10) {
            FirstArtists.clear()
            asked = 0
            val set = plan(0..89)
            assertTrue("$set", set.none(::listed))
            assertTrue("${set.size} instead of $before", set.size >= before - 1)
            assertTrue("$asked requests", asked <= 6)
        }
    }

    @Test
    fun songsOfListedArtistsOnlyStillMakeASet() {
        turnOn()
        assertTrue(plan((0..89).filter(::listed)).isNotEmpty())
    }
}
