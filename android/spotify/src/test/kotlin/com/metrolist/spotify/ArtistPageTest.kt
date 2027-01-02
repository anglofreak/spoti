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

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an artist's page is made of, read from an answer in the form that the catalog sends. */
class ArtistPageTest {
    @After
    fun putBack() {
        Spotify.hooks = SpotifyHooks.None
    }

    private fun page(artist: String): SpotifyArtistOverview = runBlocking {
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject =
                Json.parseToJsonElement("""{"data":{"artistUnion":$artist}}""").jsonObject

            override fun networkAllowed(): Boolean = false
        }
        Spotify.artistOverview("a1").getOrThrow()
    }

    private fun release(id: String, type: String, year: Int, month: Int = 1, day: Int = 1, precision: String = "DAY") =
        """{"uri":"spotify:album:$id","name":"$id","type":"$type","tracks":{"totalCount":3},
            "date":{"year":$year,"month":$month,"day":$day,"precision":"$precision"}}"""

    @Test
    fun theLatestReleaseStandsBeforeThePopularOnesAndOnlyOnce() {
        val artist = page(
            """{"discography":{"latest":${release("live", "ALBUM", 2026, 12, 11)},
                "popularReleasesAlbums":{"items":[${release("hit", "ALBUM", 2015)},${release("live", "ALBUM", 2026, 12, 11)},${release("short", "EP", 2019)}]},
                "singles":{"items":[{"releases":{"items":[${release("song", "SINGLE", 2025, 3, 2)}]}},{"releases":{"items":[${release("short", "EP", 2019)}]}}]}}}""",
        )
        assertEquals(listOf("live", "hit", "short"), artist.leadingReleases.map { it.id })
        assertEquals("live", artist.latestReleaseId)
        assertEquals("2026-12-11", artist.leadingReleases.first().releaseDate)
        assertEquals("Newest first, with the kind each release names", listOf("song" to "single", "short" to "ep"), artist.popularReleases.map { it.id to it.albumType })
    }

    @Test
    fun aDateIsAsExactAsTheAnswerSays() {
        val releases = page(
            """{"discography":{"popularReleasesAlbums":{"items":[${release("y", "ALBUM", 1999, precision = "YEAR")},
                ${release("m", "ALBUM", 2001, 5, precision = "MONTH")},{"uri":"spotify:album:n","date":{}}]}}}""",
        ).leadingReleases
        assertEquals(listOf("1999", "2001-05", null), releases.map { it.releaseDate })
    }

    @Test
    fun onlyTheNewFieldSaysThatAnArtistIsVerified() {
        assertTrue(page("""{"onPlatformReputationTrait":{"verification":{"isVerified":true}}}""").verified)
        assertFalse(page("""{"profile":{"name":"A","verified":true},"onPlatformReputationTrait":{"verification":{"isVerified":false}}}""").verified)
        assertFalse(page("""{"profile":{"name":"A","verified":true}}""").verified)
    }

    @Test
    fun concertsAndPlaylistsAreReadAndDamagedOnesLeftOut() {
        val artist = page(
            """{"profile":{"playlistsV2":{"items":[{"data":{"uri":"spotify:playlist:p1","name":"Mine ","description":"","ownerV2":{"data":{"name":"Singer"}}}},{"data":{}}]},
                  "biography":{"text":"Text","type":"AUTOBIOGRAPHY"}},
                "relatedContent":{"featuringV2":{"items":[{"data":{"uri":"spotify:playlist:p2","name":"This Is","description":"The essential &amp; best",
                  "images":{"items":[{"sources":[{"url":"cover"}]}]}}},null]}},
                "goods":{"concerts":{"totalCount":14,"items":[{"data":{"uri":"spotify:concert:c1","title":"Tour","startDateIsoString":"2027-04-11T17:00+10:00",
                  "location":{"city":"Aireys Inlet","name":"Aireys Pub"}}},{"data":{"uri":"spotify:concert:c2"}}]}},
                "stats":{"worldRank":155,"followers":27172618},
                "visuals":{"avatarImage":{"extractedColors":{"colorRaw":{"hex":"#E03828"}}},
                  "gallery":{"items":[{"sources":[{"url":"small","width":100},{"url":"large","width":640}]},{"sources":[]},{"sources":[{"url":"two"}]}]}}}""",
        )
        assertEquals(listOf("Mine"), artist.ownPlaylists.map { it.name })
        assertEquals("Singer", artist.ownPlaylists.single().owner?.displayName)
        assertNull(artist.ownPlaylists.single().description)
        assertEquals("The essential & best", artist.featuring.single().description)
        assertEquals(SpotifyConcert("c1", "Tour", "2027-04-11T17:00+10:00", "Aireys Inlet", "Aireys Pub"), artist.concerts.single())
        assertEquals(14, artist.concertCount)
        assertEquals(155, artist.worldRank)
        assertEquals(27172618L, artist.followers)
        assertEquals("#E03828", artist.avatarColor)
        assertEquals(listOf("large", "two"), artist.gallery)
        assertTrue(artist.ownBiography)
    }

    @Test
    fun anArtistWithoutAnyOfItHasAPlainPage() {
        val artist = page("""{"profile":{"name":"Nobody"},"stats":{"worldRank":0,"monthlyListeners":1}}""")
        assertNull(artist.worldRank)
        assertNull(artist.latestReleaseId)
        assertEquals(0, artist.concertCount)
        assertEquals(1L, artist.monthlyListeners)
        assertTrue(artist.leadingReleases.isEmpty() && artist.featuring.isEmpty() && artist.concerts.isEmpty() && artist.gallery.isEmpty())
    }
}
