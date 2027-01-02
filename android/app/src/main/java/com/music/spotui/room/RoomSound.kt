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

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.desk.DeskSongs
import com.music.spotui.net.SharedHttp
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The songs of a Jam as its host's player has them. A guest plays the same file, so everybody hears
 * the same recording whatever extensions they have. The pieces come from the Jam's server while
 * the song plays and are kept nowhere. See server/PROTOCOL.md, section 6.5.
 */
@OptIn(UnstableApi::class)
object RoomSound : RoomSharedSound {
    private const val TAG = "SpotishitRoomSound"

    /** What the player shows as the source of such a song. */
    const val SOURCE = "Jam"

    private const val PIECE = RoomRules.SOUND_PIECE_BYTES

    /** Pieces that are kept in memory, because the player reads a file's beginning and end more than once. */
    private const val KEPT_PIECES = 8

    /** The server answers a request for a piece that is still missing after 20 s. */
    private const val ANSWER_S = 30L

    /** One file that the host shares, as [soundId] on the server at [base]. */
    class Copy internal constructor(val soundId: String, val size: Long, val mime: String, internal val base: String)

    /** What a guest knows: where the files are, which room address a song has, and what the host said so far. */
    private class Guest(val base: String, val idOf: (SongsModel) -> String) {
        val copies = ConcurrentHashMap<String, Copy>()
        /** Songs about which the host said something, or which were waited for long enough. */
        val told: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** False once the host stayed silent, as an app without this feature does. */
        @Volatile
        var speaks = true
        val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    @Volatile
    private var guest: Guest? = null

    private val client: OkHttpClient by lazy { SharedHttp.base.newBuilder().readTimeout(ANSWER_S, TimeUnit.SECONDS).build() }

    private val pieces = object : LinkedHashMap<String, ByteArray>(KEPT_PIECES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>): Boolean = size > KEPT_PIECES
    }
    private val running: MutableMap<Call, String> = ConcurrentHashMap()

    /** This listener follows a room at [server], whose songs [idOf] names. */
    fun follow(server: String, idOf: (SongsModel) -> String) {
        guest = Guest(webAddress(server), idOf)
    }

    /** The Jam is over for this listener, or they lead it now. */
    fun leave() {
        if (guest == null) return
        guest = null
        running.keys.forEach { it.cancel() }
        synchronized(pieces) { pieces.clear() }
    }

    /** What the host shares now. Returns whether anything is different. */
    fun set(sounds: List<SharedSound>): Boolean {
        val now = guest ?: return false
        if (sounds.isNotEmpty()) now.speaks = true
        val shared = sounds.filter { it.soundId.isNotEmpty() }.associateBy { RoomRules.bareId(it.trackId) }
        val before = now.copies.mapValues { it.value.soundId }
        now.copies.keys.retainAll(shared.keys)
        for ((id, sound) in shared) {
            if (now.copies[id]?.soundId != sound.soundId) now.copies[id] = Copy(sound.soundId, sound.size, sound.mime, now.base)
        }
        val newlyTold = now.told.addAll(sounds.map { RoomRules.bareId(it.trackId) })
        return newlyTold || before != now.copies.mapValues { it.value.soundId }
    }

    /** The host's file of [song], or null when there is none or it did not play here. Any thread. */
    @JvmStatic
    fun find(song: SongsModel?): Copy? {
        val now = guest ?: return null
        if (song == null || now.copies.isEmpty()) return null
        return now.copies[now.idOf(song)]?.takeUnless { it.soundId in now.failed }
    }

    /** The name of the host's file of [song] on the server, which changes with the file. */
    @JvmStatic
    fun fileOf(song: SongsModel?): String? = find(song)?.soundId

    /** Whether the host has still to say if it shares [song]. Any thread. */
    @JvmStatic
    fun undecided(song: SongsModel?): Boolean = song != null && guest?.let { undecided(it.idOf(song)) } == true

    override fun undecided(trackId: String): Boolean {
        val now = guest ?: return false
        return now.speaks && RoomRules.bareId(trackId) !in now.told
    }

