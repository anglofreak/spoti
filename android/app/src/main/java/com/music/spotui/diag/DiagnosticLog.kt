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

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PublicFiles
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Keeps a rolling copy of this app's own log output on the device so a user can send it for
 * troubleshooting without a computer. Android only lets an app read its own log lines. The copy is
 * kept in the app's private storage, as large and for as long as chosen in Settings > About > Debug
 * log ([LogFiles.Limits]), and nothing leaves the device unless the user shares it from there.
 *
 * From Android 11 on, each process of the app writes its lines to the copy itself. Android 10 has a
 * `logcat` process do it, for which the system's log has to look through the lines of all apps
 * whenever one of them writes a line.
 */
object DiagnosticLog {
    private const val TAG = "DiagnosticLog"
    private const val DIR = "logs"

    /** The tag of the lines written by [mark]. */
    internal const val MARK_TAG = "SpotishitMark"

    /** Frequent messages of the framework's drawing are left out, so playback lines stay longer. */
    private val QUIET_TAGS = listOf("View", "InsetsController", "ImeTracker", "AidlBufferPool", "Kumiho-Kumiho")

    private val started = AtomicBoolean()
    private val sharing = AtomicBoolean()

    /**
     * Starts the background log recorder once per process. Safe to call more than once. Starting it
     * takes time, so it happens on its own thread; the main process begins with the lines the
     * system still holds, which include those written before the recorder runs.
     */
    @JvmStatic
    fun start(context: Context, mainProcess: Boolean) {
        if (!started.compareAndSet(false, true)) return
        thread(name = "spotishit-log", isDaemon = true) {
            try {
                val limits = LogFiles.limits(context)
                val files = files(context, limits)
                val file = files.current.absolutePath
                val own = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                if (mainProcess) {
                    stopLeftovers(file)
                    files.trim()
                    if (own) logcat(limits, "-d", "-f", file).waitFor() else logcat(limits, "-f", file)
                }
                if (own) {
                    System.loadLibrary("spotmemory")
                    record(file, limits)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "log recorder did not start", error)
            }
        }
    }

    private fun files(context: Context, limits: LogFiles.Limits = LogFiles.limits(context)) =
        LogFiles(File(context.filesDir, DIR).apply { mkdirs() }, limits)

    private fun logcat(limits: LogFiles.Limits, vararg options: String): Process = ProcessBuilder(
        listOf("logcat", "-v", "threadtime", "-r", "${limits.partBytes / 1024}", "-n", "${limits.older}") +
            options + QUIET_TAGS.map { "$it:S" },
    ).redirectErrorStream(true).start()

    private fun record(file: String, limits: LogFiles.Limits) =
        record(file, QUIET_TAGS.joinToString(" ", " ", " "), limits.partBytes, limits.older)

    /** What the listener chose to keep. */
    @JvmStatic
    fun limits(context: Context): LogFiles.Limits = LogFiles.limits(context)

