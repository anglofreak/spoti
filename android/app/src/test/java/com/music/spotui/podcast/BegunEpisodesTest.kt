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
import com.music.spotui.home.following.FollowingFeed
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks how "Continue listening" picks the episodes begun last and resolves missing ones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BegunEpisodesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val begunSource = BegunEpisodes.source
    private val feedSource = FollowingFeed.episodes.source
    private val savedSource = SavedEpisodes.source
    private val savedVideos = SavedEpisodes.videos
    private val tokenSource = SpotifyTokenProvider.tokenSource

    @Suppress("UNCHECKED_CAST")
    private fun seenMap(): MutableMap<String, EpisodeInfo> =
        BegunEpisodes::class.java.getDeclaredField("seen").apply { isAccessible = true }.get(BegunEpisodes) as MutableMap<String, EpisodeInfo>

    private fun id(n: Int) = "00000000000000000000%02d".format(n)

    private fun episode(id: String) = Podcasts.infoOf(context, SpotifyEpisodeDetails(id = id, name = "Ep $id", durationMs = 600_000L))

    @Before
    fun setUp() {
        context.getSharedPreferences("spotishit_podcast_progress", Context.MODE_PRIVATE).edit().clear().commit()
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("tok-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-begun", "")
        FollowingFeed.clear()
        SavedEpisodes.list.forget()
        seenMap().clear()
    }

    @After
    fun tearDown() {
        BegunEpisodes.source = begunSource
        FollowingFeed.episodes.source = feedSource
        SavedEpisodes.source = savedSource
        SavedEpisodes.videos = savedVideos
        SpotifyTokenProvider.tokenSource = tokenSource
        seenMap().clear()
        FollowingFeed.clear()
        SavedEpisodes.list.forget()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        context.getSharedPreferences("spotishit_podcast_progress", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun idsAreTheEightHeardLast() {
        val prefs = context.getSharedPreferences("spotishit_podcast_progress", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        for (i in 1..10) edit.putString(id(i), "30000,600000,0,${i * 1000L},30000")
        edit.commit()

        assertEquals((10 downTo 3).map(::id), BegunEpisodes.ids(context))
    }

    @Test
    fun ofUsesCachedListsFirstCachesFetchedOnesAndSkipsFailures() = runBlocking {
        val fromFeed = id(1)
        val fromSaved = id(2)
        val fetched = id(3)
        val broken = id(4)

        FollowingFeed.episodes.source = { listOf(episode(fromFeed)) }
        FollowingFeed.episodes.load(context)
        SavedEpisodes.source = { Result.success(SpotifyPaging(listOf(SpotifySavedEpisode(SpotifyEpisodeDetails(id = fromSaved, name = "Saved"), "2026-12-30T10:00:00Z")), total = 1)) }
        SavedEpisodes.videos = { Result.success(emptySet()) }
        SavedEpisodes.list.load(context)

        val asked = mutableListOf<String>()
        var failBroken = true
        BegunEpisodes.source = { _, eid ->
            asked += eid
            if (eid == broken && failBroken) Result.failure(IOException("offline"))
            else Result.success(episode(eid))
        }

        val first = BegunEpisodes.of(context, listOf(fromFeed, fromSaved, fetched, broken))
        assertEquals(listOf(fromFeed, fromSaved, fetched), first.map { it.id })
        assertEquals(listOf(fetched, broken), asked)

        // A second call reuses the cached fetch and retries the episode that failed.
        failBroken = false
        val second = BegunEpisodes.of(context, listOf(fromFeed, fromSaved, fetched, broken))
        assertEquals(listOf(fromFeed, fromSaved, fetched, broken), second.map { it.id })
        assertEquals(listOf(fetched, broken, broken), asked)
    }
}
