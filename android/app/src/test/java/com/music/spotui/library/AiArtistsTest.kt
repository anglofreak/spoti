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
import com.metrolist.spotify.SpotifyIds
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.stream.TvSyncStreamBridge
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The community list of artists whose music is made with AI: when it is asked for, how it is kept and what it says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AiArtistsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val kept get() = File(context.noBackupFilesDir, "ai-artists")
    private var requests = 0
    private var answer: () -> InputStream = { list(0..9) }

    @Before
    fun setUp() {
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        kept.delete()
        AiArtists.reopen()
        FirstArtists.catalogOpen = { true }
        AiArtists.source = { requests++; answer() }
    }

    @After
    fun tearDown() {
        runBlocking { AiArtists.settle() }
        kept.delete()
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        AiArtists.reopen()
    }

    private fun artist(n: Int) = "3%09dartistnumber".format(n)
    private fun text(rows: IntRange) = "Artist,Id\n" + rows.joinToString("\n") { "\"Name, the $it\",${artist(it)}" }
    private fun list(rows: IntRange): InputStream = text(rows).byteInputStream()
    private fun settle() = runBlocking { AiArtists.settle() }

    private fun turnOn() {
        AiArtists.set(context, true)
        settle()
    }

    /** As if the app had been closed and opened again. */
    private fun restart() {
        AiArtists.reopen()
        AiArtists.source = { requests++; answer() }
    }

    private fun out(n: Int): Boolean = AiArtists.judge(context)?.leavesOut(artist(n)) == true
    private fun age(hours: Int) = kept.setLastModified(System.currentTimeMillis() - hours * 3_600_000L)

    @Test
    fun withTheSwitchOffNothingIsAskedForAndNothingIsKept() {
        assertFalse(AiArtists.isOn(context))
        assertNull(AiArtists.judge(context))
        val track = SpotifyTrack(id = "3000000001songoftheday", artists = listOf(SpotifySimpleArtist(artist(1), "One")))
        val tracks = listOf(track)
        assertSame(tracks, Offered.of(context, tracks))
        FirstArtists.note(context, track)
        assertEquals(0L, FirstArtists.of(track.id))
        assertFalse(AiArtists.names(context, artist(1)))
        settle()
        assertEquals(0, requests)
        assertFalse(kept.exists())
        assertFalse("the default is stored nowhere", context.getSharedPreferences("settings_prefs", 0).contains(AiArtists.KEY))
    }

    @Test
    fun turningItOnAsksOnce() {
        turnOn()
        assertEquals(1, requests)
        assertEquals("the ten artists take 80 bytes", 80L, kept.length())
        assertTrue(out(0))
        assertTrue(out(9))
        assertFalse(out(10))
        settle()
        assertEquals(1, requests)
    }

    @Test
    fun theStartOfTheAppAsksForNothingAndADayLaterAChoiceDoes() {
        turnOn()
        restart()
        assertTrue(AiArtists.isOn(context))
        settle()
        assertEquals(1, requests)
        assertTrue(out(3))
        settle()
        assertEquals("the list is of today", 1, requests)
        age(hours = 25)
        answer = { list(0..19) }
        assertFalse("this choice is still made with the old list", out(15))
        settle()
        assertEquals(2, requests)
        assertTrue(out(15))
        settle()
        assertEquals(2, requests)
    }

    @Test
    fun aQuietLookDoesNotAsk() {
        turnOn()
        age(hours = 25)
        assertNotNull(AiArtists.judge(context, asks = false))
        assertTrue(AiArtists.names(context, artist(1)))
        settle()
        assertEquals(1, requests)
    }

    @Test
    fun aClockSetBackIsNoReasonToWaitForYears() {
        turnOn()
        kept.setLastModified(System.currentTimeMillis() + 400L * 24 * 3_600_000)
        assertTrue(out(1))
        settle()
        assertEquals(2, requests)
    }

    @Test
    fun withoutAnAnswerTheOldListStaysAndTheNextRequestWaitsADay() {
        turnOn()
        age(hours = 30)
        answer = { throw IOException("offline") }
        assertTrue(out(1))
        settle()
        assertEquals(2, requests)
        assertTrue(out(1))
        settle()
        assertEquals("asked today already", 2, requests)
        restart()
        assertTrue(out(9))
        settle()
        assertEquals(2, requests)
    }

    @Test
    fun aShorterListIsTakenOnlyFromHalfOfTheOldOneOn() {
        turnOn()
        age(hours = 30)
        answer = { list(0..3) }
        out(1)
        settle()
        assertTrue("four of ten are too few", out(9))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        age(hours = 30)
        answer = { list(0..4) }
        out(1)
        settle()
        assertFalse(out(9))
        assertTrue(out(4))
    }

    @Test
    fun anAnswerThatIsNoListIsNotTaken() {
        turnOn()
        for (wrong in listOf("", "<html><body>404: Not Found</body></html>", "{\"a\":[1,2]}")) {
            age(hours = 30)
            answer = { wrong.byteInputStream() }
            out(1)
            settle()
            assertTrue(wrong, out(9))
        }
    }

    @Test
    fun aDamagedListIsAskedForAgain() {
        turnOn()
        val good = kept.readBytes()
        for ((what, bytes) in mapOf("cut" to good.copyOf(35), "empty" to ByteArray(0), "zeroes" to ByteArray(80), "mixed" to good.copyOf().also { it.reverse() })) {
            restart()
            kept.writeBytes(bytes)
            val before = requests
            assertNull(what, AiArtists.judge(context))
            settle()
            assertEquals(what, before + 1, requests)
            assertTrue(what, out(9))
            assertArrayEquals(what, good, kept.readBytes())
        }
    }

    @Test
    fun turnedOnWithoutAConnectionItBlocksNothingAndDoesNotAskAgainAndAgain() {
        answer = { throw IOException("offline") }
        turnOn()
        repeat(5) {
            assertNull(AiArtists.judge(context))
            settle()
        }
        assertEquals(1, requests)
        assertFalse(kept.exists())
        // A minute later the next choice asks again.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        answer = { list(0..9) }
        assertNull(AiArtists.judge(context))
        settle()
        assertEquals(2, requests)
        assertTrue(out(1))
    }

    @Test
    fun turningItOffForgetsEverything() {
        turnOn()
        FirstArtists.note(context, "3000000001songoftheday", artist(1))
        AiArtists.set(context, false)
        waitUntil { !kept.exists() }
        assertNull(AiArtists.judge(context))
        assertEquals(0L, FirstArtists.of("3000000001songoftheday"))
        restart()
        assertFalse(AiArtists.isOn(context))
        turnOn()
        assertEquals("a new list for a new start", 2, requests)
        assertTrue(kept.exists())
    }

    @Test
    fun anAnswerAfterTheSwitchWasTurnedOffIsThrownAway() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        answer = { runBlocking { gate.await() }; list(0..9) }
        AiArtists.set(context, true)
        AiArtists.set(context, false)
        gate.complete(Unit)
        AiArtists.settle()
        Thread.sleep(50)
        assertFalse(kept.exists())
        assertNull(AiArtists.judge(context))
    }

    @Test
    fun onAnswersLongerThanFourMegabytesReadingStops() {
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 'a'.code
            override fun read(into: ByteArray, from: Int, length: Int): Int {
                for (i in from until from + length) into[i] = if (i % 60 == 59) '\n'.code.toByte() else 'a'.code.toByte()
                read += length
                return length
            }
        }
        assertThrows(IOException::class.java) { AiArtists.parse(endless) }
        assertTrue("$read bytes", read < 4_300_000)
    }

    @Test
    fun aListOfTheRealSizeFits() {
        answer = { list(0..13_696) }
        turnOn()
        assertEquals(13_697 * 8L, kept.length())
        assertTrue(out(0))
        assertTrue(out(13_696))
        assertFalse(out(13_697))
    }

    @Test
    fun onlyValidIdsBehindTheLastCommaCount() {
        val a = artist(1)
        val b = artist(2)
        val lines = listOf(
            "Artist,Id",
            "Plain,$a",
            "\"With, comma\",\"$b\"\r",
            "Again,$a",
            "Short,${a.dropLast(1)}",
            "Long,${a}0",
            "Sign,${a.dropLast(1)}-",
            "Too large,zzzzzzzzzzzzzzzzzzzzzz",
            "Largest,7N42dgm5tFLK9N8MT7fHC7",
            "One more,7N42dgm5tFLK9N8MT7fHC8",
            "Address,spotify:artist:$a",
            "Id first,$a,note",
            "",
            ",",
        )
        val found = AiArtists.parse(lines.joinToString("\n").byteInputStream()).toSet()
        assertEquals(setOf(CatalogNumbers.of(a), CatalogNumbers.of(b), -1L), found)
    }

    @Test
    fun theNumbersAreTheFirstHalfOfTheIdsOwn() {
        val random = Random(7)
        repeat(500) {
            val id = SpotifyIds.fromGid(ByteArray(16).also(random::nextBytes))!!
            assertEquals(id, BigInteger(SpotifyIds.toGid(id), 16).shiftRight(64).toLong(), CatalogNumbers.of(id))
        }
        assertEquals(0L, CatalogNumbers.of(null))
        assertEquals(0L, CatalogNumbers.of(""))
    }

    @Test
    fun anAllowedArtistIsChosenAgainUntilItIsTakenBack() {
        turnOn()
        assertTrue(out(3))
        AiArtists.allow(context, artist(3), "Three, the \"third\"")
        AiArtists.allow(context, artist(4), "four")
        assertFalse(out(3))
        assertTrue(out(5))
        assertTrue("its page offers it by the list alone", AiArtists.names(context, artist(3)))
        restart()
        assertFalse(out(3))
        assertEquals(listOf(artist(4) to "four", artist(3) to "Three, the \"third\""), AiArtists.allowedArtists(context))
        AiArtists.allow(context, artist(3), null)
        assertTrue(out(3))
        AiArtists.allow(context, artist(4), null)
        assertFalse("nothing is left behind", context.getSharedPreferences("settings_prefs", 0).contains(AiArtists.KEY_ALLOWED))
    }

    @Test
    fun aBackupHoldsTheSwitchAndTheAllowedArtistsButNotTheList() {
        turnOn()
        AiArtists.allow(context, artist(3), "Three")
        val saved = TvSyncStreamBridge.exportPreferencesJson(context)
        assertFalse(saved.contains(artist(4)))
        AiArtists.allow(context, artist(3), null)
        AiArtists.set(context, false)
        waitUntil { !kept.exists() }
        TvSyncStreamBridge.restorePreferencesJson(context, saved)
        settle()
        assertTrue(AiArtists.isOn(context))
        assertFalse(out(3))
        assertTrue(out(4))

        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        AiArtists.restored(context)
        waitUntil { !kept.exists() }
        val without = TvSyncStreamBridge.exportPreferencesJson(context)
        turnOn()
        TvSyncStreamBridge.restorePreferencesJson(context, without)
        assertFalse("a backup without the switch turns it off", AiArtists.isOn(context))
        waitUntil { !kept.exists() }
    }

    @Test
    fun onlyTheFirstArtistOfASongCounts() {
        turnOn()
        fun track(id: Int, vararg artists: Int) =
            SpotifyTrack(id = "3%09dsongoftheday".format(id), artists = artists.map { SpotifySimpleArtist(artist(it), "Artist $it") })
        val first = track(1, 1, 50)
        val guest = track(2, 50, 1)
        val nobody = SpotifyTrack(id = "3%09dsongoftheday".format(3), artists = listOf(SpotifySimpleArtist(null, "Artist 1")))
        assertEquals(listOf(guest, nobody), Offered.of(context, listOf(first, guest, nobody)))
        assertEquals(emptyList<SpotifyTrack>(), Offered.of(context, listOf(first)))
        assertEquals(listOf(first), Offered.of(context, listOf(first), asItIs = true))
    }

    @Test
    fun theArtistsOfOtherSongsAreLookedUpOnce() = runBlocking {
        turnOn()
        val asked = ArrayList<List<String>>()
        val before = SongArtists.reader
        SongArtists.reader = { ids ->
            asked += ids
            Result.success(ids.filterNot { it.substring(1, 10).toInt() == 7 }.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist(artist(it.substring(1, 10).toInt()), "x"))) })
        }
        try {
            val songs = (5..14).map { "3%09dsongoftheday".format(it) }
            val expected = songs.filter { it.substring(1, 10).toInt() > 9 || it.substring(1, 10).toInt() == 7 }
            assertEquals("the unknown one stays", expected, Offered.among(context, songs) { it })
            assertEquals(expected, Offered.among(context, songs) { it })
            assertEquals(1, asked.size)
            assertEquals(songs.toSet(), asked.single().toSet())
            assertEquals(songs.toSet() - expected.toSet(), Offered.leftOut(context, songs))
            SongArtists.reader = { Result.failure(IOException("offline")) }
            val others = (1..3).map { "4%09dothersongofd".format(it) }
            assertEquals("without an answer nothing is blocked", others, Offered.among(context, others) { it })
        } finally {
            SongArtists.reader = before
        }
    }

    @Test
    fun theTableOfFirstArtistsFindsEveryOneAndStaysSmall() {
        turnOn()
        val songs = List(10_000) { "3%09dsongoftheday".format(it) }
        songs.forEachIndexed { i, id -> FirstArtists.note(context, id, artist(i % 700)) }
        songs.forEachIndexed { i, id -> assertEquals(CatalogNumbers.of(artist(i % 700)), FirstArtists.of(id)) }
        assertEquals(0L, FirstArtists.of("4000000001songoftheday"))
        List(20_000) { "5%09dsongoftheday".format(it) }.forEach { FirstArtists.note(context, it, artist(1)) }
        assertEquals("the oldest went", 0L, FirstArtists.of(songs[0]))
    }

    private fun waitUntil(done: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        while (!done() && System.nanoTime() < until) Thread.sleep(5)
        assertTrue(done())
    }
}