    /**
     * Keeps [megabytes] of log for [days] days (0 for no limit in time). What lies beyond that is
     * deleted at once. This process fills its files up to the new size from now on; the other
     * processes, and the recorder of Android 10, do so from the next start of the app.
     */
    @JvmStatic
    fun keep(context: Context, megabytes: Int, days: Int) {
        val app = context.applicationContext
        val limits = LogFiles.Limits(megabytes, days)
        LogFiles.choose(app, limits)
        thread(name = "spotishit-log-limits") {
            try {
                val files = files(app, limits)
                files.trim()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) record(files.current.absolutePath, limits)
            } catch (error: Throwable) {
                Log.w(TAG, "the log limits were not applied", error)
            }
        }
    }

    /** Deletes the recorded lines. Not for the main thread. */
    internal fun clear(context: Context) = files(context).clear()

    /** The last [most] recorded lines that [wanted] takes, newest first. Not for the main thread. */
    internal fun last(context: Context, most: Int, wanted: (LogFiles.Line) -> Boolean): List<LogFiles.Line> =
        files(context).last(most, wanted = wanted)

    /** Leaves a line in the log that is easy to find, for the moment something went wrong. */
    internal fun mark() {
        Log.w(MARK_TAG, "---------- bug marked here ----------")
    }

    /**
     * Writes each line that this process logs from now on to [file] as well, except those of
     * [quietTags], which stand between spaces. A file of [bytes] is renamed, and [older] of these are
     * kept. Android 11 or newer is needed.
     */
    @JvmStatic
    private external fun record(file: String, quietTags: String, bytes: Int, older: Int)

    /**
     * Stops recorders that outlived an earlier process of this app. Some systems end the app
     * without its child processes; each of those recorders would keep running and write every
     * line to [file] once more. Only processes of this app's own user can be seen and stopped.
     */
    private fun stopLeftovers(file: String) {
        val processes = File("/proc").listFiles { entry -> entry.name.all(Char::isDigit) } ?: return
        for (process in processes) {
            val command = runCatching { File(process, "cmdline").readText() }.getOrNull() ?: continue
            if (isRecorder(command, file)) android.os.Process.killProcess(process.name.toInt())
        }
    }

    /** Whether [command], the arguments of a process separated by NUL, records to [file]. */
    internal fun isRecorder(command: String, file: String): Boolean {
        val arguments = command.split('\u0000')
        return arguments.first().substringAfterLast('/') == "logcat" && file in arguments
    }

    /**
     * Writes the recorded log, oldest part first, to Downloads/Spotishit and opens the share sheet.
     * Values that look like credentials or e-mail addresses are replaced before writing.
     */
    @JvmStatic
    fun share(context: Context) {
        // A large log takes some seconds, in which a second press would save it once more.
        if (!sharing.compareAndSet(false, true)) return
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            val uri = try {
                save(app)
            } catch (error: Throwable) {
                Log.w(TAG, "saving the log failed", error)
                null
            } finally {
                sharing.set(false)
            }
            main.post {
                if (uri == null) {
                    com.music.spotui.update.AppNotice.error(Lang.t("Couldn't save the log"))
                    return@post
                }
                com.music.spotui.update.AppNotice.success(Lang.t("Log saved to Downloads"))
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "Spoti log")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val chooser = Intent.createChooser(send, Lang.t("Share log"))
                if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(chooser)
                } catch (error: Throwable) {
                    Log.w(TAG, "opening the share sheet failed", error)
                }
            }
        }, "spotishit-log-share").start()
    }

    private fun save(app: Context): android.net.Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "spotishit-log-$stamp.txt"
        val folder = Environment.DIRECTORY_DOWNLOADS + "/Spoti"
        if (PublicFiles.direct) {
            if (!PublicFiles.allowed(app, ask = true)) return null
            return PublicFiles.create(app, folder, name) { write(app, it) }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { write(app, it) } ?: throw IOException("The new file could not be opened")
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    /** How many smart playlists there are, without their names and rules. */
    internal fun smartPlaylists(app: Context): String =
        SmartPlaylists.count(app).let { if (it == 0) "" else " | smart playlists: $it" }

    /** Writes line by line: the log can be larger than what the app may hold in memory. */
    private fun write(app: Context, out: OutputStream) {
        val version = try {
            app.assets.open("spotishit-release").bufferedReader().use { it.readLine() }
        } catch (_: Throwable) {
            "?"
        }
        out.write(
            (
                "Spoti $version | Android ${Build.VERSION.RELEASE} | ${Build.MANUFACTURER} ${Build.MODEL}" +
                    smartPlaylists(app) + " | saved ${Date()}\n"
                ).toByteArray(Charsets.UTF_8),
        )
        if (files(app).write(out)) return
        // The recorder was not running; include what the system buffer still holds for this app.
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.append("\n----- logcat buffer -----\n")
        val dump = ProcessBuilder("logcat", "-d", "-v", "threadtime").redirectErrorStream(true).start()
        dump.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) writer.append(LogFiles.redact(line)).append('\n')
        }
        writer.flush()
    }
}
