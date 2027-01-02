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

import com.metrolist.spotify.SpotifyCollection
import com.metrolist.spotify.SpotifyCollection.Entry
import com.metrolist.spotify.SpotifyCollection.Listing
import com.music.spotui.library.BlockedArtists.Blocked
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the choices of the phone and of the account come together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AccountChoicesTest {
    private val list = "spotify:playlist:37i9dQZEVXcJZyENOWUFo7"
    private fun choice(name: String, at: Long, removed: Boolean = false, place: Choice.Place = Choice.Place.WAITING) =
        Choice("spotify:track:$name", list, at * 1000, removed, place = place)

    private fun entry(name: String, at: Long, removed: Boolean = false) = Entry("spotify:track:$name", list, at, removed)
    private fun setOf(vararg choices: Choice) = ChoiceSet(choices.associateBy { it.key }, "old")
    private fun ChoiceSet.names() = held.map { it.uri.substringAfterLast(':') }.toSet()

    @Test
    fun aDeltaChangesOnlyWhatItNames() {
        val mine = setOf(choice("a", 1, place = Choice.Place.ACCOUNT), choice("b", 1, place = Choice.Place.ACCOUNT))
        val now = mine.merged(Listing(listOf(entry("a", 0, removed = true), entry("c", 5)), "new"), whole = false)
        assertEquals(setOf("b", "c"), now.names())
        assertEquals("new", now.token)
    }

    @Test
    fun aWholeAnswerTakesOutWhatTheAccountNoLongerHas() {
        val mine = setOf(choice("a", 1, place = Choice.Place.ACCOUNT), choice("phone", 1, place = Choice.Place.PHONE), choice("new", 9))
        assertEquals(setOf("phone", "new", "c"), mine.merged(Listing(listOf(entry("c", 5)), ""), whole = true).names())
    }

    @Test
    fun ofTwoChangesTheLaterOneCounts() {
        // Shown again here at 10; hidden on another device before and after that.
        val shown = setOf(choice("a", 10, removed = true))
        assertEquals(emptySet<String>(), shown.merged(Listing(listOf(entry("a", 8)), "t"), whole = false).names())
        assertEquals(setOf("a"), shown.merged(Listing(listOf(entry("a", 12)), "t"), whole = false).names())
        // Hidden here while it was shown again elsewhere: the account names no time, so the listener's tap stays.
        assertEquals(setOf("a"), setOf(choice("a", 10)).merged(Listing(listOf(entry("a", 0, removed = true)), "t"), whole = false).names())
    }

    @Test
    fun aChoiceChangedWhileItWasSentStillWaits() {
        val sent = choice("a", 1)
        val now = setOf(sent).with(choice("a", 2, removed = true)).sent(listOf(sent), taken = true)
        assertEquals(1, now.waiting.size)
        assertTrue(now.held.isEmpty())
        assertEquals(Choice.Place.ACCOUNT, setOf(sent).sent(listOf(sent), taken = true).held.single().place)
        assertEquals(Choice.Place.PHONE, setOf(sent).sent(listOf(sent), taken = false).held.single().place)
        assertTrue(setOf(choice("a", 2, removed = true)).let { it.sent(it.waiting, taken = true) }.choices.isEmpty())
    }

    @Test
    fun everythingIsReadAsItWasWritten() {
        val all = AccountChoices(
            mapOf(SpotifyCollection.HIDDEN to setOf(choice("a", 1), choice("b", 2, removed = true, place = Choice.Place.PHONE)), SpotifyCollection.SNOOZED to setOf(choice("c", 3).copy(until = 99, snoozedIn = list))),
            ArtistsState("t", mapOf("id" to "name"), mapOf("id" to 5L), listOf(KeptArtist("Name", "id"))),
            "user",
        )
        assertEquals(all, AccountChoices.fromJson(JSONObject(all.toJson().toString())))
        assertTrue(AccountChoices.fromJson(JSONObject()).empty)
    }

    private val a = "1111111111111111111111"
    private val b = "2222222222222222222222"
    private fun artist(id: String, at: Long = 1, removed: Boolean = false) = Entry(ArtistSync.ARTIST + id, addedAt = at, removed = removed)

    @Test
    fun artistsGoBothWays() {
        // Blocked here only: the account is told. Blocked there only: the phone follows.
        val plan = ArtistSync.plan(ArtistsState(changedAt = mapOf(a to 5000)), mapOf("one" to Blocked("One", a)), Listing(listOf(artist(b)), "t"), whole = true)
        assertEquals(setOf(b), plan.block)
        assertEquals(listOf(Entry(ArtistSync.ARTIST + a, addedAt = 5)), plan.send)
        assertEquals(setOf(a, b), plan.agreed.keys)
        assertTrue(plan.allow.isEmpty())
    }

    @Test
    fun anArtistAllowedOnOneSideLeavesTheOther() {
        val both = ArtistsState(token = "t", agreed = mapOf(a to "one", b to "two"))
        val held = mapOf("one" to Blocked("One", a), "two" to Blocked("Two", b))
        val there = ArtistSync.plan(both, held, Listing(listOf(artist(a, removed = true)), "u"), whole = false)
        assertEquals(setOf(a), there.allow)
        assertEquals(setOf(b), there.agreed.keys)
        assertTrue(there.send.isEmpty())
        val here = ArtistSync.plan(both.copy(changedAt = mapOf(a to 7000)), held - "one", Listing(emptyList(), "u"), whole = false)
        assertEquals(listOf(Entry(ArtistSync.ARTIST + a, addedAt = 7, removed = true)), here.send)
        assertTrue(here.allow.isEmpty() && here.block.isEmpty())
    }

    @Test
    fun ofTwoChangesOfAnArtistTheLaterOneCounts() {
        val state = ArtistsState(token = "t", agreed = mapOf(a to "one"), changedAt = mapOf(a to 10_000))
        // Allowed here at 10. Blocked again elsewhere at 8, then at 12.
        assertEquals(emptySet<String>(), ArtistSync.plan(state, emptyMap(), Listing(listOf(artist(a, 8)), "u"), whole = false).block)
        assertEquals(setOf(a), ArtistSync.plan(state, emptyMap(), Listing(listOf(artist(a, 12)), "u"), whole = false).block)
    }

    @Test
    fun onlyWhatTheListenerChangedIsTold() {
        // Blocked in a list made earlier.
        val old = ArtistSync.plan(ArtistsState(), mapOf("one" to Blocked("One", a)), Listing(emptyList(), "t"), whole = true)
        assertTrue(old.send.isEmpty() && old.allow.isEmpty() && old.block.isEmpty() && old.agreed.isEmpty())
        // A backup without the artist was restored: the account still blocks it, and so does the phone again.
        val restored = ArtistSync.plan(ArtistsState(token = "t", agreed = mapOf(a to "one")), emptyMap(), Listing(emptyList(), "u"), whole = false)
        assertEquals(setOf(a), restored.block)
        assertTrue(restored.send.isEmpty())
        assertEquals(setOf(a), restored.agreed.keys)
    }

    @Test
    fun anArtistKnownByNameOnlyStaysOnThePhone() {
        val plan = ArtistSync.plan(ArtistsState(), mapOf("one" to Blocked("One", "")), Listing(emptyList(), "t"), whole = true)
        assertTrue(plan.send.isEmpty() && plan.allow.isEmpty() && plan.block.isEmpty())
    }
}
