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

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import com.music.spotui.replay.compat.Song
import com.music.spotui.stream.Tune
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The songs of the days around today in earlier years. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LostMemoriesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val buckets = HashMap<YearMonth, ListeningStats.OpenBucket>()
    private val imported = HashMap<YearMonth, ListeningStats.OpenBucket>()

    private fun id(n: Int) = "3song%017d".format(n)

    @Before
    fun setUp() {
        ListeningStats.init(context)
        ListeningStats.importAll(emptyList())
        File(context.filesDir, "listening-imported").deleteRecursively()
    }

    @After
    fun tearDown() {
        ListeningStats.importAll(emptyList())
        File(context.filesDir, "listening-imported").deleteRecursively()
    }

    private fun heard(day: String, n: Int, plays: Int = 1, title: String = "Song $n", artist: String = "Artist $n", id: String = id(n), ms: Long = 200_000, into: HashMap<YearMonth, ListeningStats.OpenBucket> = buckets) {
        val at = LocalDate.parse(day).atTime(LocalTime.NOON).atZone(ZoneId.systemDefault())
        val month = into.getOrPut(YearMonth.from(at)) { ListeningStats.OpenBucket.empty(YearMonth.from(at)) }
        val song = Song(id, title, artist, null)
        if (plays == 0) month.add(song, at, ms, false)
        repeat(plays) { month.add(song, at, ms, true) }
    }

    private fun find(today: String): List<LostMemories.Memory> = runBlocking {
        ListeningStats.importAll(buckets.values.map { it.snapshot() })
        ListeningStats.replaceImported(imported.values.map { it.snapshot() }, keepBefore = null)
        LostMemories.find(context, LocalDate.parse(today))
    }

    private fun List<LostMemories.Memory>.titles() = associate { it.years to it.songs.map { song -> song.song.title } }

    @Test
    fun theDaysAroundTodayInEachEarlierYear() {
        heard("2025-06-12", 1, plays = 3)
        heard("2025-06-18", 2, plays = 4)
        heard("2025-06-11", 3, plays = 9)
        heard("2025-06-19", 4, plays = 9)
        heard("2023-06-15", 5, plays = 2)
        // This year is no memory yet.
        heard("2026-06-15", 6, plays = 5)
        val found = find("2026-06-15")
        assertEquals(mapOf(1 to listOf("Song 2", "Song 1"), 3 to listOf("Song 5")), found.titles())
        assertEquals(LocalDate.parse("2025-06-12") to LocalDate.parse("2025-06-18"), found[0].first to found[0].last)
        assertEquals(listOf(4, 3), found[0].songs.map { it.plays })
    }

    @Test
    fun theDaysCanReachIntoAnotherMonthAndYear() {
        heard("2024-12-30", 1, plays = 2)
        heard("2025-01-04", 2, plays = 3)
        assertEquals(mapOf(1 to listOf("Song 2", "Song 1")), find("2026-01-01").titles())
        buckets.clear()
        heard("2025-12-31", 3, plays = 2)
        // On January 2, December 31 of last year is part of these days in this year.
        assertEquals(emptyMap<Int, Any>(), find("2026-01-02").titles())
        assertEquals(mapOf(1 to listOf("Song 3")), find("2026-12-30").titles())
    }

    @Test
    fun leapYears() {
        assertEquals(LocalDate.parse("2027-02-26") to LocalDate.parse("2027-03-04"), LostMemories.daysOf(LocalDate.parse("2028-02-29"), 1))
        assertEquals(LocalDate.parse("2024-02-26") to LocalDate.parse("2024-03-03"), LostMemories.daysOf(LocalDate.parse("2028-02-29"), 4))
        heard("2024-02-29", 1, plays = 2)
        assertEquals(mapOf(1 to listOf("Song 1")), find("2025-03-01").titles())
        assertEquals(mapOf(1 to listOf("Song 1")), find("2025-02-28").titles())
        assertEquals("three days are the most", emptyMap<Int, Any>(), find("2025-03-04").titles())
    }

    @Test
    fun aSinglePlayIsNoMemory() {
        heard("2025-06-15", 1)
        heard("2025-06-15", 2, plays = 0, ms = 20_000)
        assertTrue(find("2026-06-15").isEmpty())
        heard("2025-06-16", 3)
        assertEquals("two songs played once each", 2, find("2026-06-15").single().songs.size)
    }

    @Test
    fun nothingWithoutAHistory() {
        assertTrue(find("2026-06-15").isEmpty())
        heard("2026-06-10", 1, plays = 5)
        assertTrue(find("2026-06-15").isEmpty())
    }

    @Test
    fun aRecordingOnTwoReleasesIsOneSongAndImportsCount() {
        heard("2025-06-15", 1, plays = 2, title = "Same", artist = "One")
        heard("2025-06-15", 2, plays = 3, title = "same ", artist = "One, Guest", into = imported)
        heard("2025-06-15", 3, plays = 4)
        val songs = find("2026-06-15").single().songs
        assertEquals(listOf(5, 4), songs.map { it.plays })
        assertEquals("the release that played most", id(2), songs[0].song.videoId)
    }

    @Test
    fun withAsManyPlaysTheOneHeardLongerIsFirst() {
        heard("2025-06-15", 1, plays = 2, ms = 100_000)
        heard("2025-06-15", 2, plays = 2, ms = 300_000)
        assertEquals(listOf("Song 2", "Song 1"), find("2026-06-15").titles()[1])
    }

    @Test
    fun songsThatNeverPlayOrCannotBePlayedStayOut() {
        val all = listOf(1, 2, 3).map { LostMemories.Remembered(Song(id(it), "Song $it", "Artist $it", null), 2, 1_000) }
        assertEquals(listOf("Song 1", "Song 3"), LostMemories.recall(all) { it.title == "Song 2" }.map { it.song.title })
        assertTrue("one play is left", LostMemories.recall(all.map { it.copy(plays = 1) }) { it.title != "Song 1" }.isEmpty())
        heard("2025-06-15", 4, plays = 5, id = "local:gone")
        heard("2025-06-15", 5, plays = 2)
        assertEquals(mapOf(1 to listOf("Song 5")), find("2026-06-15").titles())
    }

    @Test
    fun atMostFiftySongs() {
        repeat(70) { heard("2025-06-15", it, plays = 1 + it % 3) }
        assertEquals(50, find("2026-06-15").single().songs.size)
    }

    @Test
    fun theDayIsThatOfTheListenersClock() {
        // Half past one at night in Tokyo is the day before in New York.
        val at = ZonedDateTime.parse("2025-06-19T01:30:00+09:00[Asia/Tokyo]")
        buckets.getOrPut(YearMonth.from(at)) { ListeningStats.OpenBucket.empty(YearMonth.from(at)) }.run { repeat(3) { add(Song(id(1), "Song 1", "Artist 1", null), at, 200_000, true) } }
        assertTrue("it was June 19 for the listener", find("2026-06-15").isEmpty())
        assertEquals(1, find("2026-06-16").size)
    }

    @Test
    fun aReleaseThatNeverPlaysTakesNoOtherWithIt() {
        val album = LostMemories.Remembered(Song(id(1), "Same", "One", null), 5, 1_000)
        val single = LostMemories.Remembered(Song(id(2), "Same", "One", null), 2, 1_000)
        val left = LostMemories.recall(listOf(album, single)) { it.spotifyTrackId == id(1) }.single()
        assertEquals(id(2) to 2, left.song.videoId to left.plays)
    }

    /**
     * The same listens give the same songs and numbers on the desktop. `history.tsv` holds ten years of made-up
     * listens (when, how long, id, length, title, artist), `desktop.tsv` what the desktop's own code remembers of them.
     */
    @Test
    fun theDesktopRemembersTheSame() {
        fun lines(name: String) = javaClass.getResource("/lost-memories/$name")!!.readText().lines().filter { it.isNotEmpty() }.map { it.split('\t') }
        val newYork = ZoneId.of("America/New_York")
        for ((at, ms, id, length, title, artist) in lines("history.tsv").map(::Listen)) {
            val time = Instant.ofEpochMilli(at.toLong()).atZone(newYork)
            buckets.getOrPut(YearMonth.from(time)) { ListeningStats.OpenBucket.empty(YearMonth.from(time)) }
                .add(Song(id, title.replace('_', ' '), artist, null), time, ms.toLong(), PlayRule.counts(ms.toLong(), length.toLong()))
        }
        val never = listOf(3, 24, 12).map { "S%021d".format(it) }
        Tune.prefs(context).edit { never.forEach { putString("no_t:$it", "x") } }
        try {
            val expected = lines("desktop.tsv")
            val found = expected.map { it[0] }.distinct().flatMap { day ->
                find(day).map { memory -> listOf(day, "${memory.years}", memory.songs.joinToString(" ") { "${it.song.title.trim().lowercase().removePrefix("song ")}:${it.plays}" }) }
            }
            assertEquals(expected.joinToString("\n"), found.joinToString("\n"))
        } finally {
            Tune.prefs(context).edit { never.forEach { remove("no_t:$it") } }
        }
    }

    private class Listen(private val parts: List<String>) {
        operator fun component1() = parts[0]
        operator fun component2() = parts[1]
        operator fun component3() = parts[2]
        operator fun component4() = parts[3]
        operator fun component5() = parts[4]
        operator fun component6() = parts[5]
    }
}
