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

import com.music.spotui.AppContext
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.queue.QueueTools
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.stream.Tune
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * What the listener set for a new shuffle in Settings > Playback > Skip rules: whether a song that
 * the list holds more than once plays once, how many of the songs played last go to its end, and
 * whether songs not heard for a long time or never go first.
 */
class ShuffleRules internal constructor(
    val once: Boolean,
    private val recentSongs: Int,
    val forgottenFirst: Boolean = false,
) {

    /**
     * The songs of [list] without the further copies of a song, when the listener wants each once.
     * [first], the song that plays first, stays rather than another copy of it.
     */
    fun once(list: List<SongsModel>, first: SongsModel?): List<SongsModel> =
        if (once) withoutCopies(list, listOfNotNull(first)) else list

    /**
     * The songs met so far. The same recording on another release has another id, but the same title
     * and first artist, and nearly the same length.
     */
    class Met {
        private val ids = HashSet<Int>()
        private val lengths = HashMap<Pair<String, String>, MutableList<Int>>()

        /** Whether [song] or another copy of it was met. */
        fun has(song: SongsModel): Boolean = song.id in ids ||
            lengths[nameOf(song)].orEmpty().any { sameLength(it, song.durationMs) }

        /** Adds [song] and returns whether it is new. */
        fun add(song: SongsModel): Boolean {
            val new = !has(song)
            ids.add(song.id)
            if (new) lengths.getOrPut(nameOf(song)) { ArrayList(1) }.add(song.durationMs)
            return new
        }
    }

    /** Whether each song of [list] was among the songs played last. */
    fun recent(list: List<SongsModel>): Set<SongsModel> {
        if (recentSongs <= 0) return emptySet()
        val played = PlayHistory.recentSongs(recentSongs)
        if (played.isEmpty()) return emptySet()
        return list.filterTo(identitySet()) {
            it.id in played || nameOf(it).let { (title, artist) -> "$title\t$artist" } in played
        }
    }

    /**
     * Songs of [list] that Replay has no record of hearing in the last [FORGOTTEN_DAYS] days
     * (including songs never heard), or empty when the rule is off or Replay has no recent plays
     * to distinguish them from.
     */
    @JvmOverloads
    fun forgotten(list: List<SongsModel>, nowMs: Long = System.currentTimeMillis()): Set<SongsModel> {
        if (!forgottenFirst || list.isEmpty()) return emptySet()
        val ids = HashSet<String>(list.size)
        val names = HashSet<String>(list.size)
        for (song in list) {
            QueueTools.trackIdOf(song)?.let(ids::add)
            val (title, artist) = nameOf(song)
            if (title.isNotEmpty()) names.add("$title\t$artist")
        }
        val cutoff = nowMs - FORGOTTEN_DAYS * DAY_MS
        val heard = ListeningStats.heardSince(cutoff, ids, names)
        if (heard.isEmpty()) return emptySet()
        return list.filterTo(identitySet()) { song ->
            val trackId = QueueTools.trackIdOf(song)
            val (title, artist) = nameOf(song)
            val nameKey = "$title\t$artist"
            (trackId == null || trackId !in heard) && nameKey !in heard
        }
    }

    companion object {
        const val KEY_ONCE = "shuffle_once"
        const val KEY_RECENT = "shuffle_recent"
        const val KEY_FORGOTTEN = "shuffle_forgotten"

        /** Songs not heard in this many days (or never) count as forgotten. */
        const val FORGOTTEN_DAYS = 30L
        private const val DAY_MS = 24L * 60L * 60L * 1000L

        /** The choices for the number of songs, 0 for none. */
        @JvmField
        val RECENT_CHOICES = intArrayOf(0, 50, 200, 1000)

        /** Lengths of the same recording on two releases differ by less than this. */
        private const val SAME_LENGTH_MS = 3_000

        @JvmStatic
        fun current(): ShuffleRules {
            val prefs = AppContext.get()?.let(Tune::prefs)
                ?: return ShuffleRules(once = false, recentSongs = 0, forgottenFirst = false)
            return ShuffleRules(
                once = prefs.getBoolean(KEY_ONCE, false),
                recentSongs = prefs.getInt(KEY_RECENT, 0),
                forgottenFirst = prefs.getBoolean(KEY_FORGOTTEN, false),
            )
        }

        /** [list] without the further copies of a song. The copies that [kept] holds stay rather than others. */
        @JvmStatic
        fun withoutCopies(list: List<SongsModel>, kept: List<SongsModel>): List<SongsModel> {
            val met = Met()
            val rows = identitySet().apply { addAll(list) }
            val byId = HashMap<Int, SongsModel>()
            for (song in list) byId.putIfAbsent(song.id, song)
            val staying = identitySet()
            for (song in kept) {
                val row = if (song in rows) song else byId[song.id] ?: continue
                if (met.add(row)) staying.add(row)
            }
            return list.filter { staying.remove(it) || met.add(it) }
        }

        /** Whether [a] and [b] are the same recording by their names and lengths, as [Met] has it. */
        @JvmStatic
        fun sameSong(a: SongsModel, b: SongsModel): Boolean = nameOf(a) == nameOf(b) &&
            sameLength(a.durationMs, b.durationMs)

        /** Whether two songs of the same name with these lengths are one recording. A length of 0 is not known. */
        internal fun sameLength(a: Int, b: Int): Boolean = a <= 0 || b <= 0 || abs(a - b) <= SAME_LENGTH_MS

        private fun identitySet(): MutableSet<SongsModel> = Collections.newSetFromMap(IdentityHashMap())

        /** The songs of [queue], to tell whether a song missing in it was left out as a copy of one of them. */
        @JvmStatic
        fun met(queue: List<SongsModel>): Met = Met().apply { queue.forEach(::add) }

        internal fun nameOf(song: SongsModel) = song.title.trim().lowercase() to PlayHistory.lead(song.singer)
    }
}
