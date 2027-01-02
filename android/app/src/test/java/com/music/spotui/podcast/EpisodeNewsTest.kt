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

package com.music.spotui.podcast

import com.metrolist.spotify.models.SpotifyEpisodeDetails
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which new episodes are picked for notifications or downloads, and which old downloads are pruned. */
class EpisodeNewsTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z").toEpochMilli()

    private fun ep(id: String, showId: String, date: String, playable: Boolean = true) =
        SpotifyEpisodeDetails(id = id, name = id, showId = showId, releaseDate = date, playable = playable)

    @Test
    fun findSelectsFreshPlayableEpisodesWithinAgeAndSlackWindows() {
        val watchedSince = Instant.parse("2026-12-28T12:00:00Z").toEpochMilli()
        val feed = listOf(
            ep("new-both", "s1", "2026-12-29T12:00:00Z"),
            ep("new-both", "s1", "2026-12-29T12:00:00Z"), // duplicate
            ep("within-slack", "s1", "2026-12-28T11:59:30Z"), // 30s before watchedSince -> within 60s slack
            ep("too-early", "s1", "2026-12-28T11:58:00Z"), // before slack
            ep("known-ep", "s1", "2026-12-29T12:00:00Z"),
            ep("unplayable", "s1", "2026-12-29T12:00:00Z", playable = false),
            ep("", "s1", "2026-12-29T12:00:00Z"),
            ep("too-old", "s2", "2026-12-10T12:00:00Z"), // > 14 days old even though s2 watched long ago
            ep("future-ok", "s1", "2026-12-30T12:00:30Z"), // 30s in future -> within slack
            ep("future-far", "s1", "2026-12-30T12:05:00Z"), // past future slack
            ep("undated", "s1", ""),
            ep("unwatched", "s3", "2026-12-29T12:00:00Z"),
        )
        val oldWatch = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
        val tells = mapOf("s1" to watchedSince, "s2" to oldWatch)
        val downloads = mapOf("s1" to Instant.parse("2026-12-29T00:00:00Z").toEpochMilli())

        val found = EpisodeNews.find(
            feed = feed,
            known = setOf("known-ep"),
            now = now,
            tellsSince = { tells[it] ?: 0L },
            downloadsSince = { downloads[it] ?: 0L },
        )

        assertEquals(listOf("new-both", "within-slack", "future-ok"), found.told.map { it.id })
        assertEquals(listOf("new-both", "future-ok"), found.loaded.map { it.id })
    }

    @Test
    fun tooManyDropsOldestBeyondLimitExceptUnfinishedBegunOnes() {
        val episodes = listOf("e1", "e2", "e3", "e4", "e5")
        val progress = mapOf(
            "e1" to PodcastProgress.Entry(60_000L, 60_000L, played = true, updatedAt = 1L),
            "e2" to PodcastProgress.Entry(20_000L, 60_000L, played = false, updatedAt = 2L),
            "e3" to PodcastProgress.Entry(0L, 60_000L, played = false, updatedAt = 3L),
        )
        // Oldest 3 are e1, e2, e3; e2 is in progress so it stays, while e1 (played) and e3 (pos 0) are dropped.
        assertEquals(listOf("e1", "e3"), EpisodeNews.tooMany(episodes, limit = 2) { progress[it] })
        // Within limit nothing is dropped.
        assertTrue(EpisodeNews.tooMany(episodes, limit = 5) { progress[it] }.isEmpty())
        assertTrue(EpisodeNews.tooMany(episodes, limit = 10) { progress[it] }.isEmpty())
    }
}
