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

package com.music.spotui.ui.podcast

import android.app.Application
import com.metrolist.spotify.models.SpotifyBrowseCard
import com.metrolist.spotify.models.SpotifyBrowsePage
import com.metrolist.spotify.models.SpotifyBrowseSection
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyHomeFeedSection
import com.music.spotui.data.api.BrowseTileImages
import com.music.spotui.ui.screens.FacetItem
import com.music.spotui.ui.screens.browseCategories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Checks which look each part of a page of "Browse" gets, and how its long list is read on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrowsePagesTest {
    private fun show(id: String) = SpotifyHomeFeedItem.Show("spotify:show:$id", id, "Show $id", "Studio", null, audiobook = false)

    private fun episode(id: String) = SpotifyHomeFeedItem.Episode("spotify:episode:$id", SpotifyEpisodeDetails(id = id, name = "Episode $id", uri = "spotify:episode:$id"))

    private fun episodes(uri: String, ids: IntRange) = SpotifyBrowseSection(uri, uri, ids.map { episode("$uri$it") }, total = ids.count(), read = ids.count())

    private fun card(name: String) = SpotifyBrowseCard("spotify:page:$name", name, "#112233", "picture")

    private fun kinds(parts: List<BrowsePart>) = parts.map { it::class.simpleName }

    @Test
    fun aSectionOfVideosHasCardsThatPlayAndOneWithSomeSoundOnlyIsAShelf() {
        val page = SpotifyBrowsePage("Comedy", sections = listOf(episodes("v", 1..8), episodes("s", 1..5)))
        val parts = browseParts(page, videos = (1..7).map { "v$it" }.toSet() + (1..4).map { "s$it" }, wide = mapOf("spotify:episode:v1" to "wide"), charts = null)
        assertEquals(listOf("Videos", "Shelf"), kinds(parts))
        val cards = (parts.first() as BrowsePart.Videos).cards.map { it.episode }
        assertEquals("wide", cards.first().wide)
        assertTrue(cards.first().video)
        assertFalse(cards.last().video)
    }

    @Test
    fun everyPageBelongsToATileOfSearch() {
        assertEquals(emptySet<String>(), BrowsePages.OF_QUERY.keys - browseCategories.map { it.third }.toSet())
        assertEquals(emptySet<String>(), BrowsePages.OF_QUERY.keys - BrowseTileImages.queries.toSet())
    }

    @Test
    fun onlyPersonalPlaylistsOfHomeAreTaken() {
        fun playlist(id: String) = SpotifyHomeFeedItem.Playlist("spotify:playlist:$id", id, id, null, null, 0, null, null, null)
        val (mix, other) = listOf("37i9dQZF1E4mix", "0someoneElse").map(::playlist)
        val home = listOf(
            SpotifyHomeFeedSection("s1", "Your top mixes", "", 2, listOf(mix, other)),
            SpotifyHomeFeedSection("s2", "Popular", "", 1, listOf(other)),
        )
        assertEquals(listOf("Your top mixes" to listOf(mix)), BrowsePages.personal(home).map { it.title to it.items })
    }

    @Test
    fun theChartsHaveTheSecondPlaceAmongTheTiles() {
        val tiles = SpotifyBrowseSection("tiles", "Categories", pages = listOf(card("a"), card("b")), total = 2, read = 2)
        val all = SpotifyBrowseSection("related", pages = listOf(card("All")), total = 1, read = 1, link = true)
        val parts = browseParts(SpotifyBrowsePage("Podcasts", sections = listOf(tiles, all)), emptySet(), emptyMap(), card("charts"))
        assertEquals(listOf("Tiles", "Link"), kinds(parts))
        assertEquals(listOf("a", "charts", "b"), (parts.first() as BrowsePart.Tiles).pages.map { it.name })
        assertEquals(listOf("Names", "Names"), kinds(browseParts(SpotifyBrowsePage("All", sections = listOf(tiles, tiles.copy(uri = "more"))), emptySet(), emptyMap(), null)))
    }

    @Test
    fun aShowOnAShelfNamesItsSubjects() {
        val page = SpotifyBrowsePage("x", sections = listOf(SpotifyBrowseSection("a", "A", listOf(show("1"), show("2")), total = 2, read = 2)))
        val topics = mapOf("spotify:show:1" to listOf("Education", "Kids & Family"))
        val shelf = browseParts(page, emptySet(), emptyMap(), null, topics).single() as BrowsePart.Shelf
        assertEquals(listOf("Education \u2022 Kids & Family", ""), shelf.items.map { (it as FacetItem.Show).topics })
    }

    @Test
    fun onlyTheLastListOfShowsGoesOnBelow() {
        val long = SpotifyBrowseSection("long", "Popular", listOf(show("1")), total = 1000, read = 1)
        assertEquals(listOf("Shelf", "Grid"), kinds(browseParts(SpotifyBrowsePage("x", sections = listOf(long.copy(uri = "first"), long)), emptySet(), emptyMap(), null)))
        assertEquals(listOf("Shelf"), kinds(browseParts(SpotifyBrowsePage("x", sections = listOf(long.copy(total = 1))), emptySet(), emptyMap(), null)))
    }

    private inner class Source : BrowseSource {
        val asked = ArrayList<Int>()
        var fails = true

        override suspend fun page(uri: String): Result<SpotifyBrowsePage> {
            if (fails) return Result.failure(IllegalStateException("offline"))
            return Result.success(SpotifyBrowsePage("Comedy", sections = listOf(SpotifyBrowseSection("long", "Popular", listOf(show("1"), show("2")), total = 5, read = 2))))
        }

        override suspend fun topics(shows: List<String>) = mapOf("spotify:show:1" to listOf("Comedy", "Sports"))

        override suspend fun more(section: String, offset: Int): Result<SpotifyBrowseSection> {
            asked += offset
            if (fails) return Result.failure(IllegalStateException("offline"))
            // The service repeats a show at times, and one of the rows is not a show.
            return Result.success(SpotifyBrowseSection(section, items = if (offset == 2) listOf(show("2"), show("3")) else emptyList(), total = 5, read = if (offset == 2) 3 else 0))
        }

        override suspend fun videos(episodes: List<String>) = emptySet<String>()
        override suspend fun pictures(episodes: List<String>) = emptyMap<String, String>()
        override suspend fun charts(): SpotifyBrowseCard? = null
    }

    @Test
    fun aPageIsReadAgainAfterAFailureAndItsListToTheEnd() {
        val source = Source()
        val model = BrowseModel("spotify:page:comedy", source)
        model.load()
        ShadowLooper.idleMainLooper()
        assertTrue(model.failed)

        source.fails = false
        model.load()
        ShadowLooper.idleMainLooper()
        assertFalse(model.failed)
        assertEquals("Comedy", model.page?.title)
        val grid = model.parts.single() as BrowsePart.Grid
        assertEquals(listOf("1", "2"), model.grid.map { it.id })

        source.fails = true
        model.more(grid)
        ShadowLooper.idleMainLooper()
        source.fails = false
        model.more(grid)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("1", "2", "3"), model.grid.map { it.id })
        model.more(grid)
        ShadowLooper.idleMainLooper()
        assertEquals("the end was reached", listOf(2, 2), source.asked)
    }
}
