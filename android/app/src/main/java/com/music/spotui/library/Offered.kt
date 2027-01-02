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

package com.music.spotui.library

import android.content.Context
import android.os.Looper
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.threads.BlockingCalls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Leaves the songs of listed artists ([AiArtists]) out of what the app chooses for the listener:
 * radios, songs after a list, mixes, the DJ, AI playlists, previews and recommendations. It is the
 * one place that decides, beside the listener's own Never play list
 * ([com.music.spotui.stream.Tune.neverPlays]), and it works before a song comes into a queue, so
 * nothing is skipped. Only the first artist of a song counts.
 *
 * With [asItIs], songs that are all by listed artists stay as they are, as in the radio of such an
 * artist that the listener opened; otherwise none of them is left.
 */
object Offered {
    private const val TIMEOUT_MS = 6_000L

    /** Those of [tracks] that may be chosen; not for the main thread. The first artists are part of a catalog answer, so nothing is asked for. */
    fun of(context: Context, tracks: List<SpotifyTrack>, asItIs: Boolean = false): List<SpotifyTrack> {
        val judge = AiArtists.judge(context) ?: return tracks
        return left(tracks, asItIs) { judge.leavesOut(it.artists.firstOrNull()?.id) }
    }

    /**
     * Those of [items] that may be chosen; [track] gives the catalog id of each. The first artists
     * that are not known yet are looked up. One that cannot be found out blocks nothing.
     */
    suspend fun <T> among(context: Context, items: List<T>, asItIs: Boolean = false, track: (T) -> String): List<T> {
        if (!AiArtists.isOn(context)) return items
        return withContext(Dispatchers.IO) {
            val judge = AiArtists.judge(context) ?: return@withContext items
            FirstArtists.look(context, items.map(track))
            left(items, asItIs) { judge.leavesOut(FirstArtists.of(track(it))) }
        }
    }

    suspend fun songs(context: Context, songs: List<SongsModel>, asItIs: Boolean = false): List<SongsModel> =
        among(context, songs, asItIs) { it.spotifyTrackId }

    /** [songs] for a thread that may wait; it is not for the main thread. */
    @JvmStatic
    fun songsBlocking(context: Context, songs: List<SongsModel>): List<SongsModel> {
        if (!AiArtists.isOn(context)) return songs
        return BlockingCalls.awaitOrNull(TIMEOUT_MS) { songs(context, songs) } ?: known(context, songs)
    }

    /**
     * Looks up the artists of [tracks] for a thread that may wait. A request that is needed for them
     * also asks for some of the [others], whose artists are not known either.
     */
    @JvmStatic
    fun learnBlocking(context: Context, tracks: List<String>, others: List<String>) {
        val needed = FirstArtists.unknown(tracks)
        if (needed.isEmpty()) return
        val all = (needed + FirstArtists.unknown(others).shuffled()).distinct().take(maxOf(needed.size, Spotify.TRACKS_PER_DECORATE))
        BlockingCalls.awaitOrNull(TIMEOUT_MS) { FirstArtists.look(context, all) }
    }

    /** Which of the [tracks] stay out, as far as their artists are known already; not for the main thread. */
    @JvmStatic
    fun leftOut(context: Context, tracks: Iterable<String>): Set<String> {
        val judge = AiArtists.judge(context) ?: return emptySet()
        return tracks.filterTo(HashSet()) { judge.leavesOut(FirstArtists.of(it)) }
    }

    private fun known(context: Context, songs: List<SongsModel>): List<SongsModel> {
        val out = leftOut(context, songs.map { it.spotifyTrackId })
        return songs.filterNot { it.spotifyTrackId in out }
    }

    private inline fun <T> left(items: List<T>, asItIs: Boolean, out: (T) -> Boolean): List<T> {
        val left = items.filterNot(out)
        return if (left.size == items.size || left.isEmpty() && asItIs) items else left
    }
}

/**
 * The first artist of songs by the song's catalog id, as numbers, because a song in a queue names its
 * artists only by their names. It is filled from catalog answers while [AiArtists] is on, and is empty
 * otherwise. A song takes 16 bytes; when [MOST] are held, it begins anew. Which of these artists the
 * list names is found out when a song comes, away from the main thread, and kept beside them.
 */
internal object FirstArtists {
    private const val TAG = "SpotishitAiArtists"
    private const val MOST = 16_384

    /** Stands for a song that the catalog does not know, so it is not asked for again. */
    private const val NOBODY = 1L

    private var songs = LongArray(0)
    private var artists = LongArray(0)
    private var count = 0

    /** The artists of these songs that the list names; there are few of them. */
    @Volatile
    private var listed: Set<Long> = emptySet()

