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

package com.music.spotui.video

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeVideos
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.watch.EpisodeWatching
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks the podcast-episode video lifecycle in [MusicVideoMode]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeVideoModeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultVideoSource = EpisodeVideos.source
    private val defaultAudioSource = Podcasts.audioSource
    private val defaultTokenSource = SpotifyTokenProvider.tokenSource

    private fun video(width: Int = 1280, height: Int = 720, endMs: Long = 180_000L, base: String = "https://v1.example/") =
        SpotifyEpisodeVideo(
            sizes = if (width > 0) listOf(SpotifyEpisodeVideo.Size(id = 2, codec = "avc1.4d401f", type = "mp4", width = width, height = height, bitrate = 1_500_000, frameRate = 30.0)) else emptyList(),
            sounds = listOf(SpotifyEpisodeVideo.Sound(id = 13, codec = "mp4a.40.2", type = "mp4", bitrate = 96_000)),
            partSeconds = 4,
            startMs = 0L,
            endMs = endMs,
            baseUrl = base,
            opening = "i/{{profile_id}}.mp4",
            part = "s/{{profile_id}}/{{segment_timestamp}}.mp4",
        )

    private fun setField(target: Any, name: String, value: Any?) {
        target::class.java.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun clearCaches() {
        val answers = EpisodeVideos::class.java.getDeclaredField("answers").apply { isAccessible = true }.get(EpisodeVideos) as MutableMap<String, Any>
        synchronized(answers) { answers.clear() }
        val videoNames = Podcasts::class.java.getDeclaredField("videoNames").apply { isAccessible = true }.get(Podcasts) as MutableMap<String, String>
        videoNames.clear()
    }

    private fun setBlending(on: Boolean) {
        val dummy = if (on) Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, _, _ -> null } else null
        SongPlayer::class.java.getDeclaredField("blendHolder").apply { isAccessible = true }.set(null, dummy)
    }

    @Before
    fun setUp() {
        MusicVideoMode.endEpisode()
        setField(MusicVideoMode, "renewed", null)
        setField(EpisodeWatching, "failed", null)
        setBlending(false)
        clearCaches()
        SpotifyTokenProvider.tokenSource = { spDc, _ -> Result.success(SpotifyInternalToken("tok-$spDc", System.currentTimeMillis() + 3_600_000L)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-ep-video", "")
    }

    @After
    fun tearDown() {
        MusicVideoMode.endEpisode()
        setField(MusicVideoMode, "renewed", null)
        setField(EpisodeWatching, "failed", null)
        setBlending(false)
        EpisodeVideos.source = defaultVideoSource
        Podcasts.audioSource = defaultAudioSource
        SpotifyTokenProvider.tokenSource = defaultTokenSource
        clearCaches()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
    }

    @Test
    fun episodeLifecycleHidingAspectAndEndingOnAnotherRequest() {
        val query = "episode:ep1"
        val v = video(width = 1920, height = 1080, endMs = 120_000L)

        // When blending is active, episodeStarted enters STARTING until episodeSounds finishes the blend.
        setBlending(true)
        MusicVideoMode.episodeStarted(query, "ep1", v, "Title", "Show")
        val starting = MusicVideoMode.active!!
        assertEquals(MusicVideoMode.Phase.STARTING, starting.phase)
        assertTrue(starting.showsPicture)
        assertTrue(starting.sameTimeline)
        assertTrue(starting.belongsTo("", "ep1"))
        assertFalse(starting.belongsTo("", "other"))
        assertFalse(starting.belongsTo("track1", null))
        assertEquals(16f / 9f, starting.aspect, 0.001f)

        MusicVideoMode.episodeSounds("episode:other")
        assertEquals(MusicVideoMode.Phase.STARTING, MusicVideoMode.active?.phase)
        MusicVideoMode.episodeSounds(query)
        assertEquals(MusicVideoMode.Phase.ON, MusicVideoMode.active?.phase)

        // Hiding and showing the picture keeps the video mode active; restarting the same episode keeps it hidden.
        assertFalse(MusicVideoMode.showEpisode("episode:other", false))
        assertTrue(MusicVideoMode.showEpisode(query, false))
        assertTrue(MusicVideoMode.active!!.hidden)
        assertFalse(MusicVideoMode.active!!.showsPicture)

        setBlending(false)
        MusicVideoMode.episodeStarted(query, "ep1", v, "Title", "Show")
        assertTrue("restart preserves hidden", MusicVideoMode.active!!.hidden)

        assertTrue(MusicVideoMode.showEpisode(query, true))
        assertTrue(MusicVideoMode.active!!.showsPicture)

        // pictureFailed hides only the matching Active instance.
        val current = MusicVideoMode.active!!
        MusicVideoMode.pictureFailed(current.copy(title = "stale"))
        assertFalse(MusicVideoMode.active!!.hidden)
        MusicVideoMode.pictureFailed(current)
        assertTrue(MusicVideoMode.active!!.hidden)

        // Starting another request ends episode video mode.
        assertNull(MusicVideoMode.takeOver("spotify:track:next"))
        assertNull(MusicVideoMode.active)
    }

    @Test
    fun failedEndsEpisodeVideoAndReturnsSameTimelinePosition() {
        val v = video(width = 0, height = 0, endMs = 100_000L)
        MusicVideoMode.episodeStarted("episode:ep2", "ep2", v, "Title", "Show")
        assertEquals("fallback aspect when no sizes", 16f / 9f, MusicVideoMode.active!!.aspect, 0.001f)

        assertEquals(42_000L, MusicVideoMode.failed("episode:ep2", 42_000L))
        assertNull(MusicVideoMode.active)
        val failedId = EpisodeWatching::class.java.getDeclaredField("failed").apply { isAccessible = true }.get(EpisodeWatching)
        assertEquals("ep2", failedId)
    }

    private fun renewOnMain(query: String): Boolean {
        val result = CompletableFuture.supplyAsync { runBlocking(Dispatchers.Default) { MusicVideoMode.renew(context, query) } }
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!result.isDone && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        main.idle()
        return result.get(1, TimeUnit.SECONDS)
    }

    @Test
    fun renewReplacesEpisodeAddressesAndThrottlesRepeatCalls() {
        val query = "episode:ep3"
        val first = video(base = "https://old.example/")
        val fresh = video(base = "https://fresh.example/")
        var lookups = 0
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio(videoId = "0123456789abcdef0123456789abcdef")) }
        EpisodeVideos.source = { lookups++; Result.success(fresh) }

        MusicVideoMode.episodeStarted(query, "ep3", first, "Title", "Show")
        assertTrue(renewOnMain(query))
        assertNotNull(MusicVideoMode.active)
        assertSame(fresh, MusicVideoMode.active!!.episode)
        assertEquals(1, lookups)

        // Within SAME_RENEWAL_MS another caller gets true without querying again.
        assertTrue(renewOnMain(query))
        assertEquals(1, lookups)

        // Between SAME_RENEWAL_MS and RENEW_AGAIN_MS renewal is refused to prevent loops.
        setField(MusicVideoMode, "renewed", query to (System.currentTimeMillis() - 20_000L))
        assertFalse(renewOnMain(query))
        assertEquals(1, lookups)
    }
}
