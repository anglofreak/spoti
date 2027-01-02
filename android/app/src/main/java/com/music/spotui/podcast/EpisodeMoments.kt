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
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Asks the preview service for the moments of a podcast, of one episode or of a tag. The first answer
 * of each is kept for a while, so the picture on a page and the feed it opens share one request.
 */
internal object EpisodeMoments {
    private const val TAG = "SpotishitMoments"
    private const val KEEP_MS = 30 * 60_000L

    private class Kept(val page: SpotifyWatchFeed.Page, val at: Long)

    private val kept = LruCache<String, Kept>(8)

    /** The first answer for the feed [kind] of [id] as far as it is known without a request. */
    fun known(kind: String, id: String): SpotifyWatchFeed.Page? =
        kept["$kind:$id"]?.takeIf { SystemClock.elapsedRealtime() - it.at < KEEP_MS }?.page

    /** One answer for the feed [kind] of [id], the first or the one after [next]; null when it cannot be read. */
    suspend fun page(context: Context, kind: String, id: String, next: ByteArray? = null): SpotifyWatchFeed.Page? {
        if (next == null) known(kind, id)?.let { return it }
        return withContext(Dispatchers.IO) {
            if (!SpotifyTokenProvider.ensureToken(context)) return@withContext null
            SpotifyWatchFeed.page(kind, id, next)
                .onSuccess { if (next == null) kept.put("$kind:$id", Kept(it, SystemClock.elapsedRealtime())) }
                .onFailure { Log.i(TAG, "$kind not read: ${it.message}") }
                .getOrNull()
        }
    }
}
