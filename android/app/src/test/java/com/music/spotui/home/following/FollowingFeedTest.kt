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
package com.music.spotui.home.following

import android.app.Application
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.library.BlockedArtists
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.Podcasts
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.ui.screens.HomeFacets
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks what "Following" on Home lists, how it is kept for one account, and what happens without an answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FollowingFeedTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val releaseSource = FollowingFeed.releases.source
    private val token = SpotifyTokenProvider.tokenSource
    private val today = LocalDate.of(2026, 12, 30)

    private fun release(id: String, date: String = "2026-12-20T00:00:00Z", artist: String = "Artist", facts: ReleaseFacts? = null) =
        FollowedRelease(id, "Release $id", "single", date, "https://i.example/$id.jpg", listOf(AlbumArtist(artist, "id-$artist")), facts)

    @Before
    fun setUp() {
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        FollowingFeed.clear()
        SpotifySession.changeSession(context, "cookie-a", "")
    }

    @After
    fun tearDown() {
        FollowingFeed.releases.source = releaseSource
        SpotifyTokenProvider.tokenSource = token
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        FollowingFeed.clear()
    }

    @Test
    fun releasesAreNewestFirstOnceAndNeitherOldNorYetToCome() {
        val found = listOf(
            release("old", "2026-10-01"), release("b", "2026-12-01"), release("a", "2026-12-29T00:00:00Z"),
            release("next", "2027-01-08"), release("a", "2026-12-29T00:00:00Z"), release("undated", ""), release("", "2026-12-28"),
        )
        assertEquals(listOf("a", "b"), FollowingFeed.latest(found, today).map { it.id })
    }

    @Test
    fun episodesGoBackSixtyDays() {
        val found = listOf("2026-11-05T10:00:00Z" to "in", "2026-10-20T10:00:00Z" to "out", "2026-12-30T04:00:00Z" to "new", "" to "undated")
            .map { (date, id) -> SpotifyEpisodeDetails(id = id, name = id, releaseDate = date) }
        assertEquals(listOf("new", "in"), FollowingFeed.latestEpisodes(found, today).map { it.id })
    }

    @Test
    fun anAnswerIsKeptAndReadBackWithWhatIsOnTheReleases() = runBlocking {
        val facts = ReleaseFacts(listOf(1, 2), listOf("One", "Two"), explicit = true, previewId = "t1", previewMs = 1000)
        val list = listOf(release("a", facts = facts), release("b"))
        FollowingFeed.releases.source = { list }
        assertEquals(list, FollowingFeed.releases.load(context))
        assertTrue(FollowingFeed.releases.fresh)
        FollowingFeed.clear()
        assertNull(FollowingFeed.releases.cached)
        assertEquals(list, FollowingFeed.releases.restore(context))
    }

    @Test
    fun afterAFollowTheListIsAskedForAgainAndStaysUntilThen() = runBlocking {
        FollowingFeed.releases.source = { listOf(release("a")) }
        FollowingFeed.releases.load(context)
        FollowingFeed.releases.outdate()
        assertFalse(FollowingFeed.releases.fresh)
        assertEquals(listOf("a"), FollowingFeed.releases.cached?.map { it.id })
    }

    @Test
    fun anEmptyAnswerIsSoonAskedForAgain() = runBlocking {
        val soon = System.currentTimeMillis() - 30_000
        FollowingFeed.releases.source = { emptyList() }
        FollowingFeed.releases.load(context)
        assertTrue(FollowingFeed.releases.fresh)
        for ((items, fresh) in listOf(emptyList<FollowedRelease>() to false, listOf(release("a")) to true)) {
            val scope = HomeCache.scope(context)
            HomeCache.persistent(context).saveExtra(scope.key, "home-following-music", FollowingFeed.releases.encode(soon, items))
            FollowingFeed.releases.forget()
            FollowingFeed.releases.restore(context)
            assertEquals(fresh, FollowingFeed.releases.fresh)
        }
    }

    @Test
    fun withoutAnAnswerTheLastOneStays() = runBlocking {
        FollowingFeed.releases.source = { listOf(release("a")) }
        FollowingFeed.releases.load(context)
        FollowingFeed.releases.source = { null }
        assertNull(FollowingFeed.releases.load(context))
        assertEquals(listOf("a"), FollowingFeed.releases.cached?.map { it.id })
        assertEquals(listOf("a"), FollowingFeed.releases.restore(context)?.map { it.id })
    }

    @Test
    fun anEmptyAnswerIsAnAnswer() = runBlocking {
        FollowingFeed.releases.source = { emptyList() }
        assertEquals(emptyList<FollowedRelease>(), FollowingFeed.releases.load(context))
        assertTrue(FollowingFeed.releases.fresh)
        FollowingFeed.clear()
        assertEquals(emptyList<FollowedRelease>(), FollowingFeed.releases.restore(context))
    }

    @Test
    fun anotherAccountSeesNothingOfTheFirst() = runBlocking {
        FollowingFeed.releases.source = { listOf(release("a")) }
        FollowingFeed.releases.load(context)
        SpotifySession.changeSession(context, "cookie-b", "")
        assertNull(FollowingFeed.releases.cached)
        assertNull(FollowingFeed.releases.restore(context))

        // An answer that was asked for before the change is not kept.
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        FollowingFeed.releases.source = {
            asked.complete(Unit)
            answer.await()
            listOf(release("late"))
        }
        val load = async(Dispatchers.IO) { FollowingFeed.releases.load(context) }
        asked.await()
        SpotifySession.changeSession(context, "cookie-a", "")
        answer.complete(Unit)
        assertNull(load.await())
        assertNull(FollowingFeed.releases.cached)
        assertEquals(listOf("a"), FollowingFeed.releases.restore(context)?.map { it.id })
    }

    @Test
    fun cardsThatLearnTheirSongsAtOnceAllKeepThem() = runBlocking {
        val list = List(30) { release("r$it") }
        FollowingFeed.releases.source = { list }
        FollowingFeed.releases.load(context)
        list.map { one ->
            async(Dispatchers.IO) {
                val facts = ReleaseFacts(listOf(1), listOf(one.name), explicit = false, previewId = one.id, previewMs = 1)
                FollowingFeed.releases.edit(context) { all -> all.map { if (it.id == one.id) it.copy(facts = facts) else it } }
            }
        }.awaitAll()
        assertEquals(list.map { it.id }, FollowingFeed.releases.cached!!.map { it.facts?.previewId })
    }

    @Test
    fun withoutAnAccountNothingIsAskedOrKept() = runBlocking {
        FollowingFeed.releases.source = { listOf(release("a")) }
        FollowingFeed.releases.load(context)
        SpotifySession.changeSession(context, "", "")
        assertNull(FollowingFeed.releases.cached)
        assertNull(FollowingFeed.releases.restore(context))
        assertFalse(HomeFacets.hasFollowing(HomeFacet.MUSIC))
        SpotifyTokenProvider.tokenSource = { _, _ -> error("asked for a token") }
        assertNull(releaseSource(context))
    }

    @Test
    fun whatCannotBeReadIsLeftOut() {
        val part = FollowingFeed.releases
        val json = part.encode(5L, listOf(release("a"), release("b")))
        json.getJSONArray("items").put(JSONObject().put("name", "no id")).put("text").put(
            JSONObject().put("id", "c").put("name", "C").put("facts", JSONObject().put("songs", "damaged")),
        )
        assertEquals(listOf("a", "b"), part.decode(json)?.second?.map { it.id })
        assertNull(part.decode(JSONObject()))
        assertNull(part.decode(part.encode(5L, emptyList()).put("version", 9)))
        assertNull(part.decode(JSONObject().put("version", 1).put("items", "text")))
        assertEquals(0, part.decode(JSONObject().put("version", 1).put("items", JSONArray()))?.second?.size)
    }

    @Test
    fun episodesSurviveARoundTrip() {
        val details = SpotifyEpisodeDetails(id = "e", name = "Episode", description = "About", durationMs = 60_000, releaseDate = "2026-12-30T04:00:00Z", showId = "s", showName = "Show", explicit = true)
        val episode = Podcasts.infoOf(context, details)
        val read = FollowingFeed.episodes.decode(FollowingFeed.episodes.encode(1L, listOf(episode)))?.second?.single()
        assertEquals(episode, read)
    }

    @Test
    fun unwantedReleasesAndBlockedArtistsAreLeftOut() {
        val list = listOf(release("a"), release("b", artist = "Other"), release("c"))
        assertEquals(list, wanted(list, emptySet(), emptyMap()))
        val left = wanted(list, setOf("spotify:album:c"), mapOf("other" to BlockedArtists.Blocked("Other", "id-Other")))
        assertEquals(listOf("a"), left.map { it.id })
    }

    @Test
    fun episodesAreFilteredAndSorted() {
        fun episode(id: String, show: String) = Podcasts.infoOf(context, SpotifyEpisodeDetails(id = id, name = id, showName = show, durationMs = 100_000))
        val episodes = listOf(episode("new", "b"), episode("half", "A"), episode("done", "c"))
        PodcastProgress.setPlayed(context, "done", true, 100_000)
        val progress = episodes.associate { it.id to PodcastProgress.entry(context, it.id) } + ("half" to PodcastProgress.Entry(positionMs = 50_000, durationMs = 100_000, played = false, updatedAt = 1L))
        val downloaded = setOf("episode:new", "episode:done")
        fun of(choice: EpisodeChoice) = choice.of(episodes, progress, downloaded).map { it.id }
        assertEquals(listOf("new", "half", "done"), of(EpisodeChoice()))
        assertEquals(listOf("done", "half", "new"), of(EpisodeChoice(turned = true)))
        assertEquals(listOf("half", "new", "done"), of(EpisodeChoice(order = EpisodeOrder.SHOW)))
        assertEquals(listOf("new"), of(EpisodeChoice(setOf(EpisodeSieve.NOT_STARTED))))
        assertEquals(listOf("new", "half"), of(EpisodeChoice(setOf(EpisodeSieve.NOT_STARTED, EpisodeSieve.IN_PROGRESS))))
        assertEquals(listOf("new", "done"), of(EpisodeChoice(setOf(EpisodeSieve.DOWNLOADED))))
        assertEquals(emptyList<String>(), of(EpisodeChoice(setOf(EpisodeSieve.IN_PROGRESS, EpisodeSieve.DOWNLOADED))))
    }

    @Test
    fun agesAreCountedInDaysAndThenInWeeks() {
        assertEquals("Today", releaseAgo("2026-12-30", today))
        assertEquals("6 days ago", releaseAgo("2026-12-24", today))
        assertEquals("1 week ago", releaseAgo("2026-12-17", today))
        assertEquals("2 weeks ago", releaseAgo("2026-12-16", today))
        assertNull(releaseAgo("soon", today))
    }

    @Test
    fun whiteTextIsReadableOnEveryCard() {
        for (hue in 0 until 360 step 15) for (light in listOf(0.05f, 0.5f, 0.98f)) {
            val card = cardColour(Color.hsl(hue.toFloat(), 1f, light))
            val text = Color.White.copy(alpha = 0.7f).compositeOver(card)
            assertTrue("hue $hue", (text.luminance() + 0.05f) / (card.luminance() + 0.05f) > 4.5f)
        }
        assertEquals(PlainCard, cardColour(Color.White))
        assertFalse(cardColour(Color(0xFFB040C0)) == PlainCard)
    }
}
