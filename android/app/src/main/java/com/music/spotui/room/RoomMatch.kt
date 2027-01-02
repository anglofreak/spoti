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

package com.music.spotui.room

import android.content.Context
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.additions.EngineSongs
import com.music.spotui.connect.connectId
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.local.LocalFileIndex
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.plugin.host.match.RecordingIdentity
import kotlin.math.abs

/**
 * Converts between Spotishit's [SongsModel] and the wire [TrackInfo], and matches non-Spotify
 * (`x:...`) room songs against local files using Spotishit's recording-identity rules. Never emits
 * local file paths, source names, or account details onto the wire.
 */
object RoomMatch {
    private val TRACK_URL_REGEX = Regex("open\\.spotify\\.com/track/([0-9A-Za-z]{22})")

    /** The files here, kept while a room's songs are looked up one after the other; see [forget]. */
    @Volatile
    private var files: LocalFileIndex? = null

    /** The room is over: nothing is looked up any more. */
    fun forget() {
        files = null
    }

    /** Builds a wire [TrackInfo] for [song]. File paths and source names are never included. */
    fun toTrackInfo(
        song: SongsModel,
        suggestedBy: String? = null,
        addedBy: String? = null,
    ): TrackInfo {
        val title = RoomRules.cleanText(song.title)
        val artist = RoomRules.cleanText(song.singer)
        val album = RoomRules.cleanText(song.album)
        val duration = song.durationMs.toLong().coerceIn(0L, RoomRules.MAX_DURATION_MS)
        val id = idOf(song)
        val cover = normalizeCover(song.coverUri)
        return TrackInfo(
            id = id,
            title = title,
            artist = artist,
            album = album.takeIf { it.isNotEmpty() },
            duration = duration,
            thumbnail = RoomRules.pictureOf(cover),
            suggestedBy = RoomRules.cleanName(suggestedBy).takeIf { it.isNotEmpty() },
            isrc = null,
            explicit = if (song.explicit) 2 else 0,
            addedBy = RoomRules.cleanText(addedBy).takeIf { it.isNotEmpty() },
        )
    }

    /**
     * The address [song] has in a room: that of the catalog for a song or an episode, otherwise one
     * made of its names and length.
     */
    fun idOf(song: SongsModel): String {
        TrackUri.itemUri(song.connectId)?.let { return it }
        TRACK_URL_REGEX.find(song.url)?.let { return TrackUri.toTrackUri(it.groupValues[1])!! }
        return RoomRules.madeTrackId(
            RoomRules.cleanText(song.title),
            RoomRules.cleanText(song.singer),
            RoomRules.cleanText(song.album),
            song.durationMs.toLong().coerceIn(0L, RoomRules.MAX_DURATION_MS),
        )
    }

