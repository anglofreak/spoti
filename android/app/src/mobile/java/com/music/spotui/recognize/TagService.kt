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
package com.music.spotui.recognize

import android.os.Build
import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.recognize.LookupAnswer.Why
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/**
 * Asks Shazam's public tag service. Only the fingerprint is sent, never the recording. The request
 * names this app in its user agent and carries the phone's time zone.
 */
internal object TagService : SongLookup {
    private const val TAG = "SpotishitRecognize"

    override fun ask(uri: String, sampleMs: Long): LookupAnswer {
        val now = System.currentTimeMillis()
        val body = JSONObject()
            .put("signature", JSONObject().put("samplems", sampleMs).put("timestamp", now).put("uri", uri))
            .put("timestamp", now / 1000)
            .put("timezone", TimeZone.getDefault().id)
        val address = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
            "${UUID.randomUUID().toString().uppercase(Locale.ROOT)}/${UUID.randomUUID()}" +
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Content-Language", "en_US")
            connection.setRequestProperty("User-Agent", "Spoti/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            when (val code = connection.responseCode) {
                204, 404 -> LookupAnswer.NoMatch
                429 -> LookupAnswer.Failed(Why.TOO_MANY)
                in 200..299 -> parse(connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) })
                else -> {
                    Log.w(TAG, "the service answered HTTP $code")
                    LookupAnswer.Failed(Why.SERVICE)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "the request failed: ${e.javaClass.simpleName}")
            LookupAnswer.Failed(Why.UNREACHABLE)
        } finally {
            connection.disconnect()
        }
    }

    /** The song in the service's answer; an answer without a `track` is no match. */
    internal fun parse(text: String): LookupAnswer {
        val answer = try {
            JSONObject(text)
        } catch (_: JSONException) {
            Log.w(TAG, "the service answered with something else than a song")
            return LookupAnswer.Failed(Why.SERVICE)
        }
        val track = answer.optJSONObject("track") ?: return LookupAnswer.NoMatch
        val title = track.text("title")
        if (title.isEmpty()) return LookupAnswer.NoMatch
        val images = track.optJSONObject("images")
        val cover = images?.text("coverarthq")?.takeIf { it.isNotEmpty() } ?: images?.text("coverart").orEmpty()
        return LookupAnswer.Match(NamedSong(title, track.text("subtitle"), albumOf(track), track.text("isrc"), cover))
    }

    /** The text [name], or "" when it is missing or null, for which optString gives the word "null". */
    private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

    private fun albumOf(track: JSONObject): String {
        var album = ""
        val sections = track.optJSONArray("sections") ?: return album
        for (i in 0 until sections.length()) {
            val section = sections.optJSONObject(i) ?: continue
            if (section.optString("type") != "SONG") continue
            val metadata = section.optJSONArray("metadata") ?: continue
            for (j in 0 until metadata.length()) {
                val entry = metadata.optJSONObject(j) ?: continue
                if (entry.optString("title") == "Album") album = entry.text("text")
            }
        }
        return album
    }
}
