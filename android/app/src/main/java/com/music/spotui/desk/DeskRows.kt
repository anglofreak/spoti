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

import com.music.spotui.connect.connectId
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LocalShuffle
import com.music.spotui.tvsync.TvRemote
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rows of a list as they travel between this phone and a computer. A computer knows a song by its
 * catalog id only, so the phone's own row number and address are made from that id, exactly as the
 * app makes them for a song it looked up itself. The same song is then the same row in every list.
 */
internal object DeskRows {
    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")
    private const val MAX_ROWS = 1_000

    /** [songs] for the computer. An episode carries `episode:<id>` where a song carries its id. */
    fun toJson(songs: List<SongsModel>): JSONArray {
        val rows = TvRemote.songsToJson(songs)
        songs.forEachIndexed { row, song -> rows.getJSONObject(row).put("spotifyTrackId", song.connectId) }
        return rows
    }

    /** The songs of [rows], and which of them the row [index] is; -1 when that row could not be read. */
    fun parse(rows: JSONArray?, index: Int = -1): Pair<List<SongsModel>, Int> {
        val songs = ArrayList<SongsModel>(rows?.length() ?: 0)
        var at = -1
        for (row in 0 until minOf(rows?.length() ?: 0, MAX_ROWS)) {
            val song = rows?.optJSONObject(row)?.let(::song) ?: continue
            if (row == index) at = songs.size
            songs += song
        }
        return songs to at
    }

    /** One row, or null when it names nothing that can be played. */
    fun song(row: JSONObject): SongsModel? {
        val address = row.optString("url")
        val told = row.optString("spotifyTrackId").removePrefix("spotify:track:")
        val episode = listOf(told, address).firstNotNullOfOrNull(::episodeId)
        val track = told.takeIf { episode == null && CATALOG_ID.matches(it) }
        val title = row.optString("title")
        val singer = row.optString("singer")
        val url = when {
            episode != null -> "episode:$episode"
            track != null -> SongPlayer.buildSpotifyPlayQuery(track, title, singer)
            else -> address.ifBlank { return null }
        }
        return SongsModel(
            id = when {
                episode != null -> number("episode:$episode")
                track != null -> number("track:$track")
                else -> row.optInt("id").takeIf { it > 0 } ?: number(url)
            },
            title = title,
            album = row.optString("album"),
            singer = singer,
            coverUri = row.optString("coverUri"),
            url = url,
            spotifyTrackId = track.orEmpty(),
            explicit = row.optBoolean("explicit"),
            durationMs = row.optInt("durationMs"),
        )
    }

    private fun episodeId(address: String): String? =
        address.removePrefix("spotify:").takeIf { it.startsWith("episode:") }?.removePrefix("episode:")?.takeIf(CATALOG_ID::matches)

    private fun number(name: String): Int = name.hashCode() and Int.MAX_VALUE

    /**
     * Makes [songs] the queue in exactly this order, with the row [row] as the current one. The other
     * device has shuffled the list already, so it is only marked as shuffled here ([shuffle] is the
     * mode there, or null when it did not say). Main thread.
     */
    fun take(state: CurrentSongState, songs: List<SongsModel>, row: Int, shuffle: String?) {
        if (!shuffle.isNullOrBlank()) LocalShuffle.adoptRemote(shuffle)
        val mixed = LocalShuffle.enabled()
        state.noteStartedList(null)
        state.applyQueueState(songs, null, row, mixed)
        LocalShuffle.noted(state, mixed, songs)
    }
}
