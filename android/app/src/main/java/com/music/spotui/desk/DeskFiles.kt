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

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.tvsync.PhoneCacheCatalog
import com.music.spotui.tvsync.PhoneStreamRelay
import com.music.spotui.tvsync.RemoteDownloadEntry
import com.music.spotui.tvsync.TvLanHttp
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import com.music.spotui.tvsync.TvSyncStore
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject

/**
 * The songs of this phone that a computer can play: downloads, complete cached copies, and streams of
 * the phone's extensions, which the phone passes on. Nothing that came from Direct is among them; it
 * plays in this phone's own player only.
 */
internal object DeskFiles {
    private const val DIRECT = ProviderDefaults.DIRECT_ID

    /** Leaves out Direct, and with it the formats that the player of a web page cannot read. */
    private val COMPUTER = PhoneStreamRelay.Speaker(refused = setOf(DIRECT), computer = true)

    /** Whether a download may leave the phone. One without a record is a file of the listener's own. */
    fun mayLeave(context: Context, song: SongsModel): Boolean = DownloadSources.get(context, song.url)?.providerId != DIRECT

    /** The number of downloads in the last [index], which is asked for again when they change; -1 before the first one. */
    @Volatile
    private var savedCount = -1

    /** How many songs are saved on this phone. Blocking. */
    fun savedCount(context: Context): Int = savedCount.takeIf { it >= 0 } ?: saved(context).size

    private fun saved(context: Context) = TvSyncSnapshotBuilder.collectDownloads(context) { mayLeave(context, it) }.also { savedCount = it.size }

    /** The list for the question `index`. Blocking. */
    fun index(context: Context): JSONObject {
        val saved = saved(context)
        val ids = saved.mapNotNullTo(HashSet()) { it.spotifyTrackId.ifBlank { null } }
        val kept = PhoneCacheCatalog.entries(context, ::isShared).filter { it.spotifyTrackId !in ids }
        return JSONObject().put("songs", JSONArray(TvSyncStore.json.encodeToString(saved + kept)))
    }

    private fun isShared(source: String, quality: String): Boolean = COMPUTER.plays(source, quality)

    /** Answers the question `open` of the computer [pairId]. Blocking; the extensions can take a while. */
    fun open(context: Context, pairId: String, body: JSONObject): JSONObject {
        val query = mapOf(
            "spotifyId" to body.optString("spotifyId"),
            "title" to body.optString("title"),
            "artist" to body.optString("artist"),
            "album" to body.optString("album"),
            "cover" to body.optString("cover"),
            "durationMs" to body.optInt("durationMs").toString(),
            "explicit" to body.optBoolean("explicit").toString(),
        )
        // The computer has qualities of its own. One that names none gets the phone's: that of downloads for a
        // song that it keeps, that of streams for one that it only plays.
        val tier = DeskSetup.qualityNamed(body.optString("tier"))?.let(PluginRoutes::tierFor)
            ?: if (body.optBoolean("whole")) PluginRoutes.downloadTier(context) else PluginRoutes.playbackTier(context)
        val only = body.optJSONArray("only")?.let { ids -> List(ids.length()) { ids.optString(it) } }.orEmpty().filter { it != DIRECT }
        val found = if (body.optString("place") != "extensions") own(context, pairId, query)
        else if (only.isEmpty() && body.has("only")) null
        else extension(
            context, pairId, query, tier,
            if (only.isEmpty()) COMPUTER else PhoneStreamRelay.Speaker(COMPUTER.refused, only, computer = true, skipsMisses = body.optBoolean("skip")),
        )
        // A source that failed may have the song in a moment, unlike one that answered that it has none.
        return found ?: JSONObject().put("path", "").put("again", only.any { !PhoneStreamRelay.hasNothing(context, it, query, tier) })
    }

    private fun own(context: Context, pairId: String, query: Map<String, String>): JSONObject? {
        val id = query.getValue("spotifyId")
        val wanted = { song: SongsModel -> mayLeave(context, song) }
        TvSyncSnapshotBuilder.download(context, id, "", query.getValue("title"), query.getValue("artist"), wanted)?.let { entry ->
            val path = DeskMedia.offer(pairId) { range, headOnly, output ->
                TvSyncSnapshotBuilder.serveDownload(context, id, entry.url, entry.title, entry.singer, output, range, headOnly, wanted) { emptyMap() }
                    ?: TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
            }
            return answer(path, entry, "Phone")
        }
        val copy = PhoneCacheCatalog.find(context, id, ::isShared) ?: return null
        val path = DeskMedia.offer(pairId) { range, headOnly, output -> PhoneCacheCatalog.serve(context, copy, output, range, headOnly) }
        return answer(path, copy.entry, copy.entry.qualityLabel.substringBefore(SEPARATOR).trim())
    }

    private fun answer(path: String, entry: RemoteDownloadEntry, label: String) = JSONObject().put("path", path)
        .put("mime", entry.mimeType).put("source", "phone").put("label", label).put("quality", entry.qualityLabel).put("bytes", entry.bytes)

    /** Has the phone's sources, or those that [computer] names, look for the song in the quality [tier]. The stream that was found is then read through the phone. */
    private fun extension(context: Context, pairId: String, query: Map<String, String>, tier: String, computer: PhoneStreamRelay.Speaker): JSONObject? {
        val read = { range: String?, headOnly: Boolean, output: java.io.OutputStream ->
            PhoneStreamRelay.serve(context, query, range, headOnly, output, "a computer", computer, tier)
        }
        val head = ByteArrayOutputStream().also { read(null, true, it) }.toString("ISO-8859-1").split("\r\n")
        if (head.first().split(' ').getOrNull(1)?.startsWith("2") != true) return null
        val headers = head.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase(Locale.ROOT) to it.substringAfter(':').trim() }
        val label = headers[TvLanHttp.HEADER_QUALITY.lowercase(Locale.ROOT)].orEmpty()
        return JSONObject().put("path", DeskMedia.offer(pairId, read))
            .put("mime", headers[TvLanHttp.HEADER_MIME.lowercase(Locale.ROOT)] ?: headers["content-type"].orEmpty())
            .put("source", headers[PhoneStreamRelay.HEADER_SOURCE.lowercase(Locale.ROOT)].orEmpty())
            .put("label", label.substringBefore(SEPARATOR).trim())
            .put("quality", label.substringAfter(SEPARATOR, "").trim())
            .put("bytes", headers["content-length"]?.toLongOrNull() ?: 0L)
    }

    /** Stands between the source and the quality in a label, see [TvLanHttp.joinLabel]. */
    private const val SEPARATOR = "·"
}
