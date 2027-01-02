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

package com.music.spotui.tvsync

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.desk.DeskLink
import com.music.spotui.desk.DeskRows
import com.music.spotui.desk.linkNow
import com.music.spotui.stream.Lang
import com.music.spotui.update.ShownError
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Playback state of a paired TV or a linked computer as reported to the phone. */
data class TvRemoteState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUri: String = "",
    val spotifyTrackId: String = "",
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    /** Shuffle mode: "off", "shuffle" or "smart_shuffle"; empty from TVs that do not report it. */
    val shuffleMode: String = "",
    /** Repeat mode: a [com.music.spotui.di.TrackRepeat] name; empty from TVs that do not report it. */
    val repeatMode: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val source: String = "",
    val quality: String = "",
    val volume: Int = 0,
    val volumeMax: Int = 0,
    val interfaceRunning: Boolean = false,
    /** The TV's queue around its current track, present when the state was requested in full. */
    val queue: List<SongsModel> = emptyList(),
    /** Index of the current track in [queue], or -1. */
    val queueIndex: Int = -1,
    /** How fast the device plays: 1.25 with Nightcore. */
    val rate: Float = 1f,
    /** The moment at which the device was at [positionMs], on this phone's clock ([linkNow]); 0 when it does not say. */
    val at: Double = 0.0,
    /** The moment at which the device last started to play, on the same clock; 0 when it does not say. */
    val since: Double = 0.0,
    /** The device plays, but is loading and does not move on. */
    val buffering: Boolean = false,
    /** False while the music of the computer's account plays on another device. */
    val here: Boolean = true,
    /** The song that the device plays next, ready to go on with. */
    val nextTrackId: String = "",
) {
    /** The position at [now], a moment of [linkNow], when [positionMs] was read at [from]. */
    fun positionAt(now: Double, from: Double): Long {
        val passed = if (playing && !buffering) (now - from).coerceAtLeast(0.0) * rate else 0.0
        val position = positionMs + passed.roundToLong()
        return if (durationMs > 0L) position.coerceAtMost(durationMs) else position
    }

    /** The position at [now], a moment of [linkNow], with fractions and also past the end of the song. */
    internal fun exactAt(now: Double): Double = positionMs + if (playing && !buffering) (now - at) * rate else 0.0

    companion object {
        /** Reads what a TV says, or with [computer] what a linked computer says, whose rows are read by [DeskRows]. */
        fun fromJson(o: JSONObject, computer: Boolean = false): TvRemoteState {
            val at = o.optInt("queueIndex", -1)
            val (songs, index) = if (computer) DeskRows.parse(o.optJSONArray("queue"), at) else TvRemote.parseSongs(o.optJSONArray("queue")) to at
            return state(o, songs, index)
        }

        private fun state(o: JSONObject, songs: List<SongsModel>, index: Int) = TvRemoteState(
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album"),
            coverUri = o.optString("coverUri"),
            spotifyTrackId = o.optString("spotifyTrackId"),
            playing = o.optBoolean("playing"),
            shuffle = o.optBoolean("shuffle"),
            repeat = o.optBoolean("repeat"),
            shuffleMode = o.optString("shuffleMode"),
            repeatMode = o.optString("repeatMode"),
            positionMs = o.optLong("positionMs"),
            durationMs = o.optLong("durationMs"),
            source = o.optString("source"),
            quality = o.optString("quality"),
            volume = o.optInt("volume"),
            volumeMax = o.optInt("volumeMax"),
            interfaceRunning = o.optBoolean("interfaceRunning"),
            queue = songs,
            queueIndex = index,
            rate = o.optDouble("rate", 1.0).takeIf { it.isFinite() && it > 0.0 }?.toFloat() ?: 1f,
            at = o.optDouble("at", 0.0).takeIf { it.isFinite() } ?: 0.0,
            since = o.optDouble("since", 0.0).takeIf { it.isFinite() } ?: 0.0,
            buffering = o.optBoolean("buffering"),
            here = o.optBoolean("here", true),
            nextTrackId = o.optString("nextTrackId"),
        )
    }
}

/**
 * Phone-side client for controlling a paired TV over the local network.
 *
 * Requests are signed with the pairing key and the command body is AES-GCM encrypted with it.
 * The TV's clock offset is measured once per TV (`GET /v1/tv/time`) and every signature and
 * command stamp uses TV time, so a television whose clock is off still accepts the phone.
 */
object TvRemoteClient {

    /** A computer answers a list of songs once the first one is heard, which can take a source a while. */
    private const val COMPUTER_TIMEOUT_MS = 15_000L

    private val clockOffsets = ConcurrentHashMap<String, Long>()

    /** Reads the TV's current playback state. */
    suspend fun state(tv: PairedTv, full: Boolean = false): Result<TvRemoteState> =
        send(tv, JSONObject().put("cmd", "state").put("full", full))

    /** Sends this phone's sound settings (equalizer, effects, speed) to [tv]. */
    suspend fun sound(tv: PairedTv, prefs: JSONObject): Result<TvRemoteState> =
        send(tv, JSONObject().put("cmd", "sound").put("prefs", prefs))

