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

import android.content.Context
import android.util.Log
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A song that was heard at the time [at], with the entry of the catalog or the file of this phone that it was found as, if any. */
internal data class HeardSong(
    val at: Long,
    val song: NamedSong,
    val trackId: String = "",
    val url: String = "",
    val songId: Int = 0,
    /** The picture of the row, where it is another one than the cover the song is played with. */
    val picture: String = "",
) {
    /** The same as a row of a history. */
    fun entry() = HistoryEntry(at, songId, song.title, song.artist, song.album, picture.ifEmpty { song.cover }, url, trackId)

    /** What plays it, or null when it was not found. */
    fun track(): SongsModel? =
        if (url.isEmpty()) null else SongsModel(songId, song.title, song.album, song.artist, song.cover, url, trackId)
}

/**
 * The picture that shows [track], which was found for [named]. A file of this phone has an address for its
 * cover even when it contains none, so the picture that came with the name is shown for it.
 */
internal fun pictureOf(track: SongsModel, named: NamedSong): String =
    if (track.coverUri.startsWith("http") || named.cover.isEmpty()) track.coverUri else named.cover

/**
 * The songs that were heard last, on this phone only: they are in no backup, no account and no debug
 * report. The file is read when the page is opened, and without a heard song there is none. All
 * functions are blocking.
 */
internal object HeardSongs {
    private const val TAG = "SpotishitRecognize"
    private const val FILE = "heard-songs.json"
    private const val MOST = 50

    /** The songs, the last one first. */
    @Synchronized
    fun all(context: Context): List<HeardSong> {
        val file = file(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val stored = JSONArray(file.readText())
            (0 until stored.length()).mapNotNull { index -> stored.optJSONObject(index)?.let(::read) }.distinctBy { it.at }
        }.onFailure { Log.w(TAG, "the heard songs could not be read: ${it.javaClass.simpleName}") }.getOrDefault(emptyList())
    }

    /** Puts [heard] into the list, in place of what was heard at the same time and of the same song from before. */
    @Synchronized
    fun add(context: Context, heard: HeardSong): List<HeardSong> =
        store(context, (listOf(heard) + all(context).filterNot { it.at == heard.at || it.isSame(heard) }).sortedByDescending { it.at }.take(MOST))

    /** Puts [heard] in place of what was heard at the same time, if the listener has not removed that meanwhile. */
    @Synchronized
    fun replace(context: Context, heard: HeardSong): List<HeardSong> =
        all(context).let { songs -> if (songs.any { it.at == heard.at }) add(context, heard) else songs }

    @Synchronized
    fun remove(context: Context, at: Long): List<HeardSong> = store(context, all(context).filterNot { it.at == at })

    @Synchronized
    fun clear(context: Context): List<HeardSong> = store(context, emptyList())

    private fun HeardSong.isSame(other: HeardSong) = song.title == other.song.title && song.artist == other.song.artist

    private fun store(context: Context, songs: List<HeardSong>): List<HeardSong> {
        runCatching {
            if (songs.isEmpty()) file(context).delete() else AtomicFiles.writeText(file(context), JSONArray(songs.map(::write)).toString())
        }.onFailure { Log.w(TAG, "the heard songs could not be stored: ${it.javaClass.simpleName}") }
        return songs
    }

    private fun write(heard: HeardSong) = JSONObject()
        .put("at", heard.at).put("title", heard.song.title).put("artist", heard.song.artist).put("album", heard.song.album)
        .put("isrc", heard.song.isrc).put("cover", heard.song.cover).put("track", heard.trackId).put("url", heard.url).put("id", heard.songId)
        .apply { if (heard.picture.isNotEmpty()) put("picture", heard.picture) }

    private fun read(json: JSONObject): HeardSong? {
        val title = json.optString("title").ifEmpty { return null }
        return HeardSong(
            json.optLong("at"),
            NamedSong(title, json.optString("artist"), json.optString("album"), json.optString("isrc"), json.optString("cover")),
            json.optString("track"), json.optString("url"), json.optInt("id"), json.optString("picture"),
        )
    }

    private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
}
