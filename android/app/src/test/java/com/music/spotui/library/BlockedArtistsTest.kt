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

package com.music.spotui.library

import android.content.Context
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.stream.Tune
import com.music.spotui.ui.navigation.artistRoute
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

/** Artists that never play: which songs stay out, and what is known of an artist by name and by id. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BlockedArtistsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val nirvana = "6olE6TJLqED3rqDCT0FyPh"
    private val otherNirvana = "7dIxU1XgxBIa3KJAWzaFAC"

    @Before
    fun start() {
        SongArtists.clear()
        Tune.prefs(context).edit().clear().commit()
        BlockedArtists.open(context)
    }

    @After
    fun forget() = SongArtists.clear()

    private fun song(singer: String, track: String = "") =
        SongsModel(1, "Title", "", singer, "", "spotify:track:$track", spotifyTrackId = track)

    private fun out(singer: String, track: String = "", list: PhoneList? = null) = BlockedArtists.keepsOut(context, song(singer, track), list)

    private fun known(track: String, vararg artists: Pair<String, String>) = SongArtists.keep(track, artists.map { SongArtists.Artist(it.first, it.second) })

    @Test
    fun aNameWithACommaOrAnAmpersandIsFoundAmongTheArtistsOfASong() {
        for (name in listOf("Earth, Wind & Fire", "King Gizzard & The Lizard Wizard", "Tyler, The Creator")) {
            BlockedArtists.set(context, "", name, true)
            assertTrue(name, out(name))
            assertTrue(name, out("Someone, $name"))
            assertTrue(name, out("$name feat. Someone"))
            BlockedArtists.set(context, "", name, false)
            assertFalse(name, out(name))
        }
    }

    @Test
    fun partOfAnotherNameIsNotTheArtist() {
        BlockedArtists.set(context, "", "Queen", true)
        assertTrue(out("Queen"))
        assertTrue(out("David Bowie, Queen"))
        assertTrue(out("Queen & David Bowie"))
        assertFalse(out("Queens of the Stone Age"))
        assertFalse(out("Dancing Queen"))
        assertFalse(out("Queen Latifah, Someone"))
    }

    @Test
    fun anotherArtistOfTheSameNameStillPlaysWhenTheIdsAreKnown() {
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        known("t1", nirvana to "Nirvana")
        known("t2", otherNirvana to "Nirvana")
        assertTrue(out("Nirvana", "t1"))
        assertFalse(out("Nirvana", "t2"))
        assertTrue("Without the ids the name decides", out("Nirvana", ""))
    }

    @Test
    fun theOtherArtistsPageDoesNotSayBlocked() {
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        assertTrue(BlockedArtists.isBlocked(context, nirvana, "Nirvana"))
        assertFalse(BlockedArtists.isBlocked(context, otherNirvana, "Nirvana"))
        assertTrue("A name in another language", BlockedArtists.isBlocked(context, nirvana, "ニルヴァーナ"))
        BlockedArtists.set(context, nirvana, "ニルヴァーナ", false)
        assertFalse(BlockedArtists.isBlocked(context, nirvana, "Nirvana"))
        assertFalse(out("Nirvana", "t1"))
    }

    @Test
    fun aSecondArtistOfTheNameLeavesTheNameForBoth() {
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        BlockedArtists.set(context, otherNirvana, "Nirvana", true)
        assertTrue(BlockedArtists.isBlocked(context, nirvana, "Nirvana"))
        assertTrue(BlockedArtists.isBlocked(context, otherNirvana, "Nirvana"))
        known("t2", otherNirvana to "Nirvana")
        assertTrue(out("Nirvana", "t2"))
    }

    @Test
    fun theArtistPlaysFromItsOwnPageAndOthersStayOutThere() {
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        BlockedArtists.set(context, "", "Someone", true)
        val page = PhoneList("Nirvana", artistRoute("Nirvana", nirvana))
        assertFalse(out("Nirvana", list = page))
        assertTrue(out("Nirvana, Someone", list = page))
        assertTrue("The page of the other one", out("Nirvana", list = PhoneList("Nirvana", artistRoute("Nirvana", otherNirvana))))
        assertTrue(out("Nirvana", list = PhoneList("Nirvana", "Album")))
    }

    @Test
    fun aBlockedArtistKnownByNameOnlyIsLearnedFromTheSong() {
        BlockedArtists.set(context, "", "Nirvana", true)
        known("t1", "x" to "Guest", nirvana to "Nirvana")
        BlockedArtists.learnId(context, "t1", "Nirvana")
        assertEquals(nirvana, BlockedArtists.idOf(context, "nirvana"))
        assertEquals("nirvana", BlockedArtists.keyOf(context, nirvana))
    }

    @Test
    fun whatIsRemovedInTheListIsFollowed() {
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        Tune.prefs(context).edit().remove(Tune.BLOCKED_ARTIST + "nirvana").commit()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(out("Nirvana"))
        assertTrue(BlockedArtists.all.value.isEmpty())
    }

    @Test
    fun theIdsOfALinkedComputerAreTakenOver() {
        context.getSharedPreferences("spotishit_desk_artists", Context.MODE_PRIVATE).edit().putString("some one", "id1").commit()
        // Another file of settings stands for a new start of the app.
        BlockedArtists.reopen(context)
        assertEquals("id1", BlockedArtists.idOf(context, "some one"))
        assertTrue(context.getSharedPreferences("spotishit_desk_artists", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun theArtistsOfSeveralSongsAreAskedForTogether() {
        val asked = ArrayList<List<String>>()
        val usual = SongArtists.reader
        SongArtists.reader = { ids ->
            asked += ids
            Result.success(ids.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist(id = otherNirvana, name = "Nirvana"))) })
        }
        try {
            kotlinx.coroutines.runBlocking { SongArtists.read(listOf("t1", "t2")) }
        } finally {
            SongArtists.reader = usual
        }
        assertEquals(listOf(listOf("t1", "t2")), asked)
        BlockedArtists.set(context, nirvana, "Nirvana", true)
        assertFalse(out("Nirvana", "t2"))
    }
}
