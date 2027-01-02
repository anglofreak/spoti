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

package com.music.spotui.room

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shares what this phone's own player plays with the guests of its Jam: the file that an extension
 * gave the player, or the listener's own music. Only bytes that are on the phone already are sent.
 * Spotify's own stream ("Direct"), copies and downloads made from it, podcasts, radio and streams of
 * many parts are never shared; the guests' own sources play those.
 */
@OptIn(UnstableApi::class)
class RoomSoundHost(
    context: Context,
    private val room: Room,
    private val idOf: (SongsModel) -> String,
    private val scope: CoroutineScope,
) {
    /** A song as the player has it. [size] is 0 when it cannot be shared and -1 while nobody knows it yet. */
    internal class Sound(
        val key: String,
        val size: Long,
        val mime: String = "",
        val has: (at: Long, length: Int) -> Boolean = { _, _ -> false },
        val read: (at: Long, length: Int) -> ByteArray? = { _, _ -> null },
    ) {
        val pieces: Int get() = ((size + PIECE - 1) / PIECE).toInt()
    }

    private class Shared(val sound: Sound, val offer: SoundOfferedPayload?) {
        val offeredAt = SystemClock.elapsedRealtime()
        val sent = HashSet<Int>()
        /** The server did not know the file any more, so it is offered again. */
        var lost = false
    }

    private class Song(val id: String, val sound: Sound)

    private val app = context.applicationContext
    private val shared = LinkedHashMap<String, Shared>()
    private var playing: Song? = null
    private var following: Song? = null
    private var place = 0f
    private var minute = 1f
    private var unknownSince = 0L
    private var jobs: List<Job> = emptyList()

    fun start() {
        if (jobs.isNotEmpty()) return
        jobs = listOf(scope.launch { while (true) { watch(); delay(WATCH_MS) } }) + List(AT_ONCE) { scope.launch { upload() } }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        shared.clear()
        playing = null
        following = null
    }

    private fun wanted(): Boolean = room.isHost && !room.isTemporaryHost && room.isConnected && room.supports(ProtocolFeatures.SOUND) &&
        room.state.value?.users?.any { it.isConnected && it.userId != room.myUserId } == true

    private suspend fun watch() {
        if (!wanted()) {
            playing = null
            following = null
            return
        }
        playing = current()
        following = CrossfadeStart.upcoming()?.let { (song, item) -> Song(RoomRules.bareId(idOf(song)), describe(song, item)) }
        playing?.let { offer(it) }
        following?.let { if (it.id != playing?.id) offer(it) }
    }

    private suspend fun current(): Song? {
        if (SongPlayer.awaitsSong || SongPlayer.showsPreviousSong() || SongPlayer.webPlaybackActive()) return null
        val state = SongPlayer.currentState() ?: return null
        val song = state.queue.value.getOrNull(state.currentRow())?.takeIf { it.url == SongPlayer.currentRequest } ?: return null
        val player = SongPlayer.activeExoPlayer() ?: return null
        val item = player.currentMediaItem ?: return null
        val duration = player.duration
        place = if (duration > 0L) (player.currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f
        minute = if (duration > 0L) (AHEAD_MS.toFloat() / duration).coerceIn(0f, 1f) else 1f
        return Song(RoomRules.bareId(idOf(song)), describe(song, item))
    }

    private suspend fun offer(song: Song) {
        val sound = song.sound
        val known = shared[song.id]
        if (sound.size < 0L) {
            // shortcut: a stream whose size is known only at its end is shared from then on, not before.
            if (known != null) return
            val now = SystemClock.elapsedRealtime()
            if (unknownSince == 0L) unknownSince = now
            if (song.id != playing?.id || now - unknownSince < UNKNOWN_MS) return
        }
        unknownSince = 0L
        val size = if (sound.size > RoomRules.MAX_SOUND_BYTES) 0L else sound.size.coerceAtLeast(0L)
        if (known != null && known.sound.key == sound.key && known.sound.size == sound.size && !gone(song.id, known)) return
        val answer = room.offerSound(song.id, size, if (size == 0L) "" else sound.mime)
        if (size > 0L) Log.i(TAG, "shares a song of ${size / 1024} KB: ${if (answer?.soundId.isNullOrEmpty()) "refused" else "accepted"}")
        shared.remove(song.id)
        shared[song.id] = Shared(sound, answer?.takeIf { it.soundId.isNotEmpty() })
        while (shared.size > KEPT) shared.remove(shared.keys.first())
    }

    /** Whether the server has forgotten what it was told, for example because another person led meanwhile. */
    private fun gone(id: String, known: Shared): Boolean {
        if (SystemClock.elapsedRealtime() - known.offeredAt < OFFER_AGAIN_MS) return false
        return known.lost || room.state.value?.sounds?.none { RoomRules.bareId(it.trackId) == id && it.soundId == known.offer?.soundId.orEmpty() } == true
    }

    private val sending = HashSet<Pair<String, Int>>()

    private suspend fun upload() {
        var pause = 0L
        while (true) {
            val (song, number) = pick() ?: run {
                delay(IDLE_MS)
                null
            } ?: continue
            val offer = song.offer ?: continue
            val mark = offer.soundId to number
            sending += mark
            val status = try {
                val length = RoomSound.sizeOf(song.sound.size, number.toLong())
                val bytes = withContext(Dispatchers.IO) { runCatching { song.sound.read(number.toLong() * PIECE, length) }.getOrNull() }
                if (bytes?.size != length) NOT_HERE else RoomSound.send(room.address, offer, number.toLong(), bytes)
            } catch (_: IOException) {
                NO_ANSWER
            } finally {
                sending -= mark
            }
            when (status) {
                200 -> {
                    song.sent += number
                    pause = 0L
                    continue
                }
                404 -> song.lost = true
            }
            pause = (pause * 2).coerceIn(RETRY_MS, MOST_RETRY_MS)
            delay(pause)
        }
    }

    private fun pick(): Pair<Shared, Int>? {
        val now = playing?.let { shared[it.id] }?.takeIf { it.offer != null && !it.lost }
        val next = following?.let { shared[it.id] }?.takeIf { it.offer != null && !it.lost && it !== now }
        val count = now?.sound?.pieces ?: 0
        val at = (place * count).toInt() - 1
        return order(count, at, (minute * count).toInt() + 2, next?.sound?.pieces ?: 0).firstNotNullOfOrNull { (isNow, number) ->
            val song = if (isNow) now!! else next!!
            val length = RoomSound.sizeOf(song.sound.size, number.toLong())
            (song to number).takeIf {
                number !in song.sent && (song.offer!!.soundId to number) !in sending && song.sound.has(number.toLong() * PIECE, length)
            }
        }
    }

    private suspend fun describe(song: SongsModel, item: MediaItem): Sound = withContext(Dispatchers.IO) {
        val local = item.localConfiguration ?: return@withContext NONE
        val many = Util.inferContentTypeForUriAndMimeType(local.uri, local.mimeType) != C.CONTENT_TYPE_OTHER
        if (many || local.drmConfiguration != null || song.url.startsWith("episode:")) return@withContext NONE
        local.customCacheKey?.let { return@withContext cached(it, local.mimeType) }
        when (local.uri.scheme) {
            null, "file" -> local.uri.path?.let { file(song, File(it)) }
            "content" -> document(song, local.uri)
            else -> null
        } ?: NONE
    }

    /** What the player reads from an extension or from the listener's own server, as far as it has read it. */
    private fun cached(key: String, mime: String?): Sound {
        val own = key.startsWith("extension|") && !key.startsWith("extension|${ProviderDefaults.DIRECT_ID}|") || key.startsWith("server|")
        if (!own) return NONE
        val size = PlaybackCache.contentLength(app, key).takeIf { it > 0L } ?: -1L
        val kind = listOf(PlaybackCache.streamMimeType(app, key), mime).firstOrNull { it?.startsWith("audio/") == true }
        return Sound(key, size, kind ?: ANY_AUDIO, { at, length -> PlaybackCache.cache(app).isCached(key, at, length.toLong()) }, { at, length -> readCache(key, at, length) })
    }

    private fun readCache(key: String, at: Long, length: Int): ByteArray? {
        // With no upstream source and no write sink, the data source reads cached bytes only.
        val source = CacheDataSource.Factory().setCache(PlaybackCache.cache(app)).setCacheWriteDataSinkFactory(null).createDataSource()
        return try {
            source.open(DataSpec.Builder().setUri(Uri.parse("cache://jam")).setKey(key).setPosition(at).setLength(length.toLong()).build())
            val bytes = ByteArray(length)
            var have = 0
            while (have < length) {
                val n = source.read(bytes, have, length - have)
                if (n < 0) return null
                have += n
            }
            bytes
        } finally {
            runCatching { source.close() }
        }
    }

    private fun file(song: SongsModel, file: File): Sound? {
        if (!file.isFile || !mayShare(song, file.path)) return null
        return Sound(file.path, file.length(), TvSyncSnapshotBuilder.mimeTypeForExtension(file.extension), { _, _ -> true }) { at, length ->
            FileInputStream(file).use { read(it, at, length) }
        }
    }

    private fun document(song: SongsModel, uri: Uri): Sound? {
        val path = if (DownloadFolder.isDocument(uri.toString())) uri.toString() else pathOf(uri) ?: return null
        if (!mayShare(song, path)) return null
        val size = app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: return null
        val mime = app.contentResolver.getType(uri)?.takeIf { it.startsWith("audio/") } ?: ANY_AUDIO
        return Sound(uri.toString(), size, mime, { _, _ -> true }) { at, length ->
            app.contentResolver.openFileDescriptor(uri, "r")?.use { opened -> FileInputStream(opened.fileDescriptor).use { read(it, at, length) } }
        }
    }

    private fun read(from: FileInputStream, at: Long, length: Int): ByteArray? {
        val bytes = ByteBuffer.allocate(length)
        while (bytes.hasRemaining()) if (from.channel.read(bytes, at + bytes.position()) < 0) return null
        return bytes.array()
    }

    @Suppress("DEPRECATION")
    private fun pathOf(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** The listener's own music, and downloads that an extension is known to have made. */
    private fun mayShare(song: SongsModel, path: String): Boolean {
        val download = getIndexedDownloadEntries(app).firstOrNull { it.second == path }?.first
        if (download != null || DownloadFolder.isDocument(path) || DownloadRecognition.isInManagedPublicFolder(app, File(path)) ||
            DownloadRecognition.isAppPrivatePath(app, File(path))
        ) {
            val from = DownloadSources.get(app, (download ?: song).url)?.providerId ?: return false
            return from != ProviderDefaults.DIRECT_ID
        }
        return song.url.startsWith("content://") || song.url.startsWith("file://") || song.url.startsWith(".file")
    }

    internal companion object {
        private const val TAG = "SpotishitRoomSound"
        private const val PIECE = RoomRules.SOUND_PIECE_BYTES
        private const val ANY_AUDIO = "audio/octet-stream"
        private const val AT_ONCE = 2
        private const val KEPT = 3
        private const val WATCH_MS = 400L
        private const val IDLE_MS = 300L
        private const val AHEAD_MS = 60_000L
        private const val UNKNOWN_MS = 1_500L
        private const val OFFER_AGAIN_MS = 4_000L
        private const val RETRY_MS = 1_000L
        private const val MOST_RETRY_MS = 8_000L
        private const val NOT_HERE = -1
        private const val NO_ANSWER = -2

        /** The first two megabytes of the next song. */
        private const val OPENING = 8
        private val NONE = Sound("", 0L)

        /**
         * The pieces in the order in which the guests need them, as (of the current song, number): its
         * beginning and its end, which a player may read before anything else, then from the place that
         * plays ([at]) to [minute] pieces ahead, the opening of the next song, and the rest of both.
         */
        internal fun order(now: Int, at: Int, minute: Int, next: Int): Sequence<Pair<Boolean, Int>> = sequence {
            val from = at.coerceIn(0, maxOf(0, now - 1))
            if (now > 0) yieldAll(listOf(true to 0, true to now - 1))
            for (number in from until minOf(now, from + minute)) yield(true to number)
            if (next > 0) yieldAll(listOf(false to 0, false to next - 1))
            for (number in 1 until minOf(next, OPENING)) yield(false to number)
            for (number in from until now) yield(true to number)
            for (number in 0 until from) yield(true to number)
            for (number in OPENING until next) yield(false to number)
        }
    }
}
