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

package com.music.spotui.diag

import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How long and how much of the app's log is kept, and what is read from it. */
class LogFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val now = 1_798_300_000_000L // 26 December 2026
    private val clock = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun line(daysAgo: Int, text: String, priority: Char = 'I', tag: String = "SongPlayer") =
        "${clock.format(Date(now - TimeUnit.DAYS.toMillis(daysAgo.toLong())))}  4242  4250 $priority ${tag.padEnd(8)}: $text"

    private fun part(name: String, daysAgo: Int, vararg lines: String) = File(folder.root, name).apply {
        writeText(lines.joinToString("\n", postfix = "\n"))
        setLastModified(now - TimeUnit.DAYS.toMillis(daysAgo.toLong()))
    }

    private fun files(megabytes: Int = 8, days: Int = 0) = LogFiles(folder.root, LogFiles.Limits(megabytes, days))

    private fun LogFiles.text() = ByteArrayOutputStream().also { write(it, now) }.toString("UTF-8")

    @Test
    fun theFilesAddUpToTheChosenSizeAndTheirNumbersHaveOneDigit() {
        for (size in LogFiles.SIZES) {
            val limits = LogFiles.Limits(size, 0)
            assertEquals(size * 1024 * 1024, limits.partBytes * (limits.older + 1))
            assertTrue(limits.older in 1..9)
        }
        assertEquals("as before until something is chosen", 2048 * 1024, LogFiles.Limits().partBytes)
        assertEquals(3, LogFiles.Limits().older)
    }

    @Test
    fun aSmallerSizeDeletesTheOldestFiles() {
        for (n in 1..7) part("app.log.$n", 0, line(0, "part $n"))
        files(megabytes = 8).trim(now)
        assertEquals(setOf("app.log.1", "app.log.2", "app.log.3"), folder.root.list()!!.toSet())
    }

    @Test
    fun linesOlderThanTheChosenTimeAreNotKeptNorShared() {
        part("app.log.2", 5, line(6, "six"), line(5, "five"))
        part("app.log.1", 2, line(4, "four"), "a line without a time", line(2, "two"))
        part("app.log", 0, line(1, "one"), line(0, "today"))

        val week = files(days = 7).apply { trim(now) }.text()
        assertTrue(listOf("six", "five", "four", "two", "one", "today").all { it in week })
        assertTrue("oldest first", week.indexOf("six") < week.indexOf("today"))

        val three = files(days = 3).apply { trim(now) }.text()
        assertFalse(File(folder.root, "app.log.2").exists())
        assertFalse("four" in three || "without a time" in three)
        assertTrue("two" in three && "today" in three)
    }

    @Test
    fun aLineOfDecemberIsNotInTheFutureInJanuary() {
        val january = now + TimeUnit.DAYS.toMillis(10)
        part("app.log", 0, line(0, "of december"))
        assertEquals(1, files(days = 30).last(10, january) { true }.size)
        assertEquals(0, files(days = 7).last(10, january) { true }.size)
    }

    @Test
    fun theFileThatIsWrittenIsEmptiedButNotDeleted() {
        part("app.log.1", 1, line(1, "old"))
        val current = part("app.log", 0, line(0, "new"))
        files().clear()
        assertEquals(listOf("app.log"), folder.root.list()!!.toList())
        assertEquals(0L, current.length())
        assertFalse("nothing was recorded", files().write(ByteArrayOutputStream(), now))
    }

    @Test
    fun theLastLinesComeNewestFirstAndAcrossFiles() {
        part("app.log.1", 0, *Array(5) { line(0, "older $it") })
        part("app.log", 0, line(0, "newer 0", 'E', "MediaCodec"), line(0, "newer 1"))
        assertEquals(
            listOf("newer 1", "newer 0", "older 4", "older 3"),
            files().last(4, now) { true }.map { it.text.substringAfter(": ") },
        )
        assertEquals(listOf("newer 0"), files().last(4, now, LogFilter.PROBLEMS::takes).map { it.text.substringAfter(": ") })
        assertEquals(6, files().last(100, now, LogFilter.PLAYBACK::takes).size)
    }

    @Test
    fun aLineIsTakenApart() {
        val parsed = LogFiles.parse("12-26 16:31:28.040 23002 23022 W SpotishitExt: jiosaavn: no match")
        assertEquals('W', parsed.priority)
        assertEquals("SpotishitExt", parsed.tag)
        assertEquals("", LogFiles.parse("--------- beginning of main").tag)
    }

    @Test
    fun credentialsAndAddressesAreHidden() {
        assertEquals("Authorization: Bearer [hidden]", LogFiles.redact("Authorization: Bearer abc.def-123").replace("[hidden] [hidden]", "Bearer [hidden]"))
        assertEquals("sp_dc=[hidden]; ok", LogFiles.redact("sp_dc=AQB1234567; ok"))
        assertEquals("sent to [email]", LogFiles.redact("sent to someone@example.org"))
        assertEquals("id [long value hidden]", LogFiles.redact("id " + "a1".repeat(80)))
        assertEquals("a plain line", LogFiles.redact("a plain line"))
    }
}
