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

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The files of the app's own log: how much is kept, for how long, and what they say. The newest
 * lines are in "app.log"; full files are renamed "app.log.1" (newest) to "app.log.7" (oldest).
 */
class LogFiles internal constructor(private val folder: File, private val limits: Limits) {
    /** What the listener chose in Settings > About > Debug log. */
    data class Limits(@JvmField val megabytes: Int = SIZES[0], @JvmField val days: Int = 0) {
        /** Full files kept beside the one that is written. One digit: `logcat` pads longer numbers. */
        internal val older: Int get() = if (megabytes <= SIZES[0]) 3 else MAX_OLDER

        /** How large one file becomes. */
        internal val partBytes: Int get() = megabytes * 1024 * 1024 / (older + 1)

        /** Lines written before this time are not kept; 0 means no limit in time. */
        internal fun cutoff(now: Long): Long = if (days <= 0) 0L else now - TimeUnit.DAYS.toMillis(days.toLong())
    }

    /** One line of the log with its priority letter and tag, or a blank and "" when it has none. */
    internal data class Line(val text: String, val priority: Char, val tag: String)

    internal val current: File get() = File(folder, FILE)

    /** The files that hold lines, oldest first. */
    private fun parts(): List<File> =
        ((MAX_OLDER downTo 1).map { File(folder, "$FILE.$it") } + current).filter { it.isFile && it.length() > 0L }

    /** Deletes files beyond the chosen size, and those whose last line is older than the chosen time. */
    internal fun trim(now: Long = System.currentTimeMillis()) {
        for (number in limits.older + 1..MAX_OLDER) File(folder, "$FILE.$number").delete()
        val cutoff = limits.cutoff(now)
        if (cutoff == 0L) return
        for (part in parts()) if (part.lastModified() < cutoff) remove(part)
    }

    /** Deletes every recorded line. */
    internal fun clear() = parts().forEach(::remove)

    // The processes of the app keep the current file open and add lines at its end, so it is
    // emptied where it is. A deleted file would go on taking their lines, unseen.
    private fun remove(part: File) {
        if (part.name == FILE) FileOutputStream(part).close() else part.delete()
    }

    /**
     * Writes the lines of the chosen time to [out], oldest first, without what looks like a
     * credential. Returns whether there were any.
     */
    internal fun write(out: OutputStream, now: Long = System.currentTimeMillis()): Boolean {
        val cutoff = limits.cutoff(now)
        val writer = out.bufferedWriter(Charsets.UTF_8)
        var any = false
        for (part in parts()) {
            writer.append("\n----- ").append(part.name).append(" -----\n")
            eachLine(part, cutoff, now) { line ->
                writer.append(redact(line)).append('\n')
                any = true
            }
        }
        writer.flush()
        return any
    }

    /** The last [most] lines that [wanted] takes, newest first. Files are read only as far back as needed. */
    internal fun last(most: Int, now: Long = System.currentTimeMillis(), wanted: (Line) -> Boolean): List<Line> {
        val cutoff = limits.cutoff(now)
        val found = ArrayList<Line>()
        for (part in parts().asReversed()) {
            val room = most - found.size
            if (room <= 0) break
            val lines = ArrayDeque<Line>()
            eachLine(part, cutoff, now) { text ->
                val line = parse(text)
                if (wanted(line)) {
                    if (lines.size == room) lines.removeFirst()
                    lines.addLast(line)
                }
            }
            lines.asReversed().mapTo(found) { it.copy(text = redact(it.text)) }
        }
        return found
    }

    /** Hands over the lines of [part] from the first one on that is not older than [cutoff]. */
    private inline fun eachLine(part: File, cutoff: Long, now: Long, take: (String) -> Unit) {
        val times = LineTimes(now)
        var reached = cutoff == 0L
        // The file may be renamed or emptied meanwhile. The other files are still read then.
        val reader = try {
            part.bufferedReader(Charsets.UTF_8)
        } catch (error: IOException) {
            Log.w(TAG, "a part of the log is gone", error)
            return
        }
        reader.use {
            while (true) {
                val line = it.readLine() ?: break
                if (!reached) reached = times.of(line).let { time -> time != null && time >= cutoff }
                if (reached) take(line)
            }
        }
    }

    /** Reads the time of a line. Lines carry no year: one that would lie in the future is from last year. */
    private class LineTimes(private val now: Long) {
        private val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        private val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)

        fun of(line: String): Long? {
            if (line.length < STAMP || !line[0].isDigit()) return null
            val stamp = line.substring(0, STAMP)
            val time = format.parse("$year-$stamp", ParsePosition(0))?.time ?: return null
            if (time <= now + TimeUnit.DAYS.toMillis(1)) return time
            return format.parse("${year - 1}-$stamp", ParsePosition(0))?.time
        }
    }

    companion object {
        private const val TAG = "DiagnosticLog"
        private const val FILE = "app.log"

        /** The sizes to choose from, in megabytes. The first one is used until another is chosen. */
        @JvmField
        val SIZES = intArrayOf(8, 16, 32, 64)

        /** The times to choose from, in days. 0 keeps lines until the size is reached. */
        @JvmField
        val DAYS = intArrayOf(1, 3, 7, 30, 0)

        private const val MAX_OLDER = 7

        /** The length of "12-26 16:31:28", with which every line begins. */
        private const val STAMP = 14
        private const val PREFS = "debug_log"
        private const val KEY_MEGABYTES = "megabytes"
        private const val KEY_DAYS = "days"

        internal fun limits(context: Context): Limits {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return Limits(
                prefs.getInt(KEY_MEGABYTES, SIZES[0]).takeIf { it in SIZES } ?: SIZES[0],
                prefs.getInt(KEY_DAYS, 0).takeIf { it in DAYS } ?: 0,
            )
        }

        internal fun choose(context: Context, limits: Limits) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_MEGABYTES, limits.megabytes)
                .putInt(KEY_DAYS, limits.days)
                .apply()
        }

        private val HEAD = Regex("^\\d\\d-\\d\\d [0-9:.]+ +\\d+ +\\d+ ([A-Z?]) (.*?) *: ")

        /** Takes "12-26 16:31:28.040 23002 23022 I Tag     : text" apart. */
        internal fun parse(text: String): Line {
            val head = HEAD.find(text) ?: return Line(text, ' ', "")
            return Line(text, head.groupValues[1][0], head.groupValues[2])
        }

        private val BEARER = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val NAMED = Regex(
            "(?i)\\b(sp_dc|sp_key|sp_t|access_?token|refresh_?token|client_?token|authorization|cookie|password|secret|api_?key|token)" +
                "(\"?\\s*[:=]\\s*\"?)[^\\s\"',;&}]{6,}",
        )
        private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val LONG = Regex("[A-Za-z0-9_\\-]{120,}")

        /** [line] with what looks like a credential or an e-mail address replaced. */
        internal fun redact(line: String): String {
            var out = NAMED.replace(BEARER.replace(line, "$1[hidden]"), "$1$2[hidden]")
            if ('@' in out) out = EMAIL.replace(out, "[email]")
            if (out.length >= 120) out = LONG.replace(out, "[long value hidden]")
            return out
        }
    }
}
