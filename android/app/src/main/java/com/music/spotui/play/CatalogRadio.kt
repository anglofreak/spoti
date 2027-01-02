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

package com.music.spotui.play

import android.content.Context
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.CatalogReads
import com.music.spotui.stream.Lang

/** What a radio starts from: the song, artist or album [id] of the catalog, called [name]. */
data class RadioSeed(val kind: Kind, val id: String, val name: String) {
    /** [type] is the kind's name in the catalog's addresses. */
    enum class Kind(val type: String) { SONG("track"), ARTIST("artist"), ALBUM("album") }

    /** The title of the radio's page. */
    val title: String get() = if (name.isBlank()) Lang.t("Radio") else Lang.format("{} Radio", name)

    companion object {
        fun song(id: String, title: String) = RadioSeed(Kind.SONG, id, title)

        fun artist(id: String, name: String) = RadioSeed(Kind.ARTIST, id, name)

        fun album(id: String, name: String) = RadioSeed(Kind.ALBUM, id, name)
    }
}

/**
 * Finds the radio of a song, an artist or an album: a playlist that the catalog's station service
 * makes from it. The service answers for artists with hardly any listeners as well. Should an artist
 * or an album have no radio of its own, the radio of one of its songs is taken.
 */
internal object CatalogRadio {
    /** How many songs of an artist or album are asked for their radio at most. */
    private const val MAX_SONGS = 5

    /** What the last [KNOWN] playlists were made from, by their ids. */
    private val known = object : LinkedHashMap<String, RadioSeed>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, RadioSeed>): Boolean = size > KNOWN
    }
    private const val KNOWN = 20

    /** The address of the picture of a radio names what the radio was made from. */
    private val SEED_IN_PICTURE = Regex("/(track|artist|album)/([0-9A-Za-z]{22})(?![0-9A-Za-z])")

    /** The id of the playlist with the radio of [seed], or null when there is none or no answer. */
    suspend fun find(context: Context, seed: RadioSeed): String? {
        if (seed.id.isBlank() || !SpotifyTokenProvider.ensurePublicCatalogToken(context)) return null
        val found = find(
            seed,
            playlistOf = { Spotify.radioPlaylistId(it).getOrNull() },
            holdsSongs = { id -> (Spotify.playlistTracks(id, limit = 1).getOrNull()?.total ?: 0) > 0 },
            songsOf = ::songsOf,
        )
        if (found != null && seed.name.isNotBlank()) synchronized(known) { known[found] = seed }
        return found
    }

    /** What the catalog made its radio [playlistId] from, or null when that is not known. It is for a background thread. */
    suspend fun seedOf(context: Context, playlistId: String): RadioSeed? {
        synchronized(known) { known[playlistId] }?.let { return it }
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return null
        val picture = runCatching { Spotify.playlist(playlistId) }.getOrNull()?.getOrNull()?.images.orEmpty().firstNotNullOfOrNull { seedIn(it.url) } ?: return null
        val (kind, id) = picture
        val name = when (kind) {
            RadioSeed.Kind.SONG -> CatalogReads.track(id)?.name
            RadioSeed.Kind.ARTIST -> CatalogReads.artist(id)?.name
            RadioSeed.Kind.ALBUM -> CatalogReads.album(id)?.name
        }
        if (name.isNullOrBlank()) return null
        return RadioSeed(kind, id, name).also { synchronized(known) { known[playlistId] = it } }
    }

    internal fun seedIn(picture: String): Pair<RadioSeed.Kind, String>? {
        val (type, id) = SEED_IN_PICTURE.find(picture)?.destructured ?: return null
        return RadioSeed.Kind.entries.first { it.type == type } to id
    }

    /**
     * [find] with its requests: [playlistOf] gives the radio of an address, [holdsSongs] tells
     * whether that playlist exists, because the service also names one for an address without a radio,
     * and [songsOf] gives the ids of an artist's or album's songs.
     */
    internal suspend fun find(
        seed: RadioSeed,
        playlistOf: suspend (address: String) -> String?,
        holdsSongs: suspend (playlistId: String) -> Boolean,
        songsOf: suspend (RadioSeed) -> List<String>,
    ): String? {
        suspend fun radio(type: String, id: String) = playlistOf("spotify:$type:$id")?.takeIf { holdsSongs(it) }
        radio(seed.kind.type, seed.id)?.let { return it }
        if (seed.kind == RadioSeed.Kind.SONG) return null
        return songsOf(seed).take(MAX_SONGS).firstNotNullOfOrNull { radio(RadioSeed.Kind.SONG.type, it) }
    }

    /** The popular songs of an artist, or without any the songs of the newest release; the songs of an album. */
    private suspend fun songsOf(seed: RadioSeed): List<String> {
        if (seed.kind == RadioSeed.Kind.ALBUM) return songsOfAlbum(seed.id)
        val popular = Spotify.artistTopTracks(seed.id).getOrNull()?.tracks.orEmpty().map { it.id }.filter { it.isNotBlank() }
        if (popular.isNotEmpty()) return popular
        val newest = Spotify.artistDiscography(seed.id, maxItems = 1).getOrNull()?.firstOrNull() ?: return emptyList()
        return songsOfAlbum(newest.id)
    }

    private suspend fun songsOfAlbum(albumId: String): List<String> =
        Spotify.album(albumId).getOrNull()?.tracks?.items.orEmpty().map { it.id }.filter { it.isNotBlank() }
}
