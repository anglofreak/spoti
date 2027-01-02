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
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks caching, failure retry, forgetting and account scoping in [EpisodeVideos]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeVideosTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultVideoSource = EpisodeVideos.source
    private val defaultAudioSource = Podcasts.audioSource
    private val defaultTokenSource = SpotifyTokenProvider.tokenSource

    private val sampleVideo = SpotifyEpisodeVideo(
        sizes = listOf(SpotifyEpisodeVideo.Size(id = 2, codec = "avc1.4d401f", type = "mp4", width = 1280, height = 720, bitrate = 1_500_000, frameRate = 30.0)),
        sounds = listOf(SpotifyEpisodeVideo.Sound(id = 13, codec = "mp4a.40.2", type = "mp4", bitrate = 96_000)),
        partSeconds = 4,
        startMs = 0L,
        endMs = 600_000L,
        baseUrl = "https://video.example/",
        opening = "i/{{profile_id}}.mp4",
        part = "s/{{profile_id}}/{{segment_timestamp}}.mp4",
    )

    @Suppress("UNCHECKED_CAST")
    private fun clearMaps() {
        val answers = EpisodeVideos::class.java.getDeclaredField("answers").apply { isAccessible = true }.get(EpisodeVideos) as MutableMap<String, Any>
        synchronized(answers) { answers.clear() }
        val videoNames = Podcasts::class.java.getDeclaredField("videoNames").apply { isAccessible = true }.get(Podcasts) as MutableMap<String, String>
        videoNames.clear()
    }

    @Before
    fun setUp() {
        clearMaps()
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("tok-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-video-a", "")
    }

    @After
    fun tearDown() {
        EpisodeVideos.source = defaultVideoSource
        Podcasts.audioSource = defaultAudioSource
        SpotifyTokenProvider.tokenSource = defaultTokenSource
        clearMaps()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
    }

    @Test
    fun cachesVideoAnswersForgetsOnRequestAndScopingFollowsAccount() = runBlocking {
        var videoCalls = 0
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio(videoId = "0123456789abcdef0123456789abcdef")) }
        EpisodeVideos.source = { videoCalls++; Result.success(sampleVideo) }

        assertNull(EpisodeVideos.known("ep1"))
        assertEquals(sampleVideo, EpisodeVideos.find(context, "ep1"))
        assertEquals(true, EpisodeVideos.known("ep1"))
        assertEquals(sampleVideo, EpisodeVideos.find(context, "ep1"))
        assertEquals("cached answer reused", 1, videoCalls)

        EpisodeVideos.forget("ep1")
        assertNull(EpisodeVideos.known("ep1"))
        assertEquals(sampleVideo, EpisodeVideos.find(context, "ep1"))
        assertEquals(2, videoCalls)

        // Switching accounts hides the earlier generation's answer.
        SpotifySession.changeSession(context, "cookie-video-b", "")
        assertNull(EpisodeVideos.known("ep1"))
        assertEquals(sampleVideo, EpisodeVideos.find(context, "ep1"))
        assertEquals(3, videoCalls)
    }

    @Test
    fun audioOnlyEpisodeRemembersNoVideoAndFailuresAreNotCached() = runBlocking {
        var videoCalls = 0
        Podcasts.audioSource = { id ->
            when (id) {
                "audio-only" -> Result.success(SpotifyEpisodeAudio(videoId = ""))
                else -> Result.success(SpotifyEpisodeAudio(videoId = "fedcba9876543210fedcba9876543210"))
            }
        }
        var fail = true
        EpisodeVideos.source = {
            videoCalls++
            if (fail) Result.failure(IOException("offline")) else Result.success(sampleVideo)
        }

        // Empty videoId caches false without calling EpisodeVideos.source.
        assertNull(EpisodeVideos.find(context, "audio-only"))
        assertEquals(false, EpisodeVideos.known("audio-only"))
        assertNull(EpisodeVideos.find(context, "audio-only"))
        assertEquals(0, videoCalls)

        // A failed lookup is not remembered and succeeds when retried.
        assertNull(EpisodeVideos.find(context, "retry-ep"))
        assertNull(EpisodeVideos.known("retry-ep"))
        fail = false
        assertEquals(sampleVideo, EpisodeVideos.find(context, "retry-ep"))
        assertEquals(true, EpisodeVideos.known("retry-ep"))
        assertEquals(2, videoCalls)
    }
}
