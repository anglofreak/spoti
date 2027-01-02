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
package com.music.spotui.ui.screens

import com.metrolist.spotify.models.SpotifyHomeChip
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests how the home filter chips are matched to the feed's own chips. */
class HomeFacetsTest {
    @Test
    fun chipsAreMatchedByTheirLabels() {
        HomeFacets.rememberChips(
            listOf(SpotifyHomeChip("chip-music", "Music"), SpotifyHomeChip("chip-pod", "Podcasts & Shows")),
        )
        assertTrue(HomeFacets.hasChip(HomeFacet.MUSIC))
        assertTrue(HomeFacets.hasChip(HomeFacet.PODCASTS))
        assertFalse(HomeFacets.hasChip(HomeFacet.AUDIOBOOKS))
    }

    @Test
    fun translatedLabelsAreMatched() {
        HomeFacets.rememberChips(listOf(SpotifyHomeChip("a", "Hörbücher"), SpotifyHomeChip("b", "Música")))
        assertTrue(HomeFacets.hasChip(HomeFacet.AUDIOBOOKS))
        assertTrue(HomeFacets.hasChip(HomeFacet.MUSIC))
    }

    @Test
    fun followingBelongsToTheChipItStandsIn() {
        HomeFacets.rememberChips(
            listOf(
                SpotifyHomeChip("music-chip", "Music"),
                SpotifyHomeChip("music-following-chip", "Following", parent = "music-chip"),
                SpotifyHomeChip("podcasts-chip", "Podcasts"),
            ),
        )
        assertTrue(HomeFacets.hasFollowing(HomeFacet.MUSIC))
        assertFalse(HomeFacets.hasFollowing(HomeFacet.PODCASTS))
        assertFalse(HomeFacets.hasFollowing(HomeFacet.AUDIOBOOKS))
    }

    @Test
    fun aChipInsideAnotherIsNoFilterOfItsOwn() {
        HomeFacets.rememberChips(listOf(SpotifyHomeChip("x", "Shows"), SpotifyHomeChip("y", "Music podcasts", parent = "x")))
        assertFalse(HomeFacets.hasChip(HomeFacet.MUSIC))
        assertFalse(HomeFacets.hasFollowing(HomeFacet.MUSIC))
    }

    @Test
    fun episodeListsWithTheSameHeadingAreOne() {
        fun episode(n: Int) = FacetItem.Episode("e$n", "Episode $n", "Show", "c$n", 1L, "", true, SongsModel())
        val show = FacetItem.Show("s", "Show", "Publisher", "c", audiobook = false)
        val joined = HomeFacets.joined(
            listOf(
                FacetSection("Episodes to try", listOf(episode(1))),
                FacetSection("Shows to try", listOf(show)),
                FacetSection("Nothing", emptyList()),
                FacetSection("Episodes to try", listOf(episode(2), episode(1))),
                FacetSection("Shows to try", listOf(show.copy(id = "t", name = "Other"))),
            ),
        )
        assertEquals(listOf("Episodes to try", "Shows to try", "Shows to try"), joined.map { it.title })
        assertEquals(listOf("Episode 1", "Episode 2"), joined.first().items.map { it.name })
    }

    @Test
    fun anEmptyResponseKeepsTheKnownChips() {
        HomeFacets.rememberChips(listOf(SpotifyHomeChip("p", "Podcasts")))
        HomeFacets.rememberChips(emptyList())
        assertTrue(HomeFacets.hasChip(HomeFacet.PODCASTS))
    }

    @Test
    fun feedRowsGroupsConsecutiveEpisodeCardsAndDropsDuplicateCards() {
        fun ep(id: String) = FacetItem.Episode(id, "Episode $id", "Show", "c$id", 60_000L, "", true, SongsModel())
        val showRow = FacetSection("Shows", listOf(FacetItem.Show("s1", "Show", "Pub", "c", audiobook = false)))
        val twoCard = FacetSection("Two", listOf(ep("x1"), ep("x2")), card = true)
        val sections = listOf(
            FacetSection("Pick 1", listOf(ep("e1")), card = true),
            FacetSection("Pick 2", listOf(ep("e2")), card = true),
            FacetSection("Duplicate", listOf(ep("e1")), card = true),
            showRow,
            FacetSection("Again", listOf(ep("e2")), card = true),
            twoCard,
            FacetSection("Pick 3", listOf(ep("e3")), card = true),
        )
        val rows = feedRows(sections)
        assertEquals(4, rows.size)
        // First group: e1 and e2 (duplicate e1 skipped).
        assertEquals(null, rows[0].section)
        assertEquals(listOf("e1", "e2"), rows[0].cards.map { it.episode.id })
        assertEquals(listOf("Pick 1", "Pick 2"), rows[0].cards.map { it.title })
        // Regular show row.
        assertEquals(showRow, rows[1].section)
        assertTrue(rows[1].cards.isEmpty())
        // Duplicate card e2 after showRow produces no empty card group; two-item card section stays a regular section.
        assertEquals(twoCard, rows[2].section)
        // Trailing card flushed at the end.
        assertEquals(null, rows[3].section)
        assertEquals(listOf("e3"), rows[3].cards.map { it.episode.id })

        assertTrue(feedRows(emptyList()).isEmpty())
    }
}
