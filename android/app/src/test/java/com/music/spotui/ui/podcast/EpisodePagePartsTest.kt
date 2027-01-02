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
import com.music.spotui.podcast.npv.TranscriptLine
import com.music.spotui.stream.SourceLanguageTables
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The texts and places that the pages of an episode work out by themselves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodePagePartsTest {
    private val now = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()

    @Test
    fun theAgeOfACommentIsWrittenOut() {
        assertEquals("5 minutes ago", agoText("2026-12-13T11:55:00Z", now))
        assertEquals("3 hours ago", agoText("2026-12-13T09:00:00Z", now))
        assertEquals("2 days ago", agoText("2026-12-11T12:00:00Z", now))
        assertEquals("2 weeks ago", agoText("2026-11-29T12:00:00Z", now))
        assertEquals("1 month ago", agoText("2026-11-07T12:00:00Z", now))
        assertEquals("1 year ago", agoText("2025-12-01T12:00:00Z", now))
        assertEquals("now", agoText("2026-12-13T12:00:20Z", now))
        assertEquals("", agoText("garbage", now))
    }

    @Test
    fun theAgeOfACommentFollowsTheAppsLanguage() {
        SourceLanguageTables.inLanguage(RuntimeEnvironment.getApplication(), "de") {
            assertEquals("vor 3 Stunden", agoText("2026-12-13T09:00:00Z", now))
        }
    }

    @Test
    fun aTranscriptNamesTheTimeEveryTwentySeconds() {
        val lines = listOf(0L, 4_000L, 19_999L, 20_000L, 33_000L, 41_000L, 90_000L).map { TranscriptLine(it, "x") }
        assertEquals(setOf(0, 3, 5, 6), stampedLines(lines))
        assertEquals(emptySet<Int>(), stampedLines(emptyList()))
    }

    @Test
    fun speedsAreWrittenShort() {
        assertEquals("1×", speedLabel(1f))
        assertEquals("1.5×", speedLabel(1.5f))
        assertEquals("1.25×", speedLabel(1.25f))
        assertEquals("0.8×", speedLabel(0.8f))
        assertEquals(0.5f, speedAt(0), 0f)
        assertEquals(1f, speedAt(10), 0f)
        assertEquals(3.5f, speedAt(60), 0f)
    }

    @Test
    fun ratingsAreShortened() {
        assertEquals("4.8 (4.6K)", ratingText(4.84, 4_612))
        assertEquals("4.0 (12)", ratingText(4.0, 12))
        assertEquals("4.5", ratingText(4.5, 0))
        assertEquals("4.9 (1M)", ratingText(4.9, 999_999))
        assertEquals("4.9 (1.3M)", ratingText(4.9, 1_290_000))
    }
}
