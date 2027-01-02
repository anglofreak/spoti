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
package com.music.spotui.stream

import android.content.Context
import android.util.Log
import java.io.File

/**
 * The `.lrc` file beside a download, for players that read lyrics from there and not from the song's
 * tags. It has the name of the song's file, and is renewed, moved and removed with it. A file of that
 * name that the app did not write stays as it is. Call these functions off the main thread.
 */
object LyricsFile {
    private const val TAG = "SpotishitLyrics"
    private const val PREFS = "spotishit_music_folder"
    private const val EARLIER_DONE = "lyrics_files_written"

    /** The tag by which LRC files name the program that wrote them. */
    private const val MARK = "[re:Spoti]\n"

    /** Writes [lyrics], in LRC form, beside the download at [path], when it lies where other apps can read it. */
    @JvmStatic
    fun save(context: Context, path: String, lyrics: String) {
        if (lyrics.isBlank()) return
        val bytes = (MARK + lyrics).toByteArray()
        runCatching {
            if (DownloadFolder.isDocument(path)) return DownloadFolder.saveBeside(context, path, bytes)
            val file = beside(context, path) ?: return
            if (!PublicFiles.allowed(context, false) || file.isFile && !replaces(file.readBytes(), bytes)) return
            file.writeBytes(bytes)
        }.onFailure { Log.w(TAG, "no lyrics file beside the song: ${it.javaClass.simpleName}") }
    }

    /** Removes the lyrics beside the download at [path], which was removed or has moved. */
    @JvmStatic
    fun remove(context: Context, path: String) {
        runCatching { beside(context, path)?.takeIf { it.isFile && isOurs(it.readBytes()) }?.delete() }
    }

    /** Writes the lyrics of the songs that were downloaded before the app did this. Done once. */
    @JvmStatic
    fun saveEarlier(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(EARLIER_DONE, false)) return
        for ((song, path) in DownloadMetadata.savedEntries(context)) {
            val id = LyricsEmbed.trackId(song)
            if (id.isNotEmpty()) LyricsEmbed.payload(context, song, id, false)?.let { save(context, path, it.lyrics) }
        }
        prefs.edit().putBoolean(EARLIER_DONE, true).apply()
    }

    /** The name of the lyrics file for a song's file called [name]. */
    internal fun nameFor(name: String): String = name.substringBeforeLast('.') + ".lrc"

    internal fun isOurs(held: ByteArray): Boolean = held.size >= MARK.length && String(held, 0, MARK.length) == MARK

    /** Whether [bytes] take the place of a lyrics file that holds [held]. */
    internal fun replaces(held: ByteArray, bytes: ByteArray): Boolean = isOurs(held) && !held.contentEquals(bytes)

    private fun beside(context: Context, path: String): File? =
        File(path).takeIf { DownloadRecognition.isInManagedPublicFolder(context, it) }?.let { File(it.parentFile, nameFor(it.name)) }
}
