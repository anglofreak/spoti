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

package com.music.spotui.desk

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.tvsync.RemoteDownloadEntry
import com.music.spotui.tvsync.TvSyncStore
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * The songs that a linked computer has kept, which this phone can play from there while the computer
 * is connected. The files come in pieces over the encrypted link.
 */
@OptIn(UnstableApi::class)
object DeskSongs {
    private const val TAG = "DeskSongs"

    /** What the player shows as the source of such a song. */
    const val SOURCE = "Computer"

    private const val LIST_MS = 30_000L
    private const val PIECE_MS = 15_000L
    private const val PIECE_BYTES = 512 * 1024L

    /** A song on the computer of [pairId], which knows its file as [key]. */
    class Copy internal constructor(val pairId: String, val key: String, val entry: RemoteDownloadEntry)

    private val lists = ConcurrentHashMap<String, Map<String, Copy>>()

    /** Asks the computer of [session] for its list. Blocking. One without songs may not know the question. */
    internal fun refresh(session: DeskSession) {
        val answer = runCatching { runBlocking { session.ask("songs", timeoutMs = LIST_MS) } }
            .onFailure { Log.i(TAG, "no songs from the computer: ${it.message}") }.getOrNull()
        val songs = read(session.pairId, answer?.optJSONArray("songs"))
        if (songs.isEmpty()) lists.remove(session.pairId) else lists[session.pairId] = songs
        // The connection may have ended meanwhile.
        if (!session.open) forget(session.pairId)
    }

    /** The rows that can be played, by their catalog id. */
    internal fun read(pairId: String, rows: JSONArray?): Map<String, Copy> {
        val found = HashMap<String, Copy>()
        for (at in 0 until (rows?.length() ?: 0)) {
            val row = rows!!.optJSONObject(at) ?: continue
            val entry = runCatching { TvSyncStore.json.decodeFromString<RemoteDownloadEntry>(row.toString()) }.getOrNull() ?: continue
            val key = row.optString("key")
            if (key.isNotEmpty() && entry.spotifyTrackId.length == 22 && entry.bytes > 0L) found[entry.spotifyTrackId] = Copy(pairId, key, entry)
        }
        return found
    }

    /** The computer [pairId] is gone, and its songs with it. */
    internal fun forget(pairId: String) {
        lists.remove(pairId)
    }

    /** The copy of [song] on a connected computer, or null. Any thread. */
    @JvmStatic
    fun find(song: SongsModel?): Copy? {
        val id = song?.spotifyTrackId?.trim().orEmpty()
        if (id.isEmpty() || lists.isEmpty()) return null
        return lists.values.firstNotNullOfOrNull { it[id] }
    }

    /** Reads [copy] for the player. [mediaId] names the request it belongs to. */
    fun source(copy: Copy, mediaId: String): MediaSource {
        val item = MediaItem.Builder()
            .setUri(Uri.Builder().scheme("computer").authority(copy.pairId).appendPath(copy.key).build())
            .setMediaId(mediaId)
            .setMimeType(copy.entry.mimeType)
            .build()
        return ProgressiveMediaSource.Factory(DataSource.Factory { Reader(copy.entry.bytes) { at, length -> piece(copy, at, length) } })
            .createMediaSource(item)
    }

    private suspend fun piece(copy: Copy, at: Long, length: Long): ByteArray {
        val session = DeskLink.session(copy.pairId) ?: throw IOException("the computer is not connected")
        return session.piece("read", JSONObject().put("key", copy.key).put("at", at).put("length", length), PIECE_MS)
    }

    /** Reads a file of [size] bytes in pieces, with the next one asked for while the current one is used. */
    internal class Reader(private val size: Long, private val fetch: suspend (at: Long, length: Long) -> ByteArray) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var opened = false
        private var position = 0L
        private var end = 0L
        private var piece = ByteArray(0)
        private var used = 0
        private var next: Deferred<ByteArray>? = null

        override fun open(spec: DataSpec): Long {
            if (spec.position > size) throw EOFException()
            transferInitializing(spec)
            uri = spec.uri
            position = spec.position
            end = if (spec.length == C.LENGTH_UNSET.toLong()) size else minOf(size, spec.position + spec.length)
            piece = ByteArray(0)
            used = 0
            next = null
            opened = true
            transferStarted(spec)
            return end - position
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= end) return C.RESULT_END_OF_INPUT
            if (used == piece.size) load()
            val count = minOf(length, piece.size - used)
            piece.copyInto(buffer, offset, used, used + count)
            used += count
            position += count
            bytesTransferred(count)
            return count
        }

        private fun load() {
            val coming = next ?: ask(position)
            next = null
            val bytes = try {
                runBlocking { coming.await() }
            } catch (stopped: InterruptedException) {
                throw InterruptedIOException()
            } catch (failed: IOException) {
                throw failed
            } catch (failed: Exception) {
                throw IOException(failed)
            }
            if (bytes.isEmpty()) throw EOFException()
            piece = if (bytes.size > end - position) bytes.copyOf((end - position).toInt()) else bytes
            used = 0
            val after = position + piece.size
            if (after < end) next = ask(after)
        }

        private fun ask(at: Long): Deferred<ByteArray> = scope.async { fetch(at, minOf(PIECE_BYTES, end - at)) }

        override fun getUri(): Uri? = uri

        override fun close() {
            uri = null
            next?.cancel()
            next = null
            piece = ByteArray(0)
            used = 0
            if (!opened) return
            opened = false
            transferEnded()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
