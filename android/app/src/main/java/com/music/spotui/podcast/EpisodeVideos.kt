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

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The videos of episodes that can be watched. The service names an episode's video together with its audio;
 * its description tells the sizes and where their parts lie. Only a video that the service offers without
 * protection is described ([Spotify.episodeVideo]); any other episode is heard with its cover as before.
 *
 * Answers are kept for a while and belong to the account data generation in which they were asked for.
 */
object EpisodeVideos {
    private const val TAG = "SpotishitVideo"
    private const val KEPT = 24
    private const val TTL_MS = 30L * 60_000L

    private class Answer(val video: SpotifyEpisodeVideo?, val at: Long, val generation: Long)

    private val answers = object : LinkedHashMap<String, Answer>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Answer>?): Boolean = size > KEPT
    }
    private val asking = Mutex()

    /** Asks for the description of a video by its name; tests replace it. */
    @Volatile
    internal var source: suspend (String) -> Result<SpotifyEpisodeVideo?> = { Spotify.episodeVideo(it) }

    /** Whether [episodeId] has a video, or null while it was not asked for. */
    fun known(episodeId: String): Boolean? =
        synchronized(answers) { answers[episodeId] }?.takeIf { it.generation == HomeCache.generation() }?.let { it.video != null }

    /** Drops what is known of [episodeId], so that the next [find] asks for new addresses. */
    fun forget(episodeId: String) {
        synchronized(answers) { answers.remove(episodeId) }
    }

    /** The video of [episodeId], or null when it has none that can be played here. A lost connection is not remembered. */
    suspend fun find(context: Context, episodeId: String): SpotifyEpisodeVideo? = withContext(Dispatchers.IO) {
        asking.withLock {
            val generation = HomeCache.generation()
            val now = System.currentTimeMillis()
            synchronized(answers) { answers[episodeId] }?.takeIf { it.generation == generation && now - it.at < TTL_MS }?.let { return@withLock it.video }
            if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@withLock null
            val name = Podcasts.videoName(episodeId) ?: return@withLock null
            val answer = if (name.isEmpty()) Result.success(null) else source(name)
            answer.onSuccess { video ->
                Log.i(TAG, "episode $episodeId: " + (video?.run { sizes.joinToString { "${it.height}p ${it.type} ${it.codec}" } + ", parts of $partSeconds s" } ?: "no video"))
                if (HomeCache.generation() == generation) synchronized(answers) { answers[episodeId] = Answer(video, now, generation) }
            }.onFailure { Log.w(TAG, "video of episode $episodeId not read: ${it.message}") }
            answer.getOrNull()
        }
    }
}
