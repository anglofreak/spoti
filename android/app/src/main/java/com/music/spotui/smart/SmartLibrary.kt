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
package com.music.spotui.smart

import android.content.Context
import android.util.Log
import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.Additions
import com.music.spotui.additions.EngineSongs
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.automix.AutomixStore
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.withConfirmedLikes
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.replay.compat.Song as ReplaySong
import com.music.spotui.replay.stats.HeardSong
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.toSongsModel
import com.music.spotui.stream.SoundFx
import com.music.spotui.tags.SongTags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime

/** What the rules of a smart playlist ask for beyond the songs themselves. What nobody asks for is not read. */
internal data class SmartNeeds(val tags: Boolean = false, val tempos: Boolean = false, val playlists: Set<String> = emptySet()) {
    /** Whether songs read for these needs have what [other] asks for. */
    fun cover(other: SmartNeeds): Boolean =
        (tags || !other.tags) && (tempos || !other.tempos) && playlists.containsAll(other.playlists)

    /** These needs and those of [other]. */
    operator fun plus(other: SmartNeeds) = SmartNeeds(tags || other.tags, tempos || other.tempos, playlists + other.playlists)

    companion object {
        fun of(criteria: Criteria): SmartNeeds {
            val fields = HashSet<CriteriaField>()
            criteria.expression.walk { part -> part.fields()?.keys?.mapNotNullTo(fields, CriteriaField::lookup) }
            criteria.sortFields().mapTo(fields) { it.field }
            // A rule without a group around it names its playlist as well.
            val playlists = criteria.copy(expression = AllOf(criteria.expression)).childPlaylistIds()
            return SmartNeeds(CriteriaField.TAG in fields, CriteriaField.BPM in fields, playlists.toSet())
        }
    }
}

/** The songs that some criteria found, in their order. [matching] is how many there are without a limit. */
internal class SmartFind(val songs: List<SongsModel>, val matching: Int)

/** The songs that smart playlists choose from, read for [needs]. It is dropped when the calculation is done. */
internal class SmartLibrary(val needs: SmartNeeds, private val recordings: Recordings) {
    private val facts = recordings.facts()

    /** How many songs there are. */
    val size: Int get() = facts.size

    /** Applies [criteria]. A rule that cannot be used matches nothing. */
    fun find(criteria: Criteria, seed: String, now: ZonedDateTime = ZonedDateTime.now(), stop: () -> Unit = {}): SmartFind {
        val matcher = CriteriaMatcher(criteria, now) { _, _ -> }
        val matching = facts.filterIndexed { index, song ->
            if (index % 512 == 0) stop()
            matcher.matches(song)
        }
        return SmartFind(criteria.arrange(matching, seed).mapNotNull(recordings::song), matching.size)
    }

