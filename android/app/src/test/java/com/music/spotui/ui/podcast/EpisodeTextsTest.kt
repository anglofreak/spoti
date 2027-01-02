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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.stream.SourceLanguageTables
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks episode age formatting and "Your Episodes" item-and-duration summaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeTextsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val now = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()

    private fun episode(id: String, durationMs: Long) = EpisodeInfo(
        id = id, title = id, description = "", durationMs = durationMs, releaseDate = "", cover = "",
        showId = "s", showName = "Show", explicit = false, playable = true, song = SongsModel(0, id, "", "", "", "episode:$id"),
    )

    @Test
    fun episodeAgeCountsHoursDaysAndWeeksAndNamesTheDayAfterAMonth() {
        assertEquals("3 hours ago", episodeAge("2026-06-15T09:00:00Z", now))
        // Past 24 hours: day name should be relative to the supplied "now" (2026-06-15), not wall-clock today.
        assertEquals("Yesterday", episodeAge("2026-06-14T10:00:00Z", now))
        // A date-only release has no known hour and falls back to its day relative to "now".
        assertEquals("Today", episodeAge("2026-06-15", now))
        // A release at midnight UTC has no known hour and must not report "12 hours ago".
        assertEquals("Today", episodeAge("2026-06-15T00:00:00Z", now))
        assertEquals("4 days ago", episodeAge("2026-06-10T15:00:00Z", now))
        assertEquals("3 weeks ago", episodeAge("2026-05-24T15:00:00Z", now))
        assertEquals("May 14", episodeAge("2026-05-14T15:00:00Z", now))
        assertEquals("", episodeAge("", now))
    }

    @Test
    fun episodeDayIsTheOneTheCatalogNamesAndAWeekdayWithinAWeek() {
        val today = LocalDate.of(2026, 12, 30)
        // The hour makes no difference: west of Greenwich it is still the evening before.
        assertEquals("Today", episodeDay("2026-12-30T04:17:00Z", today))
        assertEquals("Today", episodeDay("2026-12-31T03:00:00Z", today))
        assertEquals("Yesterday", episodeDay("2026-12-29T23:59:00Z", today))
        assertEquals("Mon", episodeDay("2026-12-28T00:00:00Z", today))
        assertEquals("Wed", episodeDay("2026-12-23T18:00:00Z", today))
        assertEquals("Dec 22", episodeDay("2026-12-22T18:00:00Z", today))
        assertEquals("Dec 8, 2025", episodeDay("2025-12-08", today))
        assertEquals("", episodeDay("soon", today))
    }

    @Test
    fun amountCountsEpisodesAndSumsTotalLength() {
        assertEquals("0 items", amount(emptyList()))
        assertEquals("1 item • 30min", amount(listOf(episode("a", 30 * 60_000L))))
        assertEquals("2 items • 1h 30m", amount(listOf(episode("a", 30 * 60_000L), episode("b", 60 * 60_000L))))
        assertEquals("1 item", amount(listOf(episode("a", 0L))))

        SourceLanguageTables.inLanguage(app, "de") {
            assertEquals("1 Element • 30 Min.", amount(listOf(episode("a", 30 * 60_000L))))
            assertEquals("2 Elemente • 1 Std. 30 Min.", amount(listOf(episode("a", 30 * 60_000L), episode("b", 60 * 60_000L))))
        }
    }
}