    /** Makes sure that the catalog can be asked; tests replace it. */
    internal var catalogOpen: suspend (Context) -> Boolean = { SpotifyTokenProvider.ensurePublicCatalogToken(it) }

    /** Counts the changes, for those who compared a list with what is known. */
    @Volatile
    var revision = 0
        private set

    /** Keeps the first artist of [track], an answer of the catalog, while somebody needs it. */
    fun note(context: Context, track: SpotifyTrack) {
        note(context, track.id, track.artists.firstOrNull()?.id)
    }

    fun note(context: Context, trackId: String, artistId: String?) {
        if (!AiArtists.isOn(context)) return
        val song = CatalogNumbers.of(trackId)
        val artist = CatalogNumbers.of(artistId)
        // Whether the artist is listed is known before the song is, so nobody sees the one without the other.
        if (song == 0L || artist == 0L) return
        if (Looper.myLooper() != Looper.getMainLooper()) AiArtists.noted(context, artist)
        if (put(song, artist) && Looper.myLooper() == Looper.getMainLooper()) AiArtists.noted(context, artist)
    }

    /** Whether the list names [artist], the first one of a song that is known here. */
    fun isListed(artist: Long): Boolean = artist in listed

    /** The list names [artist]. */
    @Synchronized
    fun mark(artist: Long) {
        if (artist in listed) return
        listed = listed + artist
        revision++
    }

    /** Compares all artists with the list [all]. Returns whether that changed what is known of them. */
    fun compare(all: LongArray): Boolean {
        val mine = synchronized(this) { artists.copyOf() }
        val found = mine.filterTo(HashSet()) { it != 0L && all.binarySearch(it) >= 0 }
        synchronized(this) {
            // An artist who came meanwhile was compared on the way, or is with the next look.
            val now = found + listed.filter { all.binarySearch(it) >= 0 }
            if (now == listed) return false
            listed = now
            revision++
        }
        return true
    }

    /** The first artist of the song [trackId], or 0 while it is not known. */
    fun of(trackId: String): Long {
        val song = CatalogNumbers.of(trackId)
        if (song == 0L) return 0
        synchronized(this) { return if (count == 0) 0 else artists[place(song)] }
    }

    /** Asks for the first artists of those [tracks] that are not known, one request for up to [Spotify.TRACKS_PER_DECORATE]. */
    suspend fun look(context: Context, tracks: List<String>) {
        val unknown = unknown(tracks)
        if (unknown.isEmpty()) return
        withTimeoutOrNull(LONGEST_MS) {
            if (!catalogOpen(context.applicationContext)) return@withTimeoutOrNull
            for (ids in unknown.chunked(Spotify.TRACKS_PER_DECORATE)) {
                val found = SongArtists.reader(ids).onFailure { Log.w(TAG, "the artists of ${ids.size} songs are not known: ${it.message}") }.getOrNull() ?: break
                if (!AiArtists.isOn(context)) break
                found.forEach { note(context, it) }
                ids.forEach { if (of(it) == 0L) put(CatalogNumbers.of(it), NOBODY) }
            }
        }
    }

    /** The catalog songs among [tracks] whose artist is not known, each once. */
    fun unknown(tracks: List<String>): List<String> = tracks.filter { CatalogNumbers.of(it) != 0L && of(it) == 0L }.distinct()

    private const val LONGEST_MS = 12_000L

    @Synchronized
    private fun put(song: Long, artist: Long): Boolean {
        if (count >= MOST) clear()
        // At least half of the places stay free, so a song is found after a few steps.
        if (count * 2 >= songs.size) grow()
        val at = place(song)
        if (artists[at] == artist) return false
        if (artists[at] == 0L) count++
        songs[at] = song
        artists[at] = artist
        revision++
        return true
    }

    private fun grow() {
        val (oldSongs, oldArtists) = songs to artists
        songs = LongArray(maxOf(256, oldSongs.size * 2))
        artists = LongArray(songs.size)
        for (i in oldSongs.indices) if (oldArtists[i] != 0L) place(oldSongs[i]).let { songs[it] = oldSongs[i]; artists[it] = oldArtists[i] }
    }

    /** Where [song] is kept, or the free place for it. */
    private fun place(song: Long): Int {
        var at = (song xor (song ushr 32)).toInt() and (songs.size - 1)
        while (artists[at] != 0L && songs[at] != song) at = (at + 1) and (songs.size - 1)
        return at
    }

    @Synchronized
    fun clear() {
        songs = LongArray(0)
        artists = LongArray(0)
        count = 0
        revision++
    }

    /** Forgets the songs and what the list says of their artists. */
    @Synchronized
    fun forget() {
        listed = emptySet()
        clear()
    }
}
