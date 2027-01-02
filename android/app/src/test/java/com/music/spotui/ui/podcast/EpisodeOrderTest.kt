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

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks filtering, search query matching and unplayed-first ordering in [episodeRows]. */
class EpisodeOrderTest {
    private fun episode(id: String, title: String = id, description: String = "") = EpisodeInfo(
        id = id, title = title, description = description, durationMs = 60_000L, releaseDate = "", cover = "",
        showId = "s", showName = "Show", explicit = false, playable = true, song = SongsModel(0, id, "", "", "", "episode:$id"),
    )

    private val ePlayed = episode("played", "Morning News", "Daily headlines")
    private val eNew = episode("new", "Deep Space", "About black holes")
    private val eStarted = episode("started", "Space Travel", "Rockets and news")
    private val eZero = episode("zero", "Quiet Hour", "Sleep stories")

    private val all = listOf(ePlayed, eNew, eStarted, eZero)
    private val progress = mapOf(
        "played" to PodcastProgress.Entry(60_000L, 60_000L, played = true, updatedAt = 1L),
        "started" to PodcastProgress.Entry(15_000L, 60_000L, played = false, updatedAt = 2L),
        "zero" to PodcastProgress.Entry(0L, 60_000L, played = false, updatedAt = 3L),
    )
    private val downloaded = setOf("episode:played", "episode:started")

    @Test
    fun filtersEpisodesByDownloadAndProgressState() {
        assertEquals(listOf("played", "new", "started", "zero"), episodeRows(all, progress, downloaded, EpisodeFilter.ALL, EpisodeSort.NEWEST).map { it.id })
        assertEquals(listOf("played", "started"), episodeRows(all, progress, downloaded, EpisodeFilter.DOWNLOADED, EpisodeSort.NEWEST).map { it.id })
        assertEquals(listOf("new", "started", "zero"), episodeRows(all, progress, downloaded, EpisodeFilter.NOT_FINISHED, EpisodeSort.NEWEST).map { it.id })
        assertEquals(listOf("started"), episodeRows(all, progress, downloaded, EpisodeFilter.IN_PROGRESS, EpisodeSort.NEWEST).map { it.id })
    }

    @Test
    fun unplayedFirstOrdersInProgressThenUnplayedThenPlayedKeepingRelativeOrder() {
        assertEquals(
            listOf("started", "new", "zero", "played"),
            episodeRows(all, progress, downloaded, EpisodeFilter.ALL, EpisodeSort.UNPLAYED_FIRST).map { it.id },
        )
    }

    @Test
    fun queryMatchesAllWordsAcrossTitleAndDescriptionIgnoringCase() {
        assertEquals(listOf("started"), episodeRows(all, progress, downloaded, EpisodeFilter.ALL, EpisodeSort.NEWEST, "  SPACE   news ").map { it.id })
        assertEquals(listOf("new", "started"), episodeRows(all, progress, downloaded, EpisodeFilter.ALL, EpisodeSort.NEWEST, "space").map { it.id })
        assertEquals(emptyList<String>(), episodeRows(all, progress, downloaded, EpisodeFilter.ALL, EpisodeSort.NEWEST, "space headlines").map { it.id })
        // Accents make no difference, as in the other find fields.
        val accented = listOf(episode("a", "Beyoncé, live"))
        assertEquals(listOf("a"), episodeRows(accented, emptyMap(), emptySet(), EpisodeFilter.ALL, EpisodeSort.NEWEST, "beyonce").map { it.id })
    }
}
