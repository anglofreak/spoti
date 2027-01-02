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
import com.music.spotui.drive.ListeningPart
import com.music.spotui.replay.compat.Song
import java.io.ByteArrayInputStream
import java.io.File
import java.time.YearMonth
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that what is heard reaches the storage without the month being written again, and is never lost or counted twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningStatsChangesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val month = File(context.filesDir, "listening/${YearMonth.now()}.json")
    private val list = File(month.path + ".changes")

    @Before
    fun setUp() {
        ListeningStats.init(context)
        ListeningStats.importAll(emptyList())
        play(1)
        ListeningStats.writeWhole()
        assertTrue(month.isFile)
    }

    @After
    fun tearDown() = ListeningStats.importAll(emptyList())

    /** Twelve samples of a song, one of them the one that counts as a play. */
    private fun play(number: Int) = repeat(12) {
        ListeningStats.record(Song("song$number", "Song $number", "Artist $number", null, albumName = "Album"), 5_000L, countsAsPlay = it == 6)
    }

    /** Has what was heard stored, as the recorder does, and waits for it. */
    private fun flush() {
        val before = list.length()
        ListeningStats.flush()
        repeat(500) { if (list.length() == before) Thread.sleep(10) }
    }

    /** Windows renames a file only after the thread that wrote it has closed it, which can be a moment later. */
    private fun rename(file: File, to: File) = assertTrue((1..500).any { file.renameTo(to) || Thread.sleep(10).let { false } })

    /** Forgets what is in memory and reads the files, as the next start of the app does. */
    private fun restart() {
        ListeningStats::class.java.getDeclaredField("open").apply { isAccessible = true }.set(ListeningStats, null)
        ListeningStats.record(Song("next", "Next", "Artist", null), 1L, countsAsPlay = false)
    }

    private fun plays(): Map<String, Pair<Int, Long>> = runBlocking { ListeningStats.summary(ReplayPeriod.ALL_TIME) }
        .songs.associate { it.song.videoId to (it.plays to it.ms) }.filterKeys { it != "next" }

    @Test
    fun thePlaysOfASongCountByItsIdAndByItsName() {
        play(1)
        play(2)
        // The same recording on another release has another id.
        repeat(12) {
            ListeningStats.record(Song("other", " SONG 1", "Artist 1, Someone", null, albumName = "Best Of"), 5_000L, countsAsPlay = it == 6)
        }
        for (again in 1..2) {
            val counts = ListeningStats.playCounts()
            assertEquals(2, counts["song1"])
            assertEquals(1, counts["other"])
            assertEquals(3, counts[ListeningStats.playKey("Song 1", "Artist 1")])
            assertEquals(1, counts[ListeningStats.playKey("Song 2", "Artist 2")])
            assertEquals(null, counts[ListeningStats.playKey("Song 3", "Artist 3")])
            // The second round reads the files.
            flush()
            restart()
        }
    }

    @Test
    fun aSongIsAddedBesideTheMonthAndIsThereAfterARestart() {
        val stored = month.readBytes()
        play(2)
        flush()
        play(1)
        flush()
        assertTrue("the month is not written again", stored.contentEquals(month.readBytes()))
        assertEquals("one line for the state and one for each song", 3, list.readLines().size)

        restart()
        assertEquals(mapOf("song1" to (2 to 120_000L), "song2" to (1 to 60_000L)), plays())
        assertFalse("reading them had the month written", list.exists())
        restart()
        assertEquals("nothing is counted twice", mapOf("song1" to (2 to 120_000L), "song2" to (1 to 60_000L)), plays())
    }

    @Test
    fun aListOfTheMonthBeforeItWasWrittenIsNotCountedAgain() {
        play(2)
        flush()
        val old = list.readBytes()
        ListeningStats.writeWhole()
        // The app ended after the month was written and before the list was removed.
        list.writeBytes(old)
        restart()
        assertEquals(mapOf("song1" to (1 to 60_000L), "song2" to (1 to 60_000L)), plays())
    }

    @Test
    fun theBackupHoldsWhatWasHeardLast() {
        play(2)
        flush()
        val names = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(ListeningPart.collect(context))).use { zip ->
            while (true) names[(zip.nextEntry ?: break).name] = zip.readBytes().decodeToString()
        }
        assertTrue(names.getValue("listening/${month.name}").contains("song2"))
    }

    @Test
    fun theLastSongsOfAMonthCountWhenTheAppStartsAgainInTheNext() {
        play(2)
        flush()
        val before = File(month.parentFile, "${YearMonth.now().minusMonths(1)}.json")
        rename(month, before)
        rename(list, File(before.path + ".changes"))
        restart()
        repeat(500) { if (File(before.path + ".changes").exists()) Thread.sleep(10) }
        assertEquals(mapOf("song1" to (1 to 60_000L), "song2" to (1 to 60_000L)), plays())
        restart()
        assertEquals("nothing is counted twice", mapOf("song1" to (1 to 60_000L), "song2" to (1 to 60_000L)), plays())
    }

    /** Ten years are kept, and all of them count in Lifetime. A damaged file takes none of the others with it. */
    @Test
    fun tenYearsAreKeptAndCount() {
        val now = YearMonth.now()
        val song = Song("old", "Old", "Artist", null, albumName = "Album")
        ListeningStats.importAll(
            (1L..125L).map { ago ->
                val day = now.minusMonths(ago).atDay(5).atTime(12, 0).atZone(ZoneId.systemDefault())
                ListeningStats.OpenBucket.empty(YearMonth.from(day)).apply { add(song, day, 60_000L, true) }.snapshot()
            },
        )
        play(1)
        ListeningStats.writeWhole()
        restart()
        assertEquals((119L downTo 0L).map(now::minusMonths), ListeningStats.months())
        assertEquals(mapOf("song1" to (1 to 60_000L), "old" to (119 to 119 * 60_000L)), plays())
        File(context.filesDir, "listening/${now.minusMonths(50)}.json").writeText("{\"month\":")
        ListeningStats.sourcesChanged()
        assertEquals(118, plays()["old"]?.first)
    }
}
