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

package com.music.spotui.playlistedit

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.metrolist.spotify.Spotify
import com.music.spotui.MyApplication
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.play.LikeBus
import com.music.spotui.play.SearchOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Which songs the listener has added: to Liked Songs or to any of their playlists.
 *
 * The catalogue service answers this for many songs in one request, so the rows that come on screen
 * together are asked about together. An answer is kept for ten minutes; a change made in the app is
 * shown at once.
 */
internal object Added {
    private const val TAG = "SpotishitAdded"
    private const val KEEP_MS = 10 * 60_000L

    /** How long rows are collected before they are asked about, as the web player does. */
    private const val GATHER_MS = 100L

    /** After a removal the service reports the earlier state for a moment. */
    private const val SETTLE_MS = 4_000L
    private const val RETRY_MS = 30_000L
    private const val PER_REQUEST = 50

    private class Song {
        val added: MutableState<Boolean> = mutableStateOf(false)
        @Volatile var askedAt = 0L
        @Volatile var generation = -1L
    }

    private val songs = ConcurrentHashMap<String, Song>()
    private val waiting = LinkedHashSet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Asks the service about track addresses; replaced in tests. */
    internal var reader: suspend (uris: List<String>) -> Result<List<Boolean>> = { uris ->
        if (SpotifyTokenProvider.ensureToken(MyApplication.instance)) Spotify.added(uris) else Result.failure(IllegalStateException("not signed in"))
    }

    private fun song(id: String): Song = songs.getOrPut(id) { Song() }

    private fun now(): Long = System.nanoTime() / 1_000_000L

    /** Whether the song [id] is known to be in Liked Songs or in a playlist of the listener. */
    @JvmStatic
    fun known(id: String): Boolean = songs[id]?.let { it.generation == HomeCache.generation() && it.added.value } == true

    /** The state shown for the song [id]; [ask] fills it. */
    fun state(id: String): MutableState<Boolean> = song(id).added

    /** Asks about the song [id] unless a recent answer for this account is there. */
    @JvmStatic
    fun ask(id: String) {
        if (!LikeBus.usable(id)) return
        val song = song(id)
        val generation = HomeCache.generation()
        if (song.generation != generation) song.added.value = false
        else if (now() - song.askedAt < KEEP_MS) return
        song.generation = generation
        song.askedAt = now()
        val first = synchronized(waiting) { waiting.isEmpty().also { waiting += id } }
        if (first) scope.launch {
            delay(GATHER_MS)
            val ids = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
            for (part in ids.chunked(PER_REQUEST)) read(part)
        }
    }

    private suspend fun read(ids: List<String>) {
        val generation = HomeCache.generation()
        val asked = now()
        reader(ids.map { "spotify:track:$it" })
            .onSuccess { answers ->
                if (generation != HomeCache.generation()) return
                // A change made in the app while the request ran is newer than its answer.
                ids.zip(answers) { id, added -> song(id).let { if (it.askedAt <= asked) it.added.value = added } }
                if (true in answers) SearchOverlay.likesChanged()
            }
            .onFailure {
                Log.w(TAG, "asking about ${ids.size} songs failed: ${it.message}")
                for (id in ids) song(id).askedAt = now() - KEEP_MS + RETRY_MS
            }
    }

    /** Records that the songs [ids] were added to a list of the listener, or taken out of one. */
    fun changed(ids: Collection<String>, present: Boolean) {
        for (id in ids) {
            if (!LikeBus.usable(id)) continue
            val song = song(id)
            song.generation = HomeCache.generation()
            song.askedAt = now() + 1
            // Another list can still hold a song that was taken out of one.
            song.added.value = present || SongPlaylists.known(id)?.isNotEmpty() == true
        }
        if (!present) scope.launch {
            delay(SETTLE_MS)
            for (id in ids) {
                songs[id]?.askedAt = now() - KEEP_MS
                ask(id)
            }
        }
    }
}

/** Whether the song with the catalogue id [trackId] shows as added: it is [liked], or in a playlist of the listener. */
@Composable
internal fun rememberAdded(trackId: String, liked: Boolean): Boolean {
    if (!LikeBus.usable(trackId)) return liked
    val before = remember(trackId) { booleanArrayOf(liked) }
    LaunchedEffect(trackId, liked, HomeCache.generation()) {
        if (before[0] && !liked) Added.changed(listOf(trackId), present = false) else Added.ask(trackId)
        before[0] = liked
    }
    val added by remember(trackId) { Added.state(trackId) }
    return liked || added
}
