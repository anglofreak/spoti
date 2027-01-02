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

package com.music.spotui.data.api

import android.content.Context
import com.metrolist.spotify.Spotify
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** A song of an artist with what a list of their songs is ordered by. [released] is a date such as "2015-05-17". */
data class ArtistSong(val song: SongsModel, val plays: Long, val released: String)

/** The songs of an artist, and whether more of them are still being read. */
data class ArtistSongList(val songs: List<ArtistSong>, val complete: Boolean)

/**
 * All songs of an artist, the most played first. The catalog has no list of them, so the releases
 * are read one after the other, a few at a time; the list grows meanwhile. The lists of the last
 * artists are kept for the session.
 */
internal object ArtistSongLists {
    private const val AT_ONCE = 4

    /** The list is shown again after this many releases, so that its rows do not jump all the time. */
    private const val SHOWN_EVERY = 12

    private val kept = PageCache<ArtistSongList>(4)

    /** The songs of [artist], whose page has its whole discography. */
    fun of(context: Context, artist: ArtistOverviewModel): Flow<ArtistSongList> = flow {
        kept.get(artist.id, System.currentTimeMillis())?.let { emit(it); return@flow }
        val releases = (artist.leadingReleases + artist.discography).filter { it.spotifyId.isNotEmpty() }.distinctBy { it.spotifyId }
        val found = ArrayList<ArtistSong>()
        var failed = 0
        releases.chunked(AT_ONCE).forEachIndexed { index, some ->
            val answers = coroutineScope { some.map { release -> async { read(context, artist, release) } }.awaitAll() }
            failed += answers.count { it == null }
            // Without a connection no release answers, and the list ends with what is there.
            if (failed >= AT_ONCE && found.isEmpty()) return@flow emit(ArtistSongList(emptyList(), complete = true))
            answers.filterNotNull().forEach(found::addAll)
            if ((index + 1) * AT_ONCE % SHOWN_EVERY == 0) emit(ArtistSongList(single(found), complete = false))
        }
        val list = ArtistSongList(single(found), complete = true)
        if (failed == 0 && list.songs.isNotEmpty()) kept.put(artist.id, list, System.currentTimeMillis())
        emit(list)
    }

    /** The songs of [release] on which [artist] is heard; a compilation holds songs of others too. */
    private suspend fun read(context: Context, artist: ArtistOverviewModel, release: AlbumsModel): List<ArtistSong>? =
        Spotify.albumTracksWithPlays(release.spotifyId).getOrNull()
            ?.filter { row -> row.track.id.isNotBlank() && (artist.id.isBlank() || row.track.artists.any { it.id == artist.id }) }
            ?.map { row -> ArtistSong(row.track.toSongModel(context), row.playcount ?: 0, release.time) }

    /**
     * [songs] with the most played first and each recording once. The same one is on a single, an
     * album and its later editions, with the same title, length and number of plays.
     */
    internal fun single(songs: List<ArtistSong>): List<ArtistSong> = songs
        .sortedWith(compareByDescending<ArtistSong> { it.plays }.thenBy { it.released })
        .distinctBy(::recording)

    /** What the entries of one recording have in common. */
    internal fun recording(row: ArtistSong): Any = Triple(row.song.title.lowercase(), row.song.durationMs / SECOND, row.song.explicit)

    private const val SECOND = 1_000
}