    companion object {
        private const val TAG = "SpotishitSmart"

        /** One reading at a time: a second page or the car waits for the first. */
        private val turn = Mutex()

        /**
         * Reads the listener's songs from what lies on the phone: Liked Songs, the kept lists of the
         * playlists in the Library, the downloads, the music files and the listening history, one file
         * after the other. Nothing is requested and nothing stays in memory. Ends early when the
         * calling coroutine is cancelled.
         */
        suspend fun read(context: Context, needs: SmartNeeds): SmartLibrary = withContext(Dispatchers.IO) {
            val job = coroutineContext
            turn.withLock { read(context.applicationContext, needs) { job.ensureActive() } }
        }

        private fun read(app: Context, needs: SmartNeeds, stop: () -> Unit): SmartLibrary {
            val start = System.nanoTime()
            val tags = if (needs.tags) tagsByKey(SongTags.all(app)) else emptyMap()
            stop()
            val tempos = if (needs.tempos) AutomixStore.tempos(app) else emptyMap()
            val recordings = Recordings(
                tagsOf = { song -> if (tags.isEmpty()) emptyList() else tags[SongTags.keyOf(song)].orEmpty() },
                tempoOf = { song -> if (tempos.isEmpty()) null else SoundFx.automixKey(song)?.let(tempos::get)?.toDouble() },
            )
            fun add(songs: List<SongsModel>, source: Recordings.Source, playlist: String? = null) {
                for (song in songs) if (isMusic(song)) recordings.add(song, source, playlist)
            }
            stop()
            add(likedSongs(app), Recordings.Source.LIKED)
            for (id in playlistIds(app)) {
                stop()
                add(playlistSongs(app, id), Recordings.Source.PLAYLIST, id.takeIf { it in needs.playlists })
            }
            stop()
            add(getDownloadedEntries(app).map { it.first }, Recordings.Source.DOWNLOADS)
            stop()
            for (song in LocalLibraryStore.songsForOnce(app)) recordings.add(song.toSongsModel(), Recordings.Source.PHONE)
            ListeningStats.eachHeard(stop) { heard -> recordings.heard(heard, ::songOf) }
            stop()
            return SmartLibrary(needs, recordings).also {
                Log.i(TAG, "read ${recordings.size} songs in ${(System.nanoTime() - start) / 1_000_000} ms")
            }
        }

        private fun tagsByKey(tags: Map<String, Set<String>>): Map<String, List<String>> {
            val found = HashMap<String, MutableList<String>>()
            for ((tag, songs) in tags) for (song in songs) found.getOrPut(song) { ArrayList(1) } += tag
            return found
        }

        /** Liked Songs with the changes that wait to be sent and the songs of other engines. */
        private fun likedSongs(app: Context): List<SongsModel> {
            val account = HomeCache.accountCacheKey(app)
            val kept = HomeCache.likedSongs ?: HomeCache.persistent(app).likedSongs(account)
            return LikedAdditions.join(app, kept?.let { withConfirmedLikes(app, it, account) }.orEmpty())
        }

        private fun playlistSongs(app: Context, id: String): List<SongsModel> {
            val kept = HomeCache.playlistSongs[id] ?: HomeCache.persistent(app).playlistSongs(HomeCache.accountCacheKey(app), id)
            Additions.load(app)
            return AdditionRows.join(kept.orEmpty(), Additions.of(id), whole = true)
        }

        /** The playlists of the catalog among [playlists]. */
        private fun playlistIds(app: Context): List<String> = playlists(app).map { it.spotifyId }

        /** The playlists in the listener's Library, as they were last read. */
        internal fun playlists(app: Context): List<LibraryEntry> =
            (HomeCache.library ?: HomeCache.persistent(app).library(HomeCache.accountCacheKey(app))).orEmpty()
                .filter { it.isPlaylist && it.spotifyId !in SHORTCUTS && !SmartPlaylists.isSmart(it.spotifyId) }
                .distinctBy { it.spotifyId }

        /** Entries of the Library that are not playlists of the catalog. */
        private val SHORTCUTS = setOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID, HomeCache.CACHED_ID, HomeCache.DRIVE_ID)

        /** Episodes and audiobooks can stand in playlists and among the downloads, but are not songs. */
        private fun isMusic(song: SongsModel): Boolean =
            !EpisodeDownloads.isEpisode(song.url) && FreeAudiobooks.bookKey(song.url) == null

        /** A song that stands in the history alone. Files of the phone that are gone cannot be played and are left out. */
        private fun songOf(heard: HeardSong): SongsModel? {
            val catalog = TRACK_ID.matches(heard.id)
            if (!catalog && (EngineSongs.engineOf(heard.id) == null || FreeAudiobooks.bookKey(heard.id) != null)) return null
            val song = ReplaySong(
                videoId = heard.id, title = heard.title, artist = heard.artist, albumName = heard.album, thumbnailUrl = heard.art,
            ).toSongsModel() ?: return null
            return if (catalog) song.copy(id = Recordings.localId(heard.id)) else song
        }

        private val TRACK_ID = Regex("[0-9A-Za-z]{22}")
    }
}

/** What a random order of [list] follows from: it is another one each day, and when the listener asks for it. */
internal fun seedOf(list: SmartPlaylist, day: LocalDate = LocalDate.now()): String = "${list.id}/$day/${list.shuffles}"
