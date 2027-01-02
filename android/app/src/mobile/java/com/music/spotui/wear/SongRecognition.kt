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
package com.music.spotui.wear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.music.spotui.recognize.LookupAnswer
import com.music.spotui.recognize.LookupAnswer.Why
import com.music.spotui.recognize.SongLookup
import com.music.spotui.stream.Lang
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Looks up for the watch which song an audio fingerprint belongs to.
 *
 * The watch makes the fingerprint from its microphone (see RecognitionSignature in the watch app)
 * and [SongLookup.service] is asked, as for a song that the phone hears itself. The answer is turned
 * into the reply the watch shows: title, artist, album, ISRC and a small JPEG of the cover.
 */
object SongRecognition {
    private const val COVER_PX = 160

    /** The reply for the watch: `match` plus the song, or `error`. Blocking; call off the main thread. */
    fun recognize(uri: String, sampleMs: Long, lookup: SongLookup = SongLookup.service): JSONObject {
        if (!uri.startsWith("data:audio/vnd.shazam.sig;base64,")) return JSONObject().put("error", Lang.t("Not a fingerprint"))
        return when (val answer = lookup.ask(uri, sampleMs)) {
            LookupAnswer.NoMatch -> JSONObject().put("match", false)
            is LookupAnswer.Failed -> JSONObject().put("error", Lang.t(textOf(answer.why)))
            is LookupAnswer.Match -> replyOf(answer)
        }
    }

    private fun textOf(why: Why): String = when (why) {
        Why.TOO_MANY -> "Too many tries. Wait a minute and try again."
        Why.SERVICE -> "The recognition service is not answering"
        Why.UNREACHABLE -> "Your phone could not reach the recognition service"
    }

    private fun replyOf(answer: LookupAnswer.Match): JSONObject {
        val song = answer.song
        val reply = JSONObject()
            .put("match", true)
            .put("title", song.title)
            .put("artist", song.artist)
            .put("album", song.album)
            .put("isrc", song.isrc)
            .put("cover", song.cover)
        if (song.cover.startsWith("https://")) smallCover(song.cover)?.let { reply.put("coverJpeg", it) }
        return reply
    }

    /** The cover as a small base64 JPEG for the watch, or null. */
    private fun smallCover(address: String): String? = runCatching {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        val bytes = try {
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
        val small = Bitmap.createScaledBitmap(full, COVER_PX, COVER_PX, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()
}
