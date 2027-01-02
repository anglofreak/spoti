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
package com.music.spotui.share

import android.graphics.Bitmap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.karaoke.KaraokeInput
import com.music.spotui.lyrics.studio.StudioLine

/** Card tabs shown in the share sheet. Only modes that apply to the current item appear. */
enum class ShareMode { SONG, LYRICS, VIDEO }

/** Background style for the upright Song card; [PAPER] is a photo on a ruled page. */
enum class CardBackground { COLOR, GRADIENT, BLACK, PAPER }

/**
 * Everything the share sheet needs to display and share one item (a song, album, artist,
 * playlist, show, or episode).
 */
internal class ShareTarget(
    val kind: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String = "",
    /** Public link to share, or null for local files without a catalog page. */
    val link: String? = null,
    /** Fallback plain text when [link] is null. */
    val plainText: String = "",
    val trackId: String = "",
    val song: SongsModel? = null,
    val initialMode: ShareMode = ShareMode.SONG,
    val initialLines: List<StudioLine>? = null,
    val initialSelectedRange: IntRange? = null,
    val initialPositionMs: Long = 0L,
    val initialCover: Bitmap? = null,
    val initialBlurred: Bitmap? = null,
    val initialAccent: Int? = null,
    val audioInput: KaraokeInput? = null,
) {
    /** Whether this item is a song that can show Lyrics and Video cards when lyrics exist. */
    val isSong: Boolean get() = kind == KIND_SONG

    companion object {
        const val KIND_SONG = "track"
        const val KIND_ALBUM = "album"
        const val KIND_ARTIST = "artist"
        const val KIND_PLAYLIST = "playlist"
        const val KIND_SHOW = "show"
        const val KIND_EPISODE = "episode"
    }
}

/**
 * Returns the tabs available for an item.
 *
 * Song always appears. Lyrics appears for songs that have non-gap lyric text, and Video appears
 * when at least one non-gap lyric line carries a timestamp.
 */
fun availableShareModes(isSong: Boolean, lines: List<StudioLine>): List<ShareMode> {
    if (!isSong) return listOf(ShareMode.SONG)
    val sung = lines.filter { !it.isGap && it.text.isNotBlank() }
    if (sung.isEmpty()) return listOf(ShareMode.SONG)
    val timed = sung.any { it.timeMs > 0L }
    return if (timed) listOf(ShareMode.SONG, ShareMode.LYRICS, ShareMode.VIDEO)
    else listOf(ShareMode.SONG, ShareMode.LYRICS)
}

/** Selection rules for choosing up to five consecutive lyric lines on the Lyrics card. */
object LyricSelection {
    const val MAX_LINES = 5
    const val DEFAULT_LINES = 2

    /**
     * Picks the default consecutive line range (up to [DEFAULT_LINES]) starting at the line being
     * sung at [positionMs], or from the first line when [positionMs] is 0 or lyrics are unsynced.
     */
    fun defaultRange(sung: List<StudioLine>, positionMs: Long): IntRange {
        if (sung.isEmpty()) return IntRange.EMPTY
        val synced = sung.any { it.timeMs > 0L }
        val start = if (!synced || positionMs <= 0L) {
            0
        } else {
            val active = sung.indexOfLast { it.timeMs <= positionMs }
            if (active >= 0) active else 0
        }
        val clampedStart = start.coerceIn(0, sung.lastIndex)
        val end = (clampedStart + DEFAULT_LINES - 1).coerceAtMost(sung.lastIndex)
        return clampedStart..end
    }

    /**
     * Updates a consecutive [current] line range when the listener taps [index].
     *
     * Tapping an adjacent line expands the selection up to [maxLines]. Tapping the start or end of
     * a multi-line selection shrinks it by one line. Tapping another line within [maxLines] of the
     * current range extends to it; tapping a line farther away starts a new single-line selection.
     */
    fun toggle(current: IntRange, index: Int, totalLines: Int, maxLines: Int = MAX_LINES): IntRange {
        if (totalLines <= 0 || index !in 0 until totalLines) return current
        if (current.isEmpty()) return index..index
        val first = current.first.coerceIn(0, totalLines - 1)
        val last = current.last.coerceIn(first, totalLines - 1)
        val count = last - first + 1
        return when {
            index == first && count > 1 -> (first + 1)..last
            index == last && count > 1 -> first..(last - 1)
            index == first && count == 1 -> first..first
            index in (first + 1) until last -> index..index
            index < first -> {
                val needed = last - index + 1
                if (needed <= maxLines) index..last else index..index
            }
            else -> {
                val needed = index - first + 1
                if (needed <= maxLines) first..index else index..index
            }
        }
    }
}
