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

package com.music.spotui.replay.stats

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.ListEnd
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.toSongsModel
import com.music.spotui.stream.Tune
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lost Memories: what the listener played most in the days around today, one or more years ago. It is
 * worked out when Replay opens, from the counts that the listening history keeps for each day, and
 * nothing of it is stored.
 */
object LostMemories {
    /** The days before and after today's date that belong to it. */
    private const val AROUND = 3L

    /** With fewer plays in those days together there is nothing to remember. */
    private const val LEAST_PLAYS = 2
    private const val MOST_SONGS = 50

    /** The songs of [first] to [last], [years] ago, the one that played most first. */
    data class Memory(val years: Int, val first: LocalDate, val last: LocalDate, val songs: List<Remembered>)

    data class Remembered(val song: Song, val plays: Int, val ms: Long)

    /** The days around the date of [today], [years] earlier. February 29 is March 1 in other years. */
    internal fun daysOf(today: LocalDate, years: Int): Pair<LocalDate, LocalDate> {
        val day = LocalDate.of(today.year - years, today.monthValue, 1).plusDays(today.dayOfMonth - 1L)
        return day.minusDays(AROUND) to day.plusDays(AROUND)
    }

    /** What there is to remember, the latest year first. Songs that never play or cannot be played stay out. */
    suspend fun find(context: Context, today: LocalDate = LocalDate.now()): List<Memory> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val months = ListeningStats.allMonths()
        val oldest = months.firstOrNull()?.year ?: return@withContext emptyList()
        // The days of the first days of a year reach into the year before.
        (1..today.year - oldest + 1).mapNotNull { years ->
            val (first, last) = daysOf(today, years)
            val inThem = months.filter { it >= YearMonth.from(first) && it <= YearMonth.from(last) }
            if (inThem.isEmpty()) return@mapNotNull null
            recall(ListeningStats.heardOn(inThem, first, last)) { song -> Tune.neverPlays(app, song) }
                .takeIf { it.isNotEmpty() }?.let { Memory(years, first, last, it) }
        }
    }

    /**
     * [heard] in order, a recording from an album and a single as one song, or none after too few plays.
     * A release that never plays does not count, and the others of the same song stay.
     */
    internal fun recall(heard: List<Remembered>, neverPlays: (SongsModel) -> Boolean): List<Remembered> {
        // A release comes once for each month and source. One that was only passed by does not count.
        val releases = heard.groupBy { it.song.videoId }.values.map { same -> Remembered(same[0].song, same.sumOf { it.plays }, same.sumOf { it.ms }) }
        val left = releases.mapNotNull { one ->
            val playable = one.song.toSongsModel()
            if (one.plays <= 0 || playable != null && neverPlays(playable)) null else one to (playable != null)
        }
        val songs = left.groupBy { (one) -> nameOf(one.song) }.values.mapNotNull { same ->
            // The release that played most stands for the song, as long as it can be played.
            val shown = same.filter { (_, plays) -> plays }.maxByOrNull { (one) -> one.plays } ?: return@mapNotNull null
            Remembered(shown.first.song, same.sumOf { (one) -> one.plays }, same.sumOf { (one) -> one.ms })
        }
        if (songs.sumOf { it.plays } < LEAST_PLAYS) return emptyList()
        return songs.sortedWith(compareByDescending<Remembered> { it.plays }.thenByDescending { it.ms }).take(MOST_SONGS)
    }

    private fun nameOf(song: Song): Any =
        ListEnd.nameOf(song.title, song.artist).takeIf { it.first.isNotEmpty() } ?: song.videoId
}
