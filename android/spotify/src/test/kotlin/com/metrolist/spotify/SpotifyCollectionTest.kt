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

package com.metrolist.spotify

import com.metrolist.spotify.SpotifyCollection.Entry
import com.metrolist.spotify.SpotifyCollection.Page
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The requests and answers of the collection's sets, built here as the service sends them. */
class SpotifyCollectionTest {
    private fun m(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()

    private val song = "spotify:track:3zOYmiNOuyDL0ClxJcEJ0T"
    private val list = "spotify:playlist:37i9dQZEVXcQ9COmYvdajy"

    @Test
    fun aPageIsAskedForWithItsToken() {
        assertArrayEquals(
            m { string(1, "me"); string(2, "artistban"); varint(4, 300) },
            SpotifyCollection.pageRequest("me", SpotifyCollection.ARTISTS, ""),
        )
        assertArrayEquals(
            m { string(1, "me"); string(2, "artistban"); string(3, "more"); varint(4, 300) },
            SpotifyCollection.pageRequest("me", SpotifyCollection.ARTISTS, "more"),
        )
    }

    @Test
    fun aPageIsReadWithTheListOfEachSong() {
        val page = SpotifyCollection.readPage(
            m {
                bytes(1, m { string(1, song); varint(2, 1_798_000_000); string(4, list); bytes(5, m { bytes(1001, m { varint(1, 1) }) }) })
                bytes(1, m { varint(2, 5) }) // An entry without an address is left out.
                string(2, "more")
                string(3, "1798000000123")
                varint(9, 7) // A field of a later version is passed over.
            },
        )
        assertEquals(listOf(Entry(song, list, 1_798_000_000)), page.entries)
        assertEquals("more", page.next)
        assertEquals("1798000000123", page.token)
    }

    @Test
    fun aHiddenSongIsWrittenWithItsListAndTakenOutWithoutData() {
        val expected = m {
            string(1, "me")
            string(2, "playcontextbans")
            bytes(3, m { string(1, song); varint(2, 9); string(4, list); bytes(5, m { bytes(1001, m { varint(1, 1) }) }) })
            bytes(3, m { string(1, song); varint(2, 10); varint(3, 1); string(4, list) })
            string(4, "id")
        }
        val entries = listOf(Entry(song, list, 9), Entry(song, list, 10, removed = true))
        assertArrayEquals(expected, SpotifyCollection.writeRequest("me", SpotifyCollection.HIDDEN, entries, "id"))
    }

    @Test
    fun aSnoozeKeepsItsEndAndItsList() {
        val entry = Entry(song, addedAt = 9, until = 1_800_000_000, snoozedIn = list)
        val expected = m {
            string(1, "me")
            string(2, "snoozedrecs")
            bytes(3, m {
                string(1, song)
                varint(2, 9)
                bytes(5, m { bytes(1005, m { bytes(1, m { varint(1, 1_800_000_000) }); string(2, list) }) })
            })
            string(4, "id")
        }
        val request = SpotifyCollection.writeRequest("me", SpotifyCollection.SNOOZED, listOf(entry), "id")
        assertArrayEquals(expected, request)

        val item = ProtoReader(request).run { while (next() && field != 3) skip(); bytes() }
        assertEquals(listOf(entry), SpotifyCollection.readPage(m { bytes(1, item) }).entries)
    }

    @Test
    fun changesNameWhatWasTakenOut() {
        assertArrayEquals(
            m { string(1, "me"); string(2, "ignoreinrecs"); string(3, "1798000000123") },
            SpotifyCollection.deltaRequest("me", SpotifyCollection.TASTE, "1798000000123"),
        )
        val delta = SpotifyCollection.readDelta(
            m { varint(1, 1); bytes(2, m { string(1, song); varint(3, 1) }); string(3, "1798000000456") },
        )
        assertEquals(listOf(Entry(song, removed = true)), delta?.entries)
        assertEquals("1798000000456", delta?.token)
    }

    @Test
    fun withoutChangesTheWholeSetIsNeeded() {
        assertNull(SpotifyCollection.readDelta(m { varint(1, 0); string(3, "1798000000456") }))
        assertNull(SpotifyCollection.readDelta(ByteArray(0)))
    }

    @Test
    fun pagesThatNameEachOtherAreReadOnce() = runBlocking {
        val asked = ArrayList<String>()
        val all = SpotifyCollection.everyPage(SpotifyCollection.HIDDEN) { next ->
            asked += next
            Page(listOf(Entry(song + asked.size, list)), if (next == "a") "b" else "a", if (next == "") "7" else "")
        }
        assertEquals(listOf("", "a", "b"), asked)
        assertEquals(3, all.entries.size)
        assertEquals("7", all.token)
    }

    /** The id of the listener can be asked for over the network, and another account sign in meanwhile. */
    @Test
    fun nothingIsSentForAnAccountThatWasLeft() = runBlocking {
        val hooks = Spotify.hooks
        val sent = ArrayList<String>()
        var next: String? = "second"
        try {
            Spotify.hooks = object : SpotifyHooks {
                override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject {
                    next?.let { Spotify.accessToken = it }
                    return Json.parseToJsonElement("""{"data":{"me":{"profile":{"uri":"spotify:user:someone","name":"Someone"}}}}""").jsonObject
                }

                override fun networkAllowed(): Boolean {
                    sent += Spotify.accessToken.orEmpty()
                    return false
                }
            }
            suspend fun write(current: Boolean): Result<Unit> {
                Spotify.accessToken = null
                Spotify.accessToken = "first"
                return SpotifyCollection.write(SpotifyCollection.HIDDEN, listOf(Entry(song, list, 9)), "id") { current }
            }
            assertEquals(401, (write(current = true).exceptionOrNull() as? Spotify.SpotifyException)?.statusCode)
            next = null
            assertEquals(401, (write(current = false).exceptionOrNull() as? Spotify.SpotifyException)?.statusCode)
            assertEquals(emptyList<String>(), sent)
            write(current = true)
            assertEquals("the same account is asked", "first", sent.firstOrNull())
        } finally {
            Spotify.hooks = SpotifyHooks.None
            Spotify.accessToken = null
            Spotify.hooks = hooks
        }
    }
}