    /**
     * Builds a playable [SongsModel] from a wire [TrackInfo], matching local files for `x:` IDs.
     * That match reads the library, so such a track is not looked up on the main thread.
     */
    fun toSongsModel(context: Context?, track: TrackInfo): SongsModel? {
        val address = RoomRules.spotifyAddressOf(track.id)
        if (address != null) {
            return when {
                address.startsWith("spotify:track:") -> {
                    val spotifyId = address.removePrefix("spotify:track:")
                    SongsModel(
                        id = ("room:${track.id}".hashCode() and Int.MAX_VALUE),
                        title = track.title,
                        album = track.album.orEmpty(),
                        singer = track.artist,
                        coverUri = RoomRules.pictureOf(track.thumbnail).orEmpty(),
                        url = SongPlayer.buildSpotifyPlayQuery(spotifyId, track.title, track.artist),
                        spotifyTrackId = spotifyId,
                        explicit = track.explicit == 2,
                        durationMs = track.duration.toInt().coerceAtLeast(0),
                    )
                }

                address.startsWith("spotify:episode:") -> {
                    val episodeId = address.removePrefix("spotify:episode:")
                    SongsModel(
                        id = ("room:${track.id}".hashCode() and Int.MAX_VALUE),
                        title = track.title,
                        album = track.album.orEmpty(),
                        singer = track.artist,
                        coverUri = RoomRules.pictureOf(track.thumbnail).orEmpty(),
                        url = "episode:$episodeId",
                        spotifyTrackId = "",
                        explicit = track.explicit == 2,
                        durationMs = track.duration.toInt().coerceAtLeast(0),
                    )
                }

                else -> null
            }
        }

        // Non-Spotify track (`x:...`): match against the listener's own local files first, verifying
        // recording identity and length tolerance.
        if (context != null) {
            val local = matchLocalFile(context, track)
            if (local != null) return local
        }

        // Without a local file copy, require both title and artist before letting source plugins search.
        if (track.title.isBlank() || track.artist.isBlank()) return null
        return SongsModel(
            id = ("room:${track.id}".hashCode() and Int.MAX_VALUE),
            title = track.title,
            album = track.album.orEmpty(),
            singer = track.artist,
            coverUri = RoomRules.pictureOf(track.thumbnail).orEmpty(),
            url = EngineSongs.catalogAddress(EngineSongs.ROOM, RoomRules.bareId(track.id)),
            spotifyTrackId = "",
            explicit = track.explicit == 2,
            durationMs = track.duration.toInt().coerceAtLeast(0),
        )
    }

    /** Verifies whether [candidate] is the same recording as [wanted]. */
    fun isSameRecording(wanted: TrackInfo, candidate: TrackInfo): Boolean {
        if (!wanted.isrc.isNullOrEmpty() && wanted.isrc == candidate.isrc) return true
        if (wanted.duration > 0L && candidate.duration > 0L &&
            abs(wanted.duration - candidate.duration) > RoomRules.SAME_EDITION_LENGTH_TOLERANCE_MS
        ) {
            return false
        }
        val wantedRec = RecordingIdentity.Recording(
            title = wanted.title,
            artists = splitArtists(wanted.artist),
            isrc = wanted.isrc,
            album = wanted.album,
            explicit = when (wanted.explicit) {
                1 -> false
                2 -> true
                else -> null
            },
        )
        val candidateRec = RecordingIdentity.Recording(
            title = candidate.title,
            artists = splitArtists(candidate.artist),
            isrc = candidate.isrc,
            album = candidate.album,
            explicit = when (candidate.explicit) {
                1 -> false
                2 -> true
                else -> null
            },
        )
        return RecordingIdentity.mismatch(wantedRec, candidateRec) == null
    }

    private fun matchLocalFile(context: Context, track: TrackInfo): SongsModel? {
        val index = files ?: LocalFileIndex(runCatching { LocalLibraryStore.songsForOnce(context) }.getOrNull().orEmpty()).also { files = it }
        val wanted = SpotifyLocalFile(
            artist = track.artist,
            album = track.album.orEmpty(),
            title = track.title,
            durationMs = track.duration.toInt().coerceAtLeast(0),
        )
        val match = index.find(wanted) ?: return null
        val candidate = TrackInfo(
            id = track.id,
            title = match.title,
            artist = match.artist,
            album = match.album,
            duration = match.durationMs,
        )
        if (!isSameRecording(track, candidate)) return null
        return SongsModel(
            id = ("room:${track.id}".hashCode() and Int.MAX_VALUE),
            title = match.title,
            album = match.album,
            singer = match.artist,
            coverUri = match.albumArtUri?.toString().orEmpty(),
            url = match.contentUri.toString(),
            spotifyTrackId = "",
            explicit = track.explicit == 2,
            durationMs = match.durationMs.toInt().coerceAtLeast(0),
        )
    }

    private fun normalizeCover(cover: String): String =
        when {
            cover.startsWith("spotify:image:") -> "https://i.scdn.co/image/${cover.removePrefix("spotify:image:")}"
            else -> cover
        }

    private fun splitArtists(artist: String): List<String> =
        artist.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
