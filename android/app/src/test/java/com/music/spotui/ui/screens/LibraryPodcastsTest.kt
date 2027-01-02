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

import android.app.Application
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.SourceLanguageTables
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks podcast rows, update dates and how the Library lists shows under "Podcasts" and "All". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryPodcastsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val today = LocalDate.of(2026, 12, 30)

    private fun midday(date: LocalDate): Long =
        date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun show(id: String, name: String, publisher: String = "", audiobook: Boolean = false) =
        ShowInfo(id, name, publisher, "", "", followed = true, audiobook = audiobook)

    private fun clearPins() {
        LibraryPins.ensure(app)
        LibraryPins.pinned.toList().forEach { LibraryPins.forget(app, it) }
    }

    @Before
    fun setUp() = clearPins()

    @After
    fun tearDown() = clearPins()

    @Test
    fun updatedTextNamesTodayYesterdayAndOlderDatesAsTheCatalogDoes() {
        fun at(time: String) = Instant.parse(time).toEpochMilli()

        assertEquals("Updated today", updatedText(at("2026-12-30T02:00:00Z"), today))
        // Tomorrow by the catalog's clock is still today for a listener west of it.
        assertEquals("Updated today", updatedText(at("2026-12-31T01:00:00Z"), today))
        assertEquals("Updated yesterday", updatedText(at("2026-12-29T23:00:00Z"), today))
        assertEquals("Updated Dec 22, 2026", updatedText(at("2026-12-22T12:00:00Z"), today))

        SourceLanguageTables.inLanguage(app, "de") {
            assertEquals("Heute aktualisiert", updatedText(at("2026-12-30T02:00:00Z"), today))
            assertEquals("Gestern aktualisiert", updatedText(at("2026-12-29T23:00:00Z"), today))
        }
    }

    @Test
    fun podcastRowsHeadPodcastsWithNewEpisodesAndFormatSubtitles() {
        assertTrue(podcastRows(emptyList(), emptyMap(), dated = false, today).isEmpty())

        val book = show("b1", "Classic Book", "Press", audiobook = true)
        val booksOnly = podcastRows(listOf(book), mapOf("b1" to midday(today)), dated = false, today)
        assertEquals(listOf("show:b1"), booksOnly.map { it.stableKey })
        assertEquals("Audiobook • Press", booksOnly.single().subtitle)

        val pod1 = show("p1", "Daily Show", "Studio")
        val pod2 = show("p2", "Quiet Show", "")
        val dates = mapOf("p1" to midday(today.minusDays(1)), "b1" to midday(today))

        // Under "All" (dated = false), rows show their kind, while New Episodes uses only podcast dates.
        val undated = podcastRows(listOf(pod1, pod2, book), dates, dated = false, today)
        assertEquals(listOf("new-episodes", "show:p1", "show:p2", "show:b1"), undated.map { it.stableKey })
        assertEquals("Updated yesterday", undated[0].subtitle)
        assertEquals("Podcast • Studio", undated[1].subtitle)
        assertEquals("Podcast", undated[2].subtitle)
        assertEquals("Audiobook • Press", undated[3].subtitle)

        // Under "Podcasts" (dated = true), known dates replace the kind word; unknown dates fall back.
        val dated = podcastRows(listOf(pod1, pod2), mapOf("p1" to midday(today)), dated = true, today)
        assertEquals("Updated today", dated[0].subtitle)
        assertEquals("Updated today • Studio", dated[1].subtitle)
        assertEquals("Podcast", dated[2].subtitle)

        val withoutDates = podcastRows(listOf(pod1), emptyMap(), dated = true, today)
        assertEquals("Podcasts", withoutDates.first().subtitle)
    }

    @Test
    fun customOrderLeavesShowsInTheirSuppliedOrder() {
        val shows = listOf(show("b", "Beta", "Zed"), show("a", "Alpha", "Amy"))
        assertEquals(listOf("b", "a"), sortedShows(shows, LibrarySortOrder.CUSTOM, emptyMap()).map { it.id })
    }

    @Test
    fun podcastsFilterListsYourEpisodesAndPodcastsWithoutDuplicatesAndRespectsPinsAndQuery() {
        val yourEpisodes = LibraryEntry(SavedEpisodes.LIST_ID, "Your Episodes", "Playlist • Me", "", isPlaylist = true)
        val playlist = LibraryEntry("p1", "Mix", "Playlist • Me", "", isPlaylist = true)
        val artist = ArtistsModel("Band", "", "a1")
        val s1 = show("s1", "Science Hour", "Lab")
        val s2 = show("s2", "Comedy Club", "Laughs")
        val rows = podcastRows(listOf(s1, s2), mapOf("s1" to midday(today)), dated = true, today)

        // Filter Podcasts keeps Your Episodes (with its podcasts subtitle) and podcasts, dropping playlists, artists and duplicates.
        val listed = buildLibraryUiItems(
            listOf(playlist, yourEpisodes), listOf(artist), LibraryFilter.PODCASTS, "", LibrarySortOrder.RECENTS,
            podcasts = rows + rows.last(),
        )
        assertEquals(listOf("entry:${SavedEpisodes.LIST_ID}", "new-episodes", "show:s1", "show:s2"), listed.map { it.stableKey })
        assertEquals("Saved & downloaded episodes", listed.first().subtitle)

        // Pins stand first in the saved pin order (togglePin inserts at the head).
        LibraryPins.togglePin(app, rows.first { it.stableKey == "show:s1" })
        LibraryPins.togglePin(app, rows.first { it.stableKey == "show:s2" })
        val pinned = buildLibraryUiItems(
            listOf(yourEpisodes), emptyList(), LibraryFilter.PODCASTS, "", LibrarySortOrder.RECENTS,
            podcasts = rows,
        )
        assertEquals(listOf("show:s2", "show:s1", "entry:${SavedEpisodes.LIST_ID}", "new-episodes"), pinned.map { it.stableKey })

        // Query matches show title, publisher and "New Episodes".
        val byPublisher = buildLibraryUiItems(
            listOf(yourEpisodes), emptyList(), LibraryFilter.PODCASTS, "laughs", LibrarySortOrder.RECENTS,
            podcasts = rows,
        )
        assertEquals(listOf("show:s2"), byPublisher.map { it.stableKey })
        val byNews = buildLibraryUiItems(
            listOf(yourEpisodes), emptyList(), LibraryFilter.PODCASTS, "new episodes", LibrarySortOrder.RECENTS,
            podcasts = rows,
        )
        assertEquals(listOf("new-episodes"), byNews.map { it.stableKey })
    }

    @Test
    fun allFilterIncludesPodcastsWithoutDuplicatesAndSortsThemWithOtherRows() {
        val yourEpisodes = LibraryEntry(SavedEpisodes.LIST_ID, "Your Episodes", "Playlist • Me", "", isPlaylist = true)
        val playlist = LibraryEntry("p1", "Mix", "Playlist • Zara", "", isPlaylist = true)
        val s1 = show("s1", "Beta Pod", "Aaron")
        val s2 = show("s2", "Alpha Pod", "Middle")
        val rows = podcastRows(listOf(s1, s2), emptyMap(), dated = false, today)

        // Under All, Your Episodes carries "Playlist • Saved & downloaded episodes" and duplicate rows are dropped.
        val all = buildLibraryUiItems(
            listOf(yourEpisodes, playlist), emptyList(), LibraryFilter.ALL, "", LibrarySortOrder.ALPHABETICAL,
            podcasts = rows + rows,
        ).filterNot { it.stableKey == "entry:spotishit-dj" }
        assertEquals(all.size, all.map { it.stableKey }.toSet().size)
        assertEquals("Playlist • Saved & downloaded episodes", all.first { it.stableKey == "entry:${SavedEpisodes.LIST_ID}" }.subtitle)
        assertEquals(listOf("Alpha Pod", "Beta Pod", "Mix", "New Episodes", "Your Episodes"), all.map { it.title })

        // Creator sort uses a show's publisher.
        val byCreator = buildLibraryUiItems(
            listOf(playlist), emptyList(), LibraryFilter.ALL, "", LibrarySortOrder.CREATOR,
            podcasts = rows.filterIsInstance<LibraryUiItem.Show>(),
        ).filterNot { it.stableKey == "entry:spotishit-dj" }
        assertEquals(listOf("Beta Pod", "Alpha Pod", "Mix"), byCreator.map { it.title })

        // Pinned podcast rises above unpinned entries under All too.
        LibraryPins.togglePin(app, rows.first { it.stableKey == "show:s2" })
        val pinned = buildLibraryUiItems(
            listOf(playlist), emptyList(), LibraryFilter.ALL, "", LibrarySortOrder.ALPHABETICAL,
            podcasts = rows,
        )
        assertEquals("show:s2", pinned.first().stableKey)
    }
}
