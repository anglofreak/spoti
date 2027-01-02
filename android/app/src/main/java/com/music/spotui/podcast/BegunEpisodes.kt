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
import com.music.spotui.home.following.FollowingFeed
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * The episodes that the listener began and has not finished, for "Continue listening" on the page
 * "New Episodes". The phone keeps only the place in an episode ([PodcastProgress]), so what the episode
 * is comes from the lists at hand, and from the catalog for one that is in none of them.
 */
internal object BegunEpisodes {
    /** How many are shown. */
    const val MOST = 6

    /** How many more are read, so that one marked as played has its successor at once. */
    private const val SPARE = 2

    private val seen = ConcurrentHashMap<String, EpisodeInfo>()

    /** The request for one episode; tests replace it. */
    @Volatile
    internal var source: suspend (Context, String) -> Result<EpisodeInfo> = Podcasts::episode

    /** The ids of the episodes, the one heard last first: the [MOST] that are shown and a few after them. */
    fun ids(context: Context): List<String> = PodcastProgress.begun(context).take(MOST + SPARE)

    /** The episodes [ids]; one that cannot be read is left out until the page is opened again. */
    suspend fun of(context: Context, ids: List<String>): List<EpisodeInfo> = coroutineScope {
        val listed = (FollowingFeed.episodes.cached.orEmpty() + SavedEpisodes.list.cached.orEmpty()).associateBy { it.id }
        ids.map { id -> async { listed[id] ?: seen[id] ?: source(context, id).getOrNull()?.also { seen[id] = it } } }.awaitAll().filterNotNull()
    }
}
