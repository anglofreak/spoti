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
import com.metrolist.spotify.SpotifyLocalFile
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalFileIndex
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalSong
import com.music.spotui.modes.AppModes
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.match.RecordingIdentity.Recording
import com.music.spotui.plugin.host.match.VersionWords
import com.music.spotui.stream.CatalogReads
import com.music.spotui.ui.create.CsvTrack
import com.music.spotui.ui.create.ImportScoring
import com.music.spotui.ui.create.PlaylistImport
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Finds a song that was heard where this app can play it. */
internal object FoundSongs {
    /** The search of the catalog. It throws when there is no answer. */
    internal fun interface Catalog {
        suspend fun search(query: String, limit: Int): List<SpotifyTrack>
    }

    /**
     * [heard] in the catalog, or else among the files of this phone; only where the listener uses the
     * one or the other. Null when it is in neither. Throws when the catalog cannot be reached and no
     * file is the song.
     */
    suspend fun find(context: Context, heard: NamedSong): SongsModel? = withContext(Dispatchers.IO) {
        val found = if (AppModes.spotifyEnabled(context)) {
            runCatching { inCatalog(heard) { query, limit -> PlaylistImport.hits(context, query, limit) } }
        } else {
            Result.success(null)
        }
        found.getOrNull()?.let(CatalogReads::songOf)?.let { return@withContext it }
        if (AppModes.localEnabled(context)) among(LocalLibraryStore.songs(context), heard)?.let { return@withContext it.toSongsModel() }
        found.getOrThrow()
        null
    }

    /**
     * The entry of [catalog] for [heard]: by its ISRC, which names the recording, and else by title and
     * artist. An entry that is another recording by its own words, such as a live version or a cover, is
     * never taken: the listener can then search for the song. Of several entries the one on the album
     * that was named comes first.
     */
    internal suspend fun inCatalog(heard: NamedSong, catalog: Catalog): SpotifyTrack? {
        val isrc = heard.isrc.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        if (isrc.length == ISRC_LENGTH) {
            val hits = catalog.search("isrc:$isrc", ISRC_HITS)
            hits.filter { isSame(heard, it) }.minByOrNull { !onAlbum(heard, it) }?.let { return it }
            // All of them have this ISRC, so an equal artist is enough where the titles differ.
            hits.firstOrNull { sings(heard, it) }?.let { return it }
        }
        val wanted = CsvTrack(line = 1, title = heard.title, artist = heard.artist, album = heard.album)
        for (title in listOf(heard.title, ImportScoring.coreTitle(heard.title)).filter { it.isNotBlank() }.distinct()) {
            catalog.search("$title ${wanted.leadArtist}".trim(), TITLE_HITS)
                .map { hit -> hit to ImportScoring.score(wanted, hit.name, hit.artists.map { it.name }, durationMs = 0) }
                .filter { (hit, score) -> score >= ImportScoring.ACCEPT && isSame(heard, hit) }
                .maxWithOrNull(compareBy({ it.second }, { onAlbum(heard, it.first) }))
                ?.let { return it.first }
        }
        return null
    }

    /** The copy of [heard] among the files [songs] of this phone, by the same rules. */
    internal fun among(songs: List<LocalSong>, heard: NamedSong): LocalSong? {
        val wanted = SpotifyLocalFile(artist = heard.artist, album = heard.album, title = heard.title, durationMs = 0)
        var left = songs
        while (true) {
            val found = LocalFileIndex(left).find(wanted) ?: return null
            val artists = listOf(found.artist).filter { it != LocalSong.UNKNOWN_ARTIST }
            if (RecordingIdentity.mismatch(recordingOf(heard), Recording(found.title, artists, album = found.album)) == null) return found
            left = left - found
        }
    }

    private fun isSame(heard: NamedSong, hit: SpotifyTrack): Boolean =
        RecordingIdentity.mismatch(recordingOf(heard), Recording(hit.name, hit.artists.map { it.name }, album = hit.album?.name), complete = true) == null

    /** Whether the artist agrees. A name in another script cannot be compared and is not held against it. */
    private fun sings(heard: NamedSong, hit: SpotifyTrack): Boolean =
        RecordingIdentity.mismatch(Recording("", listOf(heard.artist)), Recording("", hit.artists.map { it.name })) == null

    private fun recordingOf(heard: NamedSong) = Recording(heard.title, listOf(heard.artist), album = heard.album)

    private fun onAlbum(heard: NamedSong, hit: SpotifyTrack): Boolean =
        heard.album.isNotEmpty() && VersionWords.fold(heard.album) == VersionWords.fold(hit.album?.name.orEmpty())

    private const val ISRC_LENGTH = 12
    private const val ISRC_HITS = 10
    private const val TITLE_HITS = 10
}
