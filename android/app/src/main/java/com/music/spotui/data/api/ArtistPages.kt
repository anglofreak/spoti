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
import android.graphics.Color
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyArtistOverview
import com.metrolist.spotify.models.SpotifyPlaylist
import com.music.spotui.data.entity.ArtistEvent
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistPlaylist
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** The most popular songs of the artist named [artistName]. */
internal fun artistSongs(context: Context, artistName: String): Flow<Response<List<SongsModel>>> = flow {
    emit(Response.Loading())
    if (artistName.isBlank()) {
        emit(Response.Success(emptyList()))
        return@flow
    }
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
        emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    val artist = Spotify.search(artistName, types = listOf("artist"), limit = 1).getOrElse {
        // A search that failed says nothing about the artist, so the page offers another try.
        Log.e("Api", "getArtistSongs search failed", it)
        emit(Response.Error(it.message ?: "error"))
        return@flow
    }.artists?.items?.firstOrNull()
    if (artist == null || artist.id.isBlank()) {
        emit(Response.Success(emptyList()))
        return@flow
    }
    val artistCover = artist.images.firstOrNull()?.url ?: ""
    Spotify.artistTopTracks(artist.id).fold(
        onSuccess = { answer -> emit(Response.Success(answer.tracks.map { it.toSongModel(context).withCover(artistCover) })) },
        onFailure = {
            Log.e("Api", "getArtistSongs failed", it)
            emit(Response.Error(it.message ?: "error"))
        },
    )
}

/** The page of an artist, found by [artistName] when [knownArtistId] is blank. */
internal fun artistOverview(context: Context, artistName: String, knownArtistId: String): Flow<Response<ArtistOverviewModel>> = flow {
    ArtistPageCache.get(knownArtistId)?.let { page ->
        emit(Response.Success(page))
        return@flow
    }
    // A page opened before stands while it is read again, and stays when it cannot be read.
    val before = ArtistPageCache.getAny(knownArtistId) ?: if (NetworkNotice.isOffline(context)) ArtistPageFiles.read(context, knownArtistId) else null
    emit(if (before != null) Response.Success(before) else Response.Loading())
    if (artistName.isBlank() && knownArtistId.isBlank()) {
        emit(Response.Success(ArtistOverviewModel(name = artistName)))
        return@flow
    }
    if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) {
        emit(pageOpenedBefore(context, before, knownArtistId) ?: Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    val artist = if (knownArtistId.isBlank()) {
        val hits = Spotify.search(artistName, types = listOf("artist"), limit = 5).getOrElse {
            Log.e("Api", "getArtistOverview search failed", it)
            emit(Response.Error(it.message ?: "error"))
            return@flow
        }.artists?.items.orEmpty()
        hits.firstOrNull { it.name.equals(artistName, ignoreCase = true) } ?: hits.firstOrNull()
    } else {
        null
    }
    val artistId = knownArtistId.ifBlank { artist?.id.orEmpty() }
    if (artistId.isBlank()) {
        emit(Response.Error("Artist not found"))
        return@flow
    }
    Spotify.artistOverview(artistId).fold(
        onSuccess = { overview ->
            val model = overview.toModel(context, artistName, artist?.images?.firstOrNull()?.url ?: "")
            if (before == null) emit(Response.Success(model.copy(discographyPending = true)))
            // The overview carries only the first page of each release group. The complete,
            // de-duplicated discography follows as a second emission so the page shows at once.
            val discography = Spotify.artistDiscography(overview.id.ifBlank { artistId })
                .onFailure { Log.w("Api", "artist discography failed for $artistId", it) }
            val all = discography.getOrNull().orEmpty()
            val known = all.mapTo(HashSet()) { it.id }
            val extra = overview.popularReleases.filter { it.id !in known }
            val full = if (all.isEmpty()) emptyList() else (all + extra).map { it.toAlbumModel() }
            val page = model.copy(discography = full.ifEmpty { before?.discography.orEmpty() })
            // Without its discography the page is read again on the next visit.
            if (discography.isSuccess && ArtistPageCache.put(page)) ArtistPageFiles.write(context, page)
            emit(Response.Success(page))
        },
        onFailure = {
            Log.e("Api", "getArtistOverview failed", it)
            emit(pageOpenedBefore(context, before, artistId) ?: Response.Error(it.message ?: "error"))
        },
    )
}

/** The page of the artist [id] from an earlier visit: [shown] when it stands already, else the one kept in a file. */
private fun pageOpenedBefore(context: Context, shown: ArtistOverviewModel?, id: String): Response<ArtistOverviewModel>? =
    (shown ?: ArtistPageFiles.read(context, id))?.let { Response.Success(it) }

private fun SpotifyArtistOverview.toModel(context: Context, artistName: String, searchCover: String): ArtistOverviewModel {
    val avatar = avatarImages.firstOrNull()?.url?.ifBlank { null } ?: searchCover
    return ArtistOverviewModel(
        id = id,
        name = name.ifBlank { artistName },
        verified = verified,
        monthlyListeners = monthlyListeners,
        biography = biography,
        headerImage = headerImages.firstOrNull()?.url?.ifBlank { null } ?: avatar,
        avatarImage = avatar,
        topTracks = topTracks.filter { it.track.id.isNotBlank() }.distinctBy { it.track.id }.map { ArtistTrackUi(song = it.track.toSongModel(context).withCover(avatar), playcount = it.playcount) },
        popularReleases = popularReleases.map { it.toAlbumModel() },
        appearsOn = appearsOn.map { it.toAlbumModel() },
        relatedArtists = relatedArtists.map { it.toArtistModel() },
        leadingReleases = leadingReleases.map { it.toAlbumModel() },
        latestReleaseId = latestReleaseId.orEmpty(),
        featuring = featuring.map { it.toArtistPlaylist() },
        ownPlaylists = ownPlaylists.map { it.toArtistPlaylist() },
        events = concerts.distinctBy { it.id }.map { ArtistEvent(it.id, it.title, it.start, it.city, it.venue) },
        eventCount = maxOf(concertCount, concerts.size),
        worldRank = worldRank,
        followers = followers,
        avatarColor = avatarColor?.let { hex -> runCatching { Color.parseColor(hex) or OPAQUE }.getOrNull() },
        gallery = gallery,
        ownBiography = ownBiography,
    )
}

private const val OPAQUE = 0xFF shl 24

private fun SpotifyPlaylist.toArtistPlaylist() = ArtistPlaylist(
    id = id,
    name = name,
    coverUri = images.firstOrNull()?.url.orEmpty(),
    description = description.orEmpty(),
    owner = owner?.displayName.orEmpty(),
)

/** This song with the picture [cover] when it has none of its own. */
private fun SongsModel.withCover(cover: String): SongsModel = if (coverUri.isBlank()) copy(coverUri = cover) else this
