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
import android.os.Handler
import android.os.Looper
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.DownloadPlace
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.DownloadPanel
import org.json.JSONArray
import org.json.JSONObject

/**
 * The songs that the listener keeps in Google Drive, for a linked computer. The computer reads them from
 * Drive itself with the phone's permission, which covers only the files that this app put there. Songs
 * are sent to Drive by the phone, in the same way as from its own lists.
 */
internal object DeskDrive {
    /** How often a running batch is told. */
    private const val TELL_MS = 500L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val batches = ArrayList<DownloadBatch>()
    private var told = ""

    /** What was told last about each song, so that only changes are sent. */
    private val toldRows = HashMap<String, String>()
    private val follow = Runnable(::tellProgress)

    /** Answers the question `drive`. Blocking: Google Play services can be asked for a new permission. */
    fun answer(context: Context, body: JSONObject): JSONObject {
        body.optJSONArray("save")?.let { rows ->
            if (!Drive.connected(context)) throw IllegalStateException("not connected")
            val songs = DeskRows.parse(rows).first.filter(DriveDownloads::hasPlace)
            if (songs.isNotEmpty()) main.post { save(context, DriveDownloads, songs) }
            return JSONObject()
        }
        if (body.has("stop")) {
            val ids = ids(body.optJSONArray("stop"))
            main.post {
                if (ids == null) batches.forEach(DownloadBatch::stop)
                else batches.forEach { batch -> batch.items.filter { it.song.spotifyTrackId in ids }.forEach(batch::stop) }
            }
            return JSONObject()
        }
        ids(body.optJSONArray("remove"))?.let { ids ->
            val songs = DriveCopies.all(context).map { it.song }.filter { it.spotifyTrackId in ids }.distinctBy { it.spotifyTrackId }
            if (songs.isNotEmpty()) main.post { DriveDownloads.remove(context, songs) {} }
            return JSONObject()
        }
        val out = JSONObject().put("connected", Drive.connected(context))
        if (!out.getBoolean("connected")) return out
        val token = runCatching { Drive.token(context, renew = body.optBoolean("renew")) }.getOrNull()
        out.put("token", token.orEmpty()).put("forMs", if (token == null) 0L else Drive.tokenLife())
        if (body.optBoolean("songs")) {
            out.put("songs", JSONArray(shared(DriveCopies.all(context)).map(::row)))
            // A computer that has just come knows nothing about the songs on their way.
            main.post(toldRows::clear)
        }
        return out
    }

    private fun ids(rows: JSONArray?): Set<String>? = rows?.let { all -> (0 until all.length()).mapTo(HashSet()) { all.optString(it) } }

    /** The copies that a computer may play. */
    fun shared(copies: List<DriveCopy>): List<DriveCopy> =
        copies.filter { it.usable && it.name.provider != ProviderDefaults.DIRECT_ID }

    private fun row(copy: DriveCopy): JSONObject = JSONObject()
        .put("spotifyTrackId", copy.name.trackId)
        .put("file", copy.file)
        .put("quality", copy.audio.format)
        .put("mime", copy.mime)
        .put("bytes", copy.bytes)
        .put("source", copy.source)
        .put("title", copy.song.title)
        .put("album", copy.song.album)
        .put("singer", copy.song.singer)
        .put("coverUri", copy.song.coverUri)
        .put("durationMs", copy.song.durationMs)
        .apply { if (copy.unchecked) put("unchecked", true) }

    private fun save(context: Context, place: DownloadPlace, songs: List<com.music.spotui.data.entity.SongsModel>) {
        // The totals begin anew with the first songs after everything before them ended.
        if (batches.none { !it.scanned || it.active }) {
            batches.clear()
            toldRows.clear()
        }
        val batch = DownloadPanel.begin(place, context, songs)
        if (batch !in batches) batches += batch
        main.removeCallbacks(follow)
        tellProgress()
    }

    private fun tellProgress() {
        val active = batches.any { !it.scanned && !it.scanFailed || it.active }
        val now = progress(active, batches)
        val rows = rows(batches).filter { (id, row) -> toldRows.put(id, row.toString()) != row.toString() }.values
        val text = now.toString()
        if (text != told || rows.isNotEmpty()) DeskLink.tellAll("drive", now.put("rows", JSONArray(rows)))
        told = if (active) text else ""
        if (active) main.postDelayed(follow, TELL_MS) else toldRows.clear()
    }

    /** The totals of [batches], without the songs that were in Drive before. A song that was asked for again counts once. */
    fun progress(active: Boolean, batches: List<DownloadBatch>): JSONObject {
        val songs = latest(batches).values.map { it.second.status }
        return JSONObject()
            .put("active", active)
            .put("saved", songs.count { it == DownloadBatch.Status.DONE })
            .put("total", songs.count { it != DownloadBatch.Status.SKIPPED })
            .put("failed", songs.count { it == DownloadBatch.Status.FAILED })
    }

    /** Each song of [batches] as it was asked for last. */
    private fun latest(batches: List<DownloadBatch>): Map<String, Pair<DownloadBatch, DownloadBatch.Item>> {
        val songs = LinkedHashMap<String, Pair<DownloadBatch, DownloadBatch.Item>>()
        for (batch in batches) for (item in batch.items) songs[item.song.spotifyTrackId] = batch to item
        return songs
    }

    /**
     * What is done for each song of [batches], by its id, with the words of the download list on this phone: `state`
     * is `waits`, `loads`, `done`, `failed` or `gone`, `part` the share that is sent, `by` the source at work, and
     * `step` or `error` what is done or why it failed.
     */
    fun rows(batches: List<DownloadBatch>): Map<String, JSONObject> = latest(batches).mapValues { (id, song) ->
        val (batch, item) = song
        val row = batch.place.board.row(item.url).value
        val state = when (item.status) {
            DownloadBatch.Status.QUEUED -> "waits"
            DownloadBatch.Status.RUNNING -> "loads"
            DownloadBatch.Status.DONE, DownloadBatch.Status.SKIPPED -> "done"
            DownloadBatch.Status.FAILED -> if (item.waitingRetry) "waits" else "failed"
            DownloadBatch.Status.CANCELLED, DownloadBatch.Status.REMOVED -> "gone"
        }
        JSONObject().put("id", id).put("state", state).apply {
            if (state == "loads") {
                put("part", Math.round((row?.progress ?: -1f) * 100) / 100.0)
                when (val work = row?.work) {
                    is DownloadBoard.Work.From -> put("by", work.source)
                    is DownloadBoard.Work.Waiting -> put("by", work.source).put("step", "Waiting")
                    is DownloadBoard.Work.InLine -> put("by", work.source.orEmpty()).put("step", "Waiting")
                    DownloadBoard.Work.Offline -> put("step", "You're offline")
                    DownloadBoard.Work.Saving -> put("step", "Saving")
                    DownloadBoard.Work.Sending -> put("step", "Uploading")
                    null -> Unit
                }
            }
            if (state == "failed") put("error", item.error.orEmpty())
        }
    }
}
