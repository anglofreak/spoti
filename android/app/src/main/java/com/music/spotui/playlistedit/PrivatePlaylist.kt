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

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Makes a playlist that is the listener's alone, as "Make private" does. A playlist made of others can
 * hold the songs of a private one. The account has to confirm the change, because a permission that is
 * given while the playlist still changes can be lost. Until then the new playlist stands in a small
 * file, so that it is taken away later when the connection or the app ends in between.
 */
internal object PrivatePlaylist {
    private const val TAG = "PrivatePlaylist"
    private const val TRIES = 4
    private const val FILE = "unfinished-playlists"

    /** One playlist after the other, so that none is taken for a leftover while it is made. */
    private val turn = Mutex()

    /** How long the listener waits for the account before the playlist counts as refused. */
    internal var mostMs = 25_000L

    /** The time between two tries. */
    internal var pauseMs = 500L

    /** What the account is asked. Tests answer in its place. */
    internal interface Account {
        /** Makes an empty playlist called [name] and returns its id, or null when there is none. */
        suspend fun create(context: Context, name: String): Created

        /** How many songs the playlist [id] holds, or null without an answer. */
        suspend fun size(id: String): Int?

        /** Asks for the playlist [id] to be private and returns whether the account took it. */
        suspend fun close(id: String): Boolean

        /** The base permission of the playlist [id], or null without an answer. */
        suspend fun permission(id: String): String?

        /** Takes the playlist [id] out of the account and out of what the app shows of it. */
        suspend fun remove(context: Context, id: String): Boolean
    }

    internal var account: Account = SpotifyAccount

    /** The [id] of a playlist that was made, if any, and whether it [isListed] in the library for certain. */
    internal class Created(val id: String?, val isListed: Boolean = true)

    /**
     * Makes an empty private playlist called [name] and returns its id. When the account refuses or
     * does not answer, nothing is left of it and the result is null. The work goes on when the page
     * that asked is closed; a playlist that nobody waits for any more is removed.
     */
    suspend fun create(context: Context, name: String): String? {
        val app = context.applicationContext
        val made = PlaylistEdit.startInBackground { turn.withLock { make(app, name) } }
        try {
            return made.await()
        } catch (closed: CancellationException) {
            PlaylistEdit.inBackground { made.await()?.let { remove(app, it) } }
            throw closed
        }
    }

    private suspend fun make(app: Context, name: String): String? {
        clean(app)
        val created = account.create(app, name)
        val id = created.id ?: return null
        note(app) { it + entry(app, id) }
        if (created.isListed && withTimeoutOrNull(mostMs) { close(id) } == true) {
            note(app) { it - entry(app, id) }
            return id
        }
        remove(app, id)
        return null
    }

    /** Takes away what is left of playlists that did not become private. Looks for a file only when there is nothing to do. */
    suspend fun tidy(context: Context) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) { if (file(app).exists()) turn.withLock { clean(app) } }
    }

    private suspend fun clean(app: Context) {
        val own = entry(app, "")
        for (left in noted(app).filter { it.startsWith(own) }) {
            val id = left.removePrefix(own)
            when (withTimeoutOrNull(mostMs) { account.size(id) }) {
                null -> Unit
                0 -> remove(app, id)
                // The listener uses it.
                else -> note(app) { it - left }
            }
        }
    }

    /** A playlist belongs to the account that made it. */
    private fun entry(app: Context, id: String) = HomeCache.accountOwner(app) + " " + id

    private fun file(app: Context) = File(app.filesDir, FILE)

    private fun noted(app: Context): Set<String> =
        runCatching { file(app).takeIf { it.exists() }?.readLines()?.filterTo(LinkedHashSet()) { it.isNotBlank() } }.getOrNull().orEmpty()

    private fun note(app: Context, edit: (Set<String>) -> Set<String>) {
        val before = noted(app)
        val after = edit(before)
        if (after == before) return
        runCatching { if (after.isEmpty()) file(app).delete() else AtomicFiles.writeText(file(app), after.joinToString("\n")) }
            .onFailure { Log.w(TAG, "the note was not stored: ${it.message}") }
    }

    /**
     * Looks at the playlist [id] again once its songs are in it. It was private before, so a missing
     * answer changes nothing. One that others can open and that cannot be closed is removed, and the
     * result is false.
     */
    suspend fun keep(context: Context, id: String): Boolean {
        val stays = withContext(Dispatchers.IO) {
            val now = withTimeoutOrNull(mostMs) { permission(id) }
            now == null || now == Spotify.PlaylistPermission.PRIVATE || withTimeoutOrNull(mostMs) { close(id) } == true
        }
        if (!stays) remove(context, id)
        return stays
    }

    /** Asks a few times, because an answer can be lost. */
    private suspend fun permission(id: String): String? {
        repeat(TRIES) { attempt ->
            if (attempt > 0) delay(pauseMs)
            account.permission(id)?.let { return it }
        }
        return null
    }

    private suspend fun close(id: String): Boolean {
        repeat(TRIES) { attempt ->
            if (attempt > 0) delay(pauseMs)
            if (account.close(id) && account.permission(id) == Spotify.PlaylistPermission.PRIVATE) return true
        }
        return false
    }

    private suspend fun remove(context: Context, id: String) {
        val app = context.applicationContext
        val removed = account.remove(app, id)
        withContext(Dispatchers.IO) { note(app) { if (removed) it - entry(app, id) else it + entry(app, id) } }
        Log.w(TAG, "$id is not kept and was ${if (removed) "removed" else "noted for later"}")
    }

    private object SpotifyAccount : Account {
        override suspend fun create(context: Context, name: String): Created {
            if (!SpotifyTokenProvider.ensureToken(context)) return Created(null)
            return Spotify.createPlaylist(name).fold(
                onSuccess = { made -> Created(made.id.takeIf { it.isNotBlank() }) },
                onFailure = { Created((it as? Spotify.UnlistedPlaylistException)?.playlistId, isListed = false) },
            )
        }

        override suspend fun size(id: String) = Spotify.playlist(id).getOrNull()?.tracks?.total

        override suspend fun close(id: String) =
            Spotify.setPlaylistPublic(id, false).onFailure { Log.w(TAG, "closing $id failed: ${it.message}") }.isSuccess

        override suspend fun permission(id: String) = Spotify.playlistBasePermission(id).getOrNull()

        override suspend fun remove(context: Context, id: String) = withContext(Dispatchers.Main.immediate) { PlaylistEdit.removeOwn(context, id) }
    }
}
