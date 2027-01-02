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
package com.music.spotui.drive

import android.content.Context
import com.music.spotui.cache.CachedSong
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.ui.drive.driveSize

/**
 * Estimates how many bytes a list of songs will take in Google Drive before sending them.
 *
 * Only songs that Drive can hold and does not already hold are counted. When a song already has a
 * local file on the phone (a download or a cached copy that meets the chosen quality), its real
 * size is used; otherwise the size is estimated from the song's duration and the download quality
 * tier. No network requests are made.
 */
object DriveSizeEstimate {

    /**
     * Estimated size for unsaved songs and, when the app already knows it, the account's free
     * space in Google Drive.
     */
    data class Result(
        val bytes: Long,
        val songCount: Int,
        val freeBytes: Long?,
    )

    /**
     * Estimates the upload size for [songs] against the local Drive index and the current download
     * quality tier. Safe to call on a background thread; never touches the network.
     */
    fun estimate(context: Context, songs: List<SongsModel>): Result {
        val tier = PluginRoutes.downloadTier(context)
        val alreadyInDrive = HashSet<String>()
        val realSizes = HashMap<String, Long>()
        val eligible = ArrayList<SongsModel>()
        val seen = HashSet<String>()
        for (song in songs) {
            val id = song.spotifyTrackId
            if (!DriveDownloads.hasPlace(song) || !seen.add(id)) continue
            eligible += song
            if (DriveDownloads.holds(context, song, tier)) {
                alreadyInDrive += id
                continue
            }
            val known = localSizeBytes(context, song, tier)
            if (known > 0L) realSizes[id] = known
        }
        val state = DriveStore.now(context)
        val free = if (state.limit > 0L) (state.limit - state.used).coerceAtLeast(0L) else null
        return compute(eligible, tier, alreadyInDrive, realSizes, free)
    }

    /**
     * Pure calculation over [songs]: skips duplicates and songs in [alreadyInDrive], uses
     * [realSizes] where present, and falls back to [DriveCopy.usualBytes] for the rest.
     */
    internal fun compute(
        songs: List<SongsModel>,
        tier: String,
        alreadyInDrive: Set<String>,
        realSizes: Map<String, Long>,
        freeBytes: Long?,
    ): Result {
        var total = 0L
        var count = 0
        val seen = HashSet<String>()
        for (song in songs) {
            val id = song.spotifyTrackId
            if (id.length != 22 || !seen.add(id)) continue
            if (id in alreadyInDrive) continue
            count++
            val real = realSizes[id]
            total += if (real != null && real > 0L) real else DriveCopy.usualBytes(tier, song.durationMs.coerceAtLeast(0))
        }
        return Result(bytes = total, songCount = count, freeBytes = freeBytes)
    }

    /** Returns a short estimate label such as "About 4.2 GB", or null when nothing needs saving. */
    fun shortLabel(result: Result?): String? {
        if (result == null || result.bytes <= 0L || result.songCount <= 0) return null
        return Lang.format("About {}", driveSize(result.bytes))
    }

    /**
     * Returns the estimate label together with Drive's known free space when available, such as
     * "About 4.2 GB · 11.3 GB free", or null when nothing needs saving.
     */
    fun fullLabel(result: Result?): String? {
        val about = shortLabel(result) ?: return null
        val free = result?.freeBytes ?: return about
        return "$about · ${Lang.format("{} free", driveSize(free))}"
    }

    private fun localSizeBytes(context: Context, song: SongsModel, tier: String): Long {
        val downloaded = runCatching {
            val saved = savedPlaybackPath(context, song, song.url)?.let { DownloadFolder.asFile(context, it) }
                ?: return@runCatching 0L
            val length = saved.length()
            if (length <= 0L) return@runCatching 0L
            if (!DriveCopy.meets(tier, saved.extension, DriveCopy.kbpsOf(length, song.durationMs))) return@runCatching 0L
            length
        }.getOrDefault(0L)
        if (downloaded > 0L) return downloaded
        return runCatching {
            CachedSong.find(context, song, tier) { DriveSongs.takes(it) }?.bytes ?: 0L
        }.getOrDefault(0L)
    }
}
