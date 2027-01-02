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
import androidx.compose.runtime.saveable.SaverScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.SourceLanguageTables
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks filtering, ordering, summary text and state saving in [EpisodeChoice]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeChoiceTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val saverScope = SaverScope { true }

    private fun episode(id: String, show: String, date: String, video: Boolean = false) = EpisodeInfo(
        id = id,
        title = id,
        description = "",
        durationMs = 100_000L,
        releaseDate = date,
        cover = "",
        showId = "show-$show",
        showName = show,
        explicit = false,
        playable = true,
        song = SongsModel(id.hashCode(), id, show, show, "", "episode:$id"),
        video = video,
    )

    @Test
    fun keptRoundTripsAndFallsBackOnDamagedText() {
        val choices = listOf(
            EpisodeChoice(),
            EpisodeChoice(setOf(EpisodeSieve.VIDEO, EpisodeSieve.NOT_STARTED), EpisodeOrder.SHOW, turned = true),
            EpisodeChoice(setOf(EpisodeSieve.DOWNLOADED, EpisodeSieve.IN_PROGRESS), EpisodeOrder.ADDED, turned = false),
        )
        for (choice in choices) {
            val saved = with(EpisodeChoice.Kept) { saverScope.save(choice) }!!
            assertEquals(choice, EpisodeChoice.Kept.restore(saved))
        }
        assertEquals(EpisodeChoice(emptySet(), EpisodeOrder.RELEASED, false), EpisodeChoice.Kept.restore("UNKNOWN maybe BOGUS"))
        assertEquals(EpisodeChoice(emptySet(), EpisodeOrder.RELEASED, false), EpisodeChoice.Kept.restore(""))
    }

    @Test
    fun videoSieveOrdersAndTurnedDirection() {
        val episodes = listOf(
            episode("first", "beta", "2026-12-20T00:00:00Z", video = true),
            episode("second", "Alpha", "2026-12-25T00:00:00Z", video = false),
            episode("third", "gamma", "2026-12-22T00:00:00Z", video = true),
        )
        val progress = mapOf(
            "first" to PodcastProgress.Entry(50_000L, 100_000L, played = false, updatedAt = 1L),
            "third" to PodcastProgress.Entry(100_000L, 100_000L, played = true, updatedAt = 2L),
        )

        // VIDEO alone keeps both video episodes; combined with IN_PROGRESS narrows to the unplayed/started one.
        assertEquals(listOf("third", "first"), EpisodeChoice(setOf(EpisodeSieve.VIDEO)).of(episodes, progress, emptySet()).map { it.id })
        assertEquals(listOf("first"), EpisodeChoice(setOf(EpisodeSieve.VIDEO, EpisodeSieve.IN_PROGRESS)).of(episodes, progress, emptySet()).map { it.id })

        // ADDED keeps input order, RELEASED sorts newest first, SHOW sorts case-insensitively.
        assertEquals(listOf("first", "second", "third"), EpisodeChoice(order = EpisodeOrder.ADDED).of(episodes, emptyMap(), emptySet()).map { it.id })
        assertEquals(listOf("third", "second", "first"), EpisodeChoice(order = EpisodeOrder.ADDED, turned = true).of(episodes, emptyMap(), emptySet()).map { it.id })
        assertEquals(listOf("second", "third", "first"), EpisodeChoice(order = EpisodeOrder.RELEASED).of(episodes, emptyMap(), emptySet()).map { it.id })
        assertEquals(listOf("first", "third", "second"), EpisodeChoice(order = EpisodeOrder.RELEASED, turned = true).of(episodes, emptyMap(), emptySet()).map { it.id })
        assertEquals(listOf("second", "first", "third"), EpisodeChoice(order = EpisodeOrder.SHOW).of(episodes, emptyMap(), emptySet()).map { it.id })
        assertEquals(listOf("third", "first", "second"), EpisodeChoice(order = EpisodeOrder.SHOW, turned = true).of(episodes, emptyMap(), emptySet()).map { it.id })
    }

    @Test
    fun lineListsSievesInEnumOrderAndFollowsLanguage() {
        assertEquals("All • Release date", EpisodeChoice().line)
        // Enum order puts NOT_STARTED before VIDEO regardless of set order.
        val mixed = EpisodeChoice(linkedSetOf(EpisodeSieve.VIDEO, EpisodeSieve.NOT_STARTED), EpisodeOrder.SHOW)
        assertEquals("Not started, Video • Show name", mixed.line)

        SourceLanguageTables.inLanguage(app, "de") {
            assertEquals("Alle • Name der Show", EpisodeChoice(order = EpisodeOrder.SHOW).line)
            assertEquals("Nicht gestartet, Video • Name der Show", mixed.line)
        }
    }
}
