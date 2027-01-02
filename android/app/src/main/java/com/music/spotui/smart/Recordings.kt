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

import com.music.spotui.additions.AdditionRows
import com.music.spotui.data.api.stableId
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalSong
import com.music.spotui.play.ShuffleRules
import com.music.spotui.queue.QueueTools
import com.music.spotui.replay.stats.HeardSong
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.tags.SongTags

/**
 * Brings the songs of several lists together, each recording once, with what is known of it. Two
 * entries are the same recording when they have the same id, or the same title and first artist and
 * nearly the same length, as everywhere in the app ([ShuffleRules.sameSong]). The explicit and the
 * clean version of a song are two recordings where the catalog says which one an entry is. The first
 * entry of a recording stands for it, so the lists are given in the order in which their entries are
 * preferred. One that cannot be played any more, or has no picture, gives way to a better one.
 *
 * [tagsOf] and [tempoOf] are asked for each entry; they answer with nothing when no rule needs them.
 */
internal class Recordings(
    private val tagsOf: (SongsModel) -> Collection<String> = { emptyList() },
    private val tempoOf: (SongsModel) -> Double? = { null },
) {
    /** The kind of list that a song comes from. */
    enum class Source { LIKED, PLAYLIST, DOWNLOADS, PHONE, HISTORY }

    private class Recording(var song: SongsModel) {
        var durationMs = song.durationMs
        var lovedAt: Long? = null
        var loved = false
        var addedAt: Long? = null
        var plays = 0
        var playedMs = 0L
        var lastPlayed = 0L
        var downloaded = false
        var onPhone = false
        var explicit = song.explicit

        /** Whether the catalog says that this is the explicit version (true) or the clean one, or null when it is not known. */
        var stated: Boolean? = null
        var tempo: Double? = null
        var tags: Set<String> = emptySet()
        var playlists: Set<String> = emptySet()
    }

    private val all = ArrayList<Recording>()
    private val byKey = HashMap<String, Recording>()
    private val byName = HashMap<String, Any>()

    val size: Int get() = all.size

    /** Adds [song], which stands in a list of the kind [source]. [playlist] is the id of that list when a rule names it. */
    fun add(song: SongsModel, source: Source, playlist: String? = null) {
        if (song.title.isBlank()) return
        // Other lists can hold a song without the flag, so a missing one says something in these two only.
        val stated = song.explicit.takeIf { QueueTools.trackIdOf(song) != null && (it || source == Source.LIKED || source == Source.PLAYLIST) }
        val recording = recordingOf(song, stated)
        if (recording.stated == null) recording.stated = stated
        if (worth(song) > worth(recording.song)) recording.song = song
        when (source) {
            Source.LIKED -> {
                recording.loved = true
                // Of two liked releases, the one that was liked last says when.
                song.addedAt?.takeIf { it > 0 }?.let { at -> recording.lovedAt = maxOf(at, recording.lovedAt ?: at) }
            }
            Source.DOWNLOADS -> recording.downloaded = true
            Source.PHONE -> recording.onPhone = true
            Source.PLAYLIST, Source.HISTORY -> Unit
        }
        song.addedAt?.takeIf { it > 0 }?.let { at -> recording.addedAt = minOf(at, recording.addedAt ?: at) }
        if (song.explicit) recording.explicit = true
        if (recording.tempo == null) recording.tempo = tempoOf(song)
        val tags = tagsOf(song)
        if (tags.isNotEmpty()) recording.tags += tags
        if (playlist != null) recording.playlists += playlist
    }

    /**
     * Adds what was heard of a song. One that stands in no list is taken from the history itself, when
     * [songOf] knows how to play it.
     */
    fun heard(entry: HeardSong, songOf: (HeardSong) -> SongsModel?) {
        val name = ListeningStats.playKey(entry.title, entry.artist)
        val recording = byKey[entry.id] ?: named(name).firstOrNull() ?: run {
            val song = songOf(entry)?.takeIf { it.title.isNotBlank() } ?: return
            add(song, Source.HISTORY)
            byKey[entry.id] ?: recordingOf(song)
        }
        // Later entries with this id are of the same recording, whatever name they have.
        byKey.putIfAbsent(entry.id, recording)
        recording.plays += entry.plays
        recording.playedMs += entry.ms
        recording.lastPlayed = maxOf(recording.lastPlayed, entry.last)
    }

    /** How well an entry stands for its recording: whether it can still be played, and then whether it has a picture. */
    private fun worth(song: SongsModel): Int = (if (AdditionRows.isGone(song)) 0 else 2) + (if (song.coverUri.isBlank()) 0 else 1)

    private fun recordingOf(song: SongsModel, stated: Boolean? = null): Recording {
        val key = keyOf(song)
        byKey[key]?.let { return it }
        val (title, artist) = ShuffleRules.nameOf(song)
        val name = "$title\t$artist"
        val alike = named(name).filter {
            ShuffleRules.sameLength(it.durationMs, song.durationMs) && (stated == null || it.stated == null || it.stated == stated)
        }
        val same = alike.firstOrNull { it.explicit == song.explicit } ?: alike.firstOrNull()
        val recording = same ?: Recording(song).also {
            all += it
            remember(name, it)
        }
        if (recording.durationMs <= 0) recording.durationMs = song.durationMs
        byKey[key] = recording
        return recording
    }

    /** Nearly every name has one recording, which is kept without a list around it. */
    @Suppress("UNCHECKED_CAST")
    private fun named(name: String): List<Recording> = when (val held = byName[name]) {
        null -> emptyList()
        is Recording -> listOf(held)
        else -> held as List<Recording>
    }

    private fun remember(name: String, recording: Recording) {
        val before = named(name)
        byName[name] = if (before.isEmpty()) recording else before + recording
    }

    /** What is known of each recording. */
    fun facts(): List<SongFacts> = all.map {
        val song = it.song
        SongFacts(
            id = keyOf(song),
            title = song.title,
            artists = artistsOf(song.singer),
            album = song.album.takeIf { name -> name.isNotBlank() && name != LocalSong.UNKNOWN_ALBUM },
            albumPlace = song.albumPlace,
            loved = it.loved,
            lovedAt = it.lovedAt,
            addedAt = it.addedAt,
            plays = it.plays,
            playedMs = it.playedMs,
            lastPlayed = it.lastPlayed.takeIf { at -> at > 0 },
            tags = it.tags,
            playlists = it.playlists,
            downloaded = it.downloaded,
            onPhone = it.onPhone,
            durationMs = it.durationMs.takeIf { ms -> ms > 0 }?.toLong(),
            bpm = it.tempo,
            explicit = it.explicit,
        )
    }

    /** The entry that stands for the recording with these [facts]. */
    fun song(facts: SongFacts): SongsModel? = byKey[facts.id]?.song

    companion object {
        /** What a song is known by: its id in the catalog or its address, or its names when it has neither. */
        private fun keyOf(song: SongsModel): String =
            QueueTools.trackIdOf(song) ?: song.url.ifEmpty { ShuffleRules.nameOf(song).let { (title, artist) -> "$title\t$artist" } }

        /** The artists of a credit, each by itself, and behind them the credit as a whole when it names several. */
        internal fun artistsOf(credit: String): List<String> {
            if (credit.isBlank() || credit == LocalSong.UNKNOWN_ARTIST) return emptyList()
            val names = credit.split(", ").filter { it.isNotBlank() }
            return if (names.size > 1) names + credit else listOf(credit)
        }

        /** The id under which the app knows the song [trackId] of the catalog. */
        internal fun localId(trackId: String): Int = stableId("track:$trackId")
    }
}