    /** Sends a simple command such as `toggle`, `next`, `previous` or `pause`. */
    suspend fun command(tv: PairedTv, cmd: String, extra: Map<String, Any> = emptyMap()): Result<TvRemoteState> {
        val body = JSONObject().put("cmd", cmd)
        for ((k, v) in extra) body.put(k, v)
        return send(tv, body)
    }

    /**
     * Starts [songs] at [index] on the TV, from [positionMs], and opens its Now Playing screen. A
     * computer is told as well when the position was read ([at], see [linkNow]) and at which speed the
     * song goes on, so it starts where the phone is by then.
     */
    suspend fun playQueue(
        tv: PairedTv,
        songs: List<SongsModel>,
        index: Int,
        positionMs: Long,
        at: Double = 0.0,
        sound: JSONObject? = null,
    ): Result<TvRemoteState> {
        // Long queues are trimmed around the current track to keep the request small.
        val start = (index - 50).coerceAtLeast(0)
        val window = songs.subList(start, (start + 300).coerceAtMost(songs.size))
        val body = JSONObject()
            .put("cmd", "playQueue")
            .put("songs", if (tv.isComputer) DeskRows.toJson(window) else TvRemote.songsToJson(window))
            .put("index", index - start)
            .put("positionMs", positionMs)
        if (at > 0.0) body.put("at", at)
        if (sound != null) body.put("sound", sound)
        return send(tv, body)
    }

    /**
     * Posts what [content] returns, encrypted, to [tv]. The request is signed with the time in the
     * TV's clock. A refusal can mean that this clock was put right since it was read, so it is read
     * again and the request sent once more.
     */
    internal suspend fun post(
        tv: PairedTv, path: String, connectTimeoutMs: Int, readTimeoutMs: Int, content: suspend () -> ByteArray,
    ): TvLanHttp.Response {
        val readBefore = clockOffsets.containsKey(tv.pairId)
        val answer = postOnce(tv, path, connectTimeoutMs, readTimeoutMs, content)
        if (answer.statusCode != 401 && answer.statusCode != 403) return answer
        clockOffsets.remove(tv.pairId)
        return if (readBefore) postOnce(tv, path, connectTimeoutMs, readTimeoutMs, content) else answer
    }

    private suspend fun postOnce(
        tv: PairedTv, path: String, connectTimeoutMs: Int, readTimeoutMs: Int, content: suspend () -> ByteArray,
    ): TvLanHttp.Response {
        val key = TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64)
        val body = TvSyncCrypto.encryptAesGcm(key, content())
        val ts = (System.currentTimeMillis() + clockOffset(tv)) / 1000L
        val headers = mapOf(
            "Content-Type" to "application/octet-stream",
            TvLanHttp.HEADER_PAIR_ID to tv.pairId,
            TvLanHttp.HEADER_TIMESTAMP to ts.toString(),
            TvLanHttp.HEADER_AUTH to TvSyncCrypto.signRequest(key, "POST", path, ts),
        )
        return TvLanHttp.execute(tv.tvHost, tv.tvPort, "POST", path, headers, body, connectTimeoutMs, readTimeoutMs)
    }

    private suspend fun clockOffset(tv: PairedTv): Long {
        clockOffsets[tv.pairId]?.let { return it }
        val offset = withContext(Dispatchers.IO) {
            runCatching {
                val before = System.currentTimeMillis()
                val resp = TvLanHttp.execute(tv.tvHost, tv.tvPort, "GET", "/v1/tv/time", connectTimeoutMs = 1_500, readTimeoutMs = 2_500)
                val after = System.currentTimeMillis()
                if (!resp.isSuccessful) return@runCatching 0L
                val tvNow = JSONObject(String(resp.body, StandardCharsets.UTF_8)).optLong("now")
                if (tvNow <= 0L) 0L else tvNow - (before + after) / 2L
            }.getOrDefault(0L)
        }
        clockOffsets[tv.pairId] = offset
        return offset
    }

    private suspend fun send(tv: PairedTv, body: JSONObject): Result<TvRemoteState> = withContext(Dispatchers.IO) {
        runCatching {
            if (tv.isComputer) {
                val link = DeskLink.session(tv.pairId) ?: throw ShownError(Lang.format("Couldn't reach {}", tv.label))
                return@runCatching TvRemoteState.fromJson(link.ask("cmd", body, COMPUTER_TIMEOUT_MS), computer = true)
            }
            val key = TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64)
            body.put("nonce", UUID.randomUUID().toString())
            val resp = post(tv, "/v1/remote", connectTimeoutMs = 2_000, readTimeoutMs = 6_000) {
                body.put("sentAt", System.currentTimeMillis() + clockOffset(tv)).toString().toByteArray(StandardCharsets.UTF_8)
            }
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ShownError(Lang.format("Pair {} again", tv.label))
            }
            if (!resp.isSuccessful) throw IllegalStateException("${tv.tvName} answered HTTP ${resp.statusCode}.")
            val plain = TvSyncCrypto.decryptAesGcm(key, resp.body)
            TvRemoteState.fromJson(JSONObject(String(plain, StandardCharsets.UTF_8)))
        }
    }
}