    /** The host said nothing about [trackId] in time, so the listener's own sources play it. */
    override fun goOnWithout(trackId: String) {
        val now = guest ?: return
        if (now.told.isEmpty()) now.speaks = false
        now.told.add(RoomRules.bareId(trackId))
    }

    /** The host's file of [song] does not play here: what waits for it ends, and the own sources follow. */
    fun giveUp(song: SongsModel?) {
        if (song != null) guest?.let { giveUp(it.idOf(song)) }
    }

    override fun giveUp(trackId: String) {
        val now = guest ?: return
        val copy = now.copies[RoomRules.bareId(trackId)] ?: return
        if (!now.failed.add(copy.soundId)) return
        Log.w(TAG, "the host's file does not play here")
        running.filterValues { it == copy.soundId }.keys.forEach { it.cancel() }
    }

    /** Reads [copy] for the player. [mediaId] names the request it belongs to. */
    @JvmStatic
    fun source(copy: Copy, mediaId: String): MediaSource {
        val item = MediaItem.Builder()
            .setUri(Uri.Builder().scheme("jam").authority("sound").appendPath(copy.soundId).build())
            .setMediaId(mediaId)
            .setMimeType(copy.mime)
            .build()
        return ProgressiveMediaSource.Factory(DataSource.Factory { DeskSongs.Reader(copy.size) { at, length -> read(copy, at, length) } })
            .createMediaSource(item)
    }

    internal suspend fun read(copy: Copy, at: Long, length: Long): ByteArray {
        val number = at / PIECE
        val piece = piece(copy, number)
        val from = (at - number * PIECE).toInt()
        if (from >= piece.size) throw IOException("a piece is too short")
        return piece.copyOfRange(from, minOf(piece.size.toLong(), from + length).toInt())
    }

    private suspend fun piece(copy: Copy, number: Long): ByteArray {
        val name = "${copy.soundId}/$number"
        synchronized(pieces) { pieces[name] }?.let { return it }
        while (true) {
            // The player asks a second time after other errors, but not for a file that is not there.
            if (guest?.failed?.contains(copy.soundId) != false) throw FileNotFoundException("the host's file is not used")
            val answer = try {
                call(copy.soundId, Request.Builder().url("${copy.base}/sound/$name").build())
            } catch (_: IOException) {
                delay(1_000L)
                continue
            }
            when (answer.code) {
                200 -> if (answer.body.size == sizeOf(copy.size, number)) {
                    synchronized(pieces) { pieces[name] = answer.body }
                    return answer.body
                } else delay(1_000L)
                204 -> Unit
                404 -> {
                    guest?.failed?.add(copy.soundId)
                    throw FileNotFoundException("the host's file is gone")
                }
                else -> delay(1_000L)
            }
        }
    }

    /** Gives the server piece [number] of a file that this app shares. Returns the HTTP status; throws without an answer. */
    internal suspend fun send(server: String, sound: SoundOfferedPayload, number: Long, bytes: ByteArray): Int =
        call(
            sound.soundId,
            Request.Builder().url("${webAddress(server)}/sound/${sound.soundId}/$number/${sound.key}").post(bytes.toRequestBody()).build(),
        ).code

    private class Answer(val code: Int, val body: ByteArray)

    private suspend fun call(soundId: String, request: Request): Answer = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        running[call] = soundId
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                running.remove(call)
                waiting.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching { response.use { Answer(it.code, it.body.bytes()) } }
                running.remove(call)
                answer.fold({ waiting.resume(it) }, { waiting.resumeWithException(it) })
            }
        })
    }

    /** The bytes that piece [number] of a file of [size] bytes has. */
    internal fun sizeOf(size: Long, number: Long): Int = (size - number * PIECE).coerceIn(0L, PIECE.toLong()).toInt()

    /** The address for the pieces beside the room's own, `wss://host/ws`. */
    internal fun webAddress(server: String): String =
        server.replaceFirst("ws", "http").substringBefore('?').removeSuffix("/").removeSuffix("/ws")
}
