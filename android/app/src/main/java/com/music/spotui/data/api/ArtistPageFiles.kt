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
package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import com.music.spotui.data.entity.ArtistOverviewModel
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json

/**
 * The artist pages opened last, each in a small file of the cache folder, so that a page seen
 * before can be shown without a connection after the app was started again. A file is only read
 * when the page cannot be requested.
 */
internal object ArtistPageFiles {
    private const val TAG = "ArtistPageFiles"
    private const val FOLDER = "artist-pages"
    private const val MOST = 60
    private val ID = Regex("[A-Za-z0-9]{10,40}")
    private val json = Json { ignoreUnknownKeys = true }

    private fun folder(context: Context) = File(context.cacheDir, FOLDER)

    /** Keeps [page] and drops the files of the artists opened longest ago past [MOST]. */
    @Synchronized
    fun write(context: Context, page: ArtistOverviewModel) {
        if (!ID.matches(page.id)) return
        runCatching {
            val folder = folder(context).apply { mkdirs() }
            val fresh = File(folder, page.id + ".new")
            GZIPOutputStream(fresh.outputStream()).use { it.write(json.encodeToString(ArtistOverviewModel.serializer(), page).toByteArray()) }
            if (!fresh.renameTo(File(folder, page.id))) fresh.delete()
            folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MOST).forEach { it.delete() }
        }.onFailure { Log.w(TAG, "The page was not kept", it) }
    }

    /** The page kept for the artist [id], or null when there is none. */
    @Synchronized
    fun read(context: Context, id: String): ArtistOverviewModel? {
        if (!ID.matches(id)) return null
        val file = File(folder(context), id)
        if (!file.isFile) return null
        return runCatching {
            val text = file.inputStream().use { GZIPInputStream(it).readBytes().decodeToString() }
            json.decodeFromString(ArtistOverviewModel.serializer(), text)
        }.onFailure {
            Log.w(TAG, "The kept page could not be read", it)
            file.delete()
        }.getOrNull()
    }
}
