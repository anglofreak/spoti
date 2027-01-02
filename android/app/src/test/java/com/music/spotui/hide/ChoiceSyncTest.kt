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

package com.music.spotui.hide

import android.content.Context
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyCollection
import com.metrolist.spotify.SpotifyCollection.Entry
import com.metrolist.spotify.SpotifyCollection.Listing
import com.music.spotui.BuildConfig
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.library.BlockedArtists
import com.music.spotui.stream.Tune
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The listener's choices on the phone, in the account, without a connection and with several accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ChoiceSyncTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val list = HiddenSongs.playlist("37i9dQZEVXcJZyENOWUFo7")
    private val song = "4uLU6hMCjMI75M1A2tKUQC"
    private val other = "7ouMYWpwJ422jRcDASZB7P"
    private val artist = "6olE6TJLqED3rqDCT0FyPh"

    /** An account's collection as the service keeps it. */
    private class Account(val user: String) : ChoiceService {
        val sets = HashMap<String, LinkedHashMap<String, Entry>>()
        val log = ArrayList<Pair<String, Entry>>()
        var error: Throwable? = null
        var refuses = ""
        var oldToken = false
        var cutOff = false

        /** Runs right before a write is sent, as the question for the listener's id does. */
        var beforeWrite = {}
        var requests = 0

        fun put(name: String, entry: Entry) {
            val key = "${entry.uri} ${entry.context}"
            val set = sets.getOrPut(name, ::LinkedHashMap)
            if (entry.removed) set.remove(key) else set[key] = entry
            log += name to entry
        }

        fun held(name: String) = sets[name]?.values?.map { it.uri }.orEmpty()

        private fun <T> answer(value: () -> T): Result<T> {
            requests++
            return error?.let { Result.failure(it) } ?: Result.success(value())
        }

        override suspend fun user() = answer { user }
        override suspend fun all(name: String) = answer { if (cutOff) Listing(emptyList(), "") else Listing(sets[name]?.values?.toList().orEmpty(), "${log.size}") }
        override suspend fun changes(name: String, token: String) = answer {
            if (oldToken) null else Listing(log.drop(token.toInt()).filter { it.first == name }.map { it.second }, "${log.size}")
        }
        override suspend fun write(name: String, entries: List<Entry>, current: () -> Boolean): Result<Unit> {
            beforeWrite()
            if (!current()) return Result.failure(Spotify.SpotifyException(401, "the account changed"))
            if (name == refuses) return Result.failure(Spotify.SpotifyException(400, "refused"))
            return answer { entries.forEach { put(name, it) } }
        }
        override suspend fun names(uris: List<String>) = answer { uris.associateWith { "Artist ${it.takeLast(3)}" } }
    }

    private val one = Account("one")
    private val two = Account("two")

    @Before
    fun setUp() = runBlocking {
        assumeFalse("the TV app has no such choices", BuildConfig.IS_TV)
        SpotifySession.changeSession(context, "", "")
        Tune.prefs(context).edit().clear().commit()
        BlockedArtists.reopen(context)
        context.getSharedPreferences("spotishit_artist_list", Context.MODE_PRIVATE).edit().clear().commit()
        ChoiceStore.reset()
        File(context.filesDir, "choices").deleteRecursively()
        ChoiceSync.resetForTest()
        ChoiceSync.tokenReady = { true }
        ChoiceSync.service = one
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        SpotifySession.changeSession(context, "", "")
        ChoiceStore.reset()
        File(context.filesDir, "choices").deleteRecursively()
        ChoiceSync.resetForTest()
        Tune.prefs(context).edit().clear().commit()
        Choices.clock = System::currentTimeMillis
    }

    private fun signIn(cookie: String, account: Account = one) {
        SpotifySession.changeSession(context, cookie, "")
        ChoiceSync.service = account
        ChoiceStore.open(context)
        ChoiceStore.follow(context)
        ArtistSync.follow(context, HomeCache.accountOwner(context))
    }

    private fun pass() = runBlocking { ChoiceSync.pass(context) }

    private fun restart() = runBlocking {
        ChoiceStore.reset()
        val service = ChoiceSync.service
        ChoiceSync.resetForTest()
        ChoiceSync.service = service
        ChoiceSync.tokenReady = { true }
        ChoiceStore.open(context)
        Unit
    }

    @Test
    fun aHiddenSongIsHiddenAtOnceAndGoesToTheAccount() {
        signIn("a")
        HiddenSongs.set(context, list, song, true)
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(one.held(SpotifyCollection.HIDDEN).isEmpty())
        assertTrue(pass())
        assertEquals(listOf("spotify:track:$song"), one.held(SpotifyCollection.HIDDEN))
        HiddenSongs.set(context, list, song, false)
        assertTrue(HiddenSongs.hiddenIn(list).isEmpty())
        assertTrue(pass())
        assertTrue(one.held(SpotifyCollection.HIDDEN).isEmpty())
    }

    @Test
    fun withoutAConnectionTheChoiceIsKeptAndSentLater() {
        signIn("a")
        one.error = IOException("offline")
        HiddenSongs.set(context, list, song, true)
        TasteProfile.set(context, list, true)
        assertFalse(pass())
        restart()
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(TasteProfile.excludes(list))
        one.error = null
        assertTrue(pass())
        assertEquals(1, one.held(SpotifyCollection.HIDDEN).size)
        assertEquals(listOf(list), one.held(SpotifyCollection.TASTE))
    }

    @Test
    fun whatWasChangedElsewhereArrivesAtTheNextStart() {
        signIn("a")
        assertTrue(pass())
        one.put(SpotifyCollection.HIDDEN, Entry("spotify:track:$other", list, 5))
        restart()
        assertTrue(pass())
        assertEquals(setOf(other), HiddenSongs.hiddenIn(list))
        // Nothing is asked again in the same run of the app.
        val before = one.requests
        assertTrue(pass())
        assertEquals(before, one.requests)
        // A token that is too old gives everything.
        one.oldToken = true
        one.sets.clear()
        restart()
        assertTrue(pass())
        assertTrue(HiddenSongs.hiddenIn(list).isEmpty())
    }

    @Test
    fun aRefusedChoiceStaysOnThePhone() {
        signIn("a")
        one.refuses = SpotifyCollection.HIDDEN
        HiddenSongs.set(context, list, song, true)
        assertTrue(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertEquals(Choice.Place.PHONE, ChoiceStore.open(context)[SpotifyCollection.HIDDEN].held.single().place)
        assertNotNull("a backup keeps what the account does not", ChoiceBackup.collect(context))
    }

    @Test
    fun theChoicesOfTwoAccountsNeverMeet() {
        signIn("a")
        HiddenSongs.set(context, list, song, true)
        signIn("b", two)
        assertTrue("the first account's choice is not shown", HiddenSongs.hiddenIn(list).isEmpty())
        assertTrue(pass())
        assertTrue(two.held(SpotifyCollection.HIDDEN).isEmpty())
        HiddenSongs.set(context, list, other, true)
        assertTrue(pass())
        signIn("a", one)
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(pass())
        assertEquals(listOf("spotify:track:$song"), one.held(SpotifyCollection.HIDDEN))
        assertEquals(listOf("spotify:track:$other"), two.held(SpotifyCollection.HIDDEN))
    }

    @Test
    fun afterASignOutNothingOfTheAccountIsLeft() {
        signIn("a")
        HiddenSongs.set(context, list, song, true)
        BlockedArtists.set(context, artist, "Nirvana", true)
        assertTrue(pass())
        signIn("")
        assertTrue(HiddenSongs.hiddenIn(list).isEmpty())
        assertTrue(BlockedArtists.open(context).isEmpty())
        // The same listener signs in again, with a new cookie.
        signIn("a2")
        assertTrue(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
    }

    @Test
    fun whatWasNotSentBeforeASignOutIsSentAfterTheNextSignIn() {
        signIn("a")
        assertTrue(pass())
        one.error = IOException("offline")
        HiddenSongs.set(context, list, song, true)
        assertFalse(pass())
        signIn("")
        one.error = null
        signIn("a2")
        assertTrue(pass())
        assertEquals(listOf("spotify:track:$song"), one.held(SpotifyCollection.HIDDEN))
    }

    /** Two people can use one phone, so nobody knows whose choices they are. */
    @Test
    fun choicesWithoutAnAccountStayOnThePhone() {
        ChoiceStore.open(context)
        ArtistSync.follow(context, "")
        HiddenSongs.set(context, list, song, true)
        assertFalse(Choices.hasAccount(context))
        assertTrue("nobody has to be told", pass())
        assertEquals(0, one.requests)
        assertNotNull(ChoiceBackup.collect(context))
        BlockedArtists.set(context, artist, "Nirvana", true)
        signIn("a")
        assertTrue(pass())
        assertEquals("still in force", setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        assertTrue("the account is not told", one.log.isEmpty())
        restart()
        assertTrue(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        assertTrue(one.log.isEmpty())
        signIn("")
        assertTrue(HiddenSongs.hiddenIn(list).isEmpty())
        assertNull(ChoiceBackup.collect(context))
    }

    @Test
    fun aSignOutInTheMiddleOfAWriteStopsIt() {
        signIn("a")
        assertTrue(pass())
        HiddenSongs.set(context, list, song, true)
        one.beforeWrite = { one.beforeWrite = {}; signIn("b", two) }
        assertFalse(pass())
        assertTrue(one.log.isEmpty() && two.log.isEmpty())
        signIn("a", one)
        assertTrue(pass())
        assertEquals(listOf("spotify:track:$song"), one.held(SpotifyCollection.HIDDEN))
        assertTrue(two.log.isEmpty())
    }

    /** An answer that was cut off reads as one without entries. */
    @Test
    fun anAnswerThatWasCutOffTakesNothingAway() {
        signIn("a")
        HiddenSongs.set(context, list, song, true)
        BlockedArtists.set(context, artist, "Nirvana", true)
        assertTrue(pass())
        restart()
        one.oldToken = true
        one.cutOff = true
        assertFalse(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        one.cutOff = false
        assertTrue(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
    }

    /** The list was made before the app followed the account, or came back with a backup. */
    @Test
    fun aListMadeEarlierIsNotWrittenIntoTheAccount() {
        SpotifySession.changeSession(context, "a", "")
        BlockedArtists.set(context, artist, "Nirvana", true, byListener = false)
        ArtistSync.follow(context, HomeCache.accountOwner(context))
        assertTrue(pass())
        assertTrue(one.log.isEmpty())
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        // The account learns of it when the listener chooses again.
        BlockedArtists.set(context, artist, "Nirvana", false)
        BlockedArtists.set(context, artist, "Nirvana", true)
        assertTrue(pass())
        assertEquals(listOf(ArtistSync.ARTIST + artist), one.held(SpotifyCollection.ARTISTS))
    }

    @Test
    fun aListOfAnUnknownListenerIsNotLost() {
        signIn("a")
        BlockedArtists.set(context, artist, "Nirvana", true)
        // The session ended before the account could be asked who it is.
        signIn("")
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        signIn("b", two)
        assertTrue(pass())
        assertTrue(BlockedArtists.isBlocked(context, artist, ""))
        assertTrue("and nobody else is told", two.log.isEmpty())
    }

    @Test
    fun artistsChangedWithoutAConnectionAreSentAfterTheNextSignIn() {
        val second = "7dIxU1XgxBIa3KJAWzaFAC"
        signIn("a")
        BlockedArtists.set(context, artist, "Nirvana", true)
        assertTrue(pass())
        one.error = IOException("offline")
        BlockedArtists.set(context, artist, "Nirvana", false)
        BlockedArtists.set(context, second, "Second", true)
        assertFalse(pass())
        signIn("")
        one.error = null
        signIn("a2")
        assertTrue(pass())
        assertEquals(listOf(ArtistSync.ARTIST + second), one.held(SpotifyCollection.ARTISTS))
        assertFalse(BlockedArtists.isBlocked(context, artist, "Nirvana"))
        assertTrue(BlockedArtists.isBlocked(context, second, ""))
    }

    /** Otherwise the first choice, which seems to be the later one, comes back from the account. */
    @Test
    fun aChoiceIsLaterThanTheOneItReplacesAlsoWithAWrongClock() {
        signIn("a")
        HiddenSongs.set(context, list, song, true)
        assertTrue(pass())
        Choices.clock = { System.currentTimeMillis() - 86_400_000 }
        HiddenSongs.set(context, list, song, false)
        restart()
        one.oldToken = true
        assertTrue(pass())
        assertTrue(HiddenSongs.hiddenIn(list).isEmpty())
        assertTrue(one.held(SpotifyCollection.HIDDEN).isEmpty())
    }

    @Test
    fun thePassWaitsUntilTheChoicesAreThoseOfTheAccount() {
        signIn("a")
        assertTrue(pass())
        // The session is another one already, its choices are not read yet.
        SpotifySession.changeSession(context, "b", "")
        assertFalse(pass())
    }

    @Test
    fun artistsFollowTheAccountWithTheirNames() {
        signIn("a")
        BlockedArtists.set(context, artist, "Nirvana", true)
        val there = "7dIxU1XgxBIa3KJAWzaFAC"
        one.put(SpotifyCollection.ARTISTS, Entry(ArtistSync.ARTIST + there, addedAt = 5))
        assertTrue(pass())
        assertEquals(setOf("Nirvana", "Artist FAC"), BlockedArtists.open(context).values.map { it.name }.toSet())
        assertEquals(setOf(ArtistSync.ARTIST + artist, ArtistSync.ARTIST + there), one.held(SpotifyCollection.ARTISTS).toSet())
        one.put(SpotifyCollection.ARTISTS, Entry(ArtistSync.ARTIST + artist, removed = true))
        restart()
        assertTrue(pass())
        assertFalse(BlockedArtists.isBlocked(context, artist, "Nirvana"))
        assertTrue(BlockedArtists.isBlocked(context, there, ""))
    }

    @Test
    fun aRecommendationThatIsNotWantedIsToldAndStaysAwayFromHome() {
        signIn("a")
        val album = "spotify:album:4LH4d3cOWNNsVw41Gqt2kv"
        Choices.notInterested(context, album, true)
        Choices.snooze(context, song, list, true)
        assertTrue(pass())
        assertEquals(listOf(album), one.held(SpotifyCollection.NOT_INTERESTED))
        val snoozed = one.sets.getValue(SpotifyCollection.SNOOZED).values.single()
        assertEquals(list, snoozed.snoozedIn)
        assertEquals(30 * 24 * 60 * 60.0, (snoozed.until - System.currentTimeMillis() / 1000).toDouble(), 30.0)
        restart()
        assertEquals(setOf(album), ChoiceStore.now.value.unwanted)
        assertTrue("a sent snooze is not kept", ChoiceStore.open(context)[SpotifyCollection.SNOOZED].choices.isEmpty())
        Choices.notInterested(context, album, false)
        assertTrue(ChoiceStore.now.value.unwanted.isEmpty())
        assertTrue(pass())
        assertTrue(one.held(SpotifyCollection.NOT_INTERESTED).isEmpty())
    }

    @Test
    fun aBackupBringsTheChoicesOfThePhoneBack() {
        ChoiceStore.open(context)
        HiddenSongs.set(context, list, song, true)
        TasteProfile.set(context, HiddenSongs.TRACK + song, true)
        val saved = ChoiceBackup.collect(context)!!
        HiddenSongs.set(context, list, song, false)
        TasteProfile.set(context, HiddenSongs.TRACK + song, false)
        assertNull(ChoiceBackup.collect(context))
        ChoiceBackup.apply(context, saved)
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(TasteProfile.songExcluded(song))
        // In an account they stay choices of this phone.
        signIn("a")
        ChoiceBackup.apply(context, saved)
        assertTrue(pass())
        assertEquals(setOf(song), HiddenSongs.hiddenIn(list))
        assertTrue(one.log.isEmpty())
    }

    @Test
    fun nothingIsWrittenBeforeSomethingIsChosen() = runBlocking {
        ChoiceStore.open(context)
        ChoiceStore.settle()
        assertTrue(File(context.filesDir, "choices").list().isNullOrEmpty())
    }
}
