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

import android.app.Application
import android.content.Context
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyInternalToken
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifySavedEpisode
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.runBlocking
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

/** Checks sorting, played-episode expiry, counts, local edits and settings of "Your Episodes". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedEpisodesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val savedSource = SavedEpisodes.source
    private val savedVideos = SavedEpisodes.videos
    private val tokenSource = SpotifyTokenProvider.tokenSource

    private fun clearPrefs() {
        context.getSharedPreferences("spotishit_your_episodes", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Before
    fun setUp() {
        clearPrefs()
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("tok-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-saved", "")
        SavedEpisodes.list.forget()
    }

    @After
    fun tearDown() {
        SavedEpisodes.source = savedSource
        SavedEpisodes.videos = savedVideos
        SpotifyTokenProvider.tokenSource = tokenSource
        SavedEpisodes.list.forget()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        clearPrefs()
    }

    @Test
    fun newestFirstOrdersByAddedTimeKeepsTiesAndDropsDuplicates() {
        fun row(at: String, id: String) = SpotifySavedEpisode(SpotifyEpisodeDetails(id = id, name = id), at)
        val rows = listOf(
            row("2026-12-20T10:00:00Z", "old"),
            row("2026-12-25T10:00:00Z", "tie-a"),
            row("2026-12-25T10:00:00Z", "tie-b"),
            row("2026-12-30T10:00:00Z", "newest"),
            row("2026-12-10T10:00:00Z", "newest"),
        )
        assertEquals(listOf("newest", "tie-a", "tie-b", "old"), SavedEpisodes.newestFirst(rows).map { it.id })
    }

    @Test
    fun heardOutChecksPlayedFlagAndElapsedDelay() {
        val day = PlayedEpisodes.DAY.afterMs!!
        val now = 10_000_000_000L
        assertFalse(SavedEpisodes.heardOut(null, day, now))
        assertFalse(SavedEpisodes.heardOut(PodcastProgress.Entry(50_000L, 100_000L, played = false, updatedAt = now - day - 1), day, now))
        assertFalse(SavedEpisodes.heardOut(PodcastProgress.Entry(100_000L, 100_000L, played = true, updatedAt = now - day + 1), day, now))
        assertTrue(SavedEpisodes.heardOut(PodcastProgress.Entry(100_000L, 100_000L, played = true, updatedAt = now - day), day, now))
        assertTrue(SavedEpisodes.heardOut(PodcastProgress.Entry(100_000L, 100_000L, played = true, updatedAt = now), 0L, now))
    }

    @Test
    fun countAndChangedFollowTheCachedList() = runBlocking {
        assertNull(SavedEpisodes.count("e1", saved = true))

        SavedEpisodes.source = {
            Result.success(
                SpotifyPaging(
                    listOf(
                        SpotifySavedEpisode(SpotifyEpisodeDetails(id = "e1", name = "One"), "2026-12-30T10:00:00Z"),
                        SpotifySavedEpisode(SpotifyEpisodeDetails(id = "e2", name = "Two"), "2026-12-29T10:00:00Z"),
                    ),
                    total = 2,
                ),
            )
        }
        SavedEpisodes.videos = { Result.success(emptySet()) }
        SavedEpisodes.list.load(context)

        assertEquals(2, SavedEpisodes.count("e1", saved = true))
        assertEquals(1, SavedEpisodes.count("e1", saved = false))
        assertEquals(3, SavedEpisodes.count("e3", saved = true))
        assertEquals(2, SavedEpisodes.count("e3", saved = false))

        val addedBefore = SavedEpisodes.added
        // Removing an episode updates the cached list immediately without marking it stale or bumping added.
        SavedEpisodes.changed(context, "e1", saved = false)
        assertEquals(listOf("e2"), SavedEpisodes.list.cached?.map { it.id })
        assertTrue(SavedEpisodes.list.fresh)
        assertEquals(addedBefore, SavedEpisodes.added)

        // Adding an episode marks the list stale and bumps added so an open page reloads.
        SavedEpisodes.changed(context, "e3", saved = true)
        assertEquals(listOf("e2"), SavedEpisodes.list.cached?.map { it.id })
        assertFalse(SavedEpisodes.list.fresh)
        assertEquals(addedBefore + 1, SavedEpisodes.added)
    }

    @Test
    fun playedSettingDefaultsToManuallyAndPersistsChoices() {
        assertEquals(PlayedEpisodes.MANUALLY, SavedEpisodes.played(context))
        for (choice in listOf(PlayedEpisodes.DAY, PlayedEpisodes.TWO_DAYS, PlayedEpisodes.WEEK, PlayedEpisodes.FINISHED, PlayedEpisodes.MANUALLY)) {
            SavedEpisodes.setPlayed(context, choice)
            assertEquals(choice, SavedEpisodes.played(context))
        }
        context.getSharedPreferences("spotishit_your_episodes", Context.MODE_PRIVATE).edit().putString("played", "NO_SUCH").commit()
        assertEquals(PlayedEpisodes.MANUALLY, SavedEpisodes.played(context))
    }
}
