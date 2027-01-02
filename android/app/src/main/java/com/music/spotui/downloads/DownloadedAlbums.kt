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

package com.music.spotui.downloads

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getIndexedDownloadEntries

/**
 * The songs of the albums that the listener downloaded, in their order on the album. The Library tells by them
 * whether an album is on the phone, and the album's page shows them without a connection.
 */
internal object DownloadedAlbums {
    private const val PREFS = "spotishit_downloaded_albums"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Notes the [songs] of the album [id], of which a download was asked for or is there. */
    fun note(context: Context, id: String, songs: List<SongsModel>) {
        val ids = songs.map { it.spotifyTrackId }.filter { it.isNotBlank() }.joinToString(",")
        if (id.isNotBlank() && ids.isNotEmpty()) prefs(context).edit().putString(id, ids).apply()
    }

    /** The noted albums, with the ids of their songs. Blocking. */
    fun noted(context: Context): Map<String, List<String>> =
        prefs(context).all.mapValues { (_, ids) -> (ids as? String).orEmpty().split(',') }

    /** The songs of the album [id] that are on the phone, in their order. Blocking. */
    fun songs(context: Context, id: String): List<SongsModel> {
        val wanted = prefs(context).getString(id, null)?.split(',') ?: return emptyList()
        val saved = getIndexedDownloadEntries(context).associate { (song, _) -> song.spotifyTrackId to song }
        return wanted.mapNotNull(saved::get)
    }
}
