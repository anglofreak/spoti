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
package com.music.spotui.share.video

import com.music.spotui.lyrics.studio.StudioLine
import kotlin.math.abs

/**
 * Pure clip-range and frame-timing calculations for lyric video export.
 *
 * Clips start at the beginning of a chosen or currently sung line and end at the end of a line,
 * defaulting to 30 seconds and capped at 60 seconds.
 */
object LyricClipRange {
    const val DEFAULT_CLIP_MS = 30_000L
    const val MAX_CLIP_MS = 60_000L
    const val MIN_CLIP_MS = 1_000L
    const val FPS = 30
    const val DEFAULT_LINE_FALLBACK_MS = 4_000L

    /** The chosen slice of timed lyric lines for a video. */
    data class Clip(
        val startLine: Int,
        val endLine: Int,
        val startMs: Long,
        val endMs: Long,
    ) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(MIN_CLIP_MS)
    }

    /** Computes the end timestamp of line [index] within [sung] (using [songDurationMs] as fallback for the last line). */
    fun lineEndMs(sung: List<StudioLine>, index: Int, songDurationMs: Long = 0L): Long {
        if (index !in sung.indices) return 0L
        val line = sung[index]
        val explicit = maxOf(line.endMs, line.sungUntilMs ?: 0L)
        if (explicit > line.timeMs) return explicit
        val nextStart = sung.getOrNull(index + 1)?.timeMs ?: 0L
        if (nextStart > line.timeMs) return nextStart
        if (songDurationMs > line.timeMs) return minOf(songDurationMs, line.timeMs + 8_000L)
        return line.timeMs + DEFAULT_LINE_FALLBACK_MS
    }

    /**
     * Chooses the initial clip range starting from [startLineHint] (when valid), else the line
     * being sung at [positionMs], else the first line, extending to the end of a line up to
     * [DEFAULT_CLIP_MS] (at most [MAX_CLIP_MS]).
     */
    fun defaultClip(
        sung: List<StudioLine>,
        startLineHint: Int? = null,
        positionMs: Long = 0L,
        songDurationMs: Long = 0L,
    ): Clip {
        if (sung.isEmpty()) return Clip(0, 0, 0L, MIN_CLIP_MS)
        val startLine = when {
            startLineHint != null && startLineHint in sung.indices -> startLineHint
            positionMs > 0L -> sung.indexOfLast { it.timeMs <= positionMs }.coerceAtLeast(0)
            else -> 0
        }
        return clipFromStart(sung, startLine, DEFAULT_CLIP_MS, songDurationMs)
    }

    /** Builds a clip starting at [startLine] that reaches at most [targetMs] (clamped to [MAX_CLIP_MS]). */
    fun clipFromStart(
        sung: List<StudioLine>,
        startLine: Int,
        targetMs: Long = DEFAULT_CLIP_MS,
        songDurationMs: Long = 0L,
    ): Clip {
        if (sung.isEmpty()) return Clip(0, 0, 0L, MIN_CLIP_MS)
        val clampedStart = startLine.coerceIn(0, sung.lastIndex)
        val startMs = sung[clampedStart].timeMs.coerceAtLeast(0L)
        val budget = targetMs.coerceIn(MIN_CLIP_MS, MAX_CLIP_MS)
        var endLine = clampedStart
        for (i in clampedStart..sung.lastIndex) {
            val end = lineEndMs(sung, i, songDurationMs)
            if (end - startMs <= budget) {
                endLine = i
            } else {
                break
            }
        }
        val rawEnd = lineEndMs(sung, endLine, songDurationMs)
        val clampedEnd = rawEnd.coerceIn(startMs + MIN_CLIP_MS, startMs + MAX_CLIP_MS)
        return Clip(clampedStart, endLine, startMs, clampedEnd)
    }

    /**
     * Moves the start handle to [newStartLine], keeping [current.endLine] when within [MAX_CLIP_MS]
     * or pulling the end line back so the clip stays at most [MAX_CLIP_MS].
     */
    fun moveStart(sung: List<StudioLine>, current: Clip, newStartLine: Int, songDurationMs: Long = 0L): Clip {
        if (sung.isEmpty()) return current
        val startLine = newStartLine.coerceIn(0, sung.lastIndex)
        val startMs = sung[startLine].timeMs.coerceAtLeast(0L)
        var endLine = current.endLine.coerceIn(startLine, sung.lastIndex)
        while (endLine > startLine && lineEndMs(sung, endLine, songDurationMs) - startMs > MAX_CLIP_MS) {
            endLine--
        }
        val endMs = lineEndMs(sung, endLine, songDurationMs).coerceIn(startMs + MIN_CLIP_MS, startMs + MAX_CLIP_MS)
        return Clip(startLine, endLine, startMs, endMs)
    }

    /**
     * Moves the end handle to [newEndLine], keeping [current.startLine] when within [MAX_CLIP_MS]
     * or advancing the start line so the clip stays at most [MAX_CLIP_MS].
     */
    fun moveEnd(sung: List<StudioLine>, current: Clip, newEndLine: Int, songDurationMs: Long = 0L): Clip {
        if (sung.isEmpty()) return current
        val endLine = newEndLine.coerceIn(0, sung.lastIndex)
        var startLine = current.startLine.coerceIn(0, endLine)
        val rawEnd = lineEndMs(sung, endLine, songDurationMs)
        while (startLine < endLine && rawEnd - sung[startLine].timeMs.coerceAtLeast(0L) > MAX_CLIP_MS) {
            startLine++
        }
        val startMs = sung[startLine].timeMs.coerceAtLeast(0L)
        val endMs = rawEnd.coerceIn(startMs + MIN_CLIP_MS, startMs + MAX_CLIP_MS)
        return Clip(startLine, endLine, startMs, endMs)
    }

    /**
     * [from] with its [part] at [toMs]: an end at the nearest bound of a line, or the whole clip at the nearest line
     * with as many lines as fit into its length.
     */
    fun moved(sung: List<StudioLine>, from: Clip, part: ClipPart, toMs: Long, songDurationMs: Long = 0L): Clip {
        if (sung.isEmpty()) return from
        fun nearest(place: (Int) -> Long) = sung.indices.minBy { abs(place(it) - toMs) }
        return when (part) {
            ClipPart.START -> moveStart(sung, from, nearest { sung[it].timeMs }, songDurationMs)
            ClipPart.END -> moveEnd(sung, from, nearest { lineEndMs(sung, it, songDurationMs) }, songDurationMs)
            ClipPart.WHOLE -> clipFromStart(sung, nearest { sung[it].timeMs }, from.durationMs, songDurationMs)
        }
    }

    /** A clip of 30 seconds stays below 10 MB, which is as much as Discord takes from everybody. */
    private const val CLIP_BYTES = 9_800_000L
    private const val MIN_BITRATE = 2_400_000L
    private const val MAX_BITRATE = 6_000_000L

    /** The picture's bits per second for a clip of [durationMs]; shorter ones get more. */
    internal fun bitrateFor(durationMs: Long): Int =
        (CLIP_BYTES * 8_000L / durationMs.coerceAtLeast(1L) - AudioClipMath.TARGET_BITRATE).coerceIn(MIN_BITRATE, MAX_BITRATE).toInt()

    /** Number of frames in a clip of [durationMs] at [fps] frames per second. */
    fun frameCount(durationMs: Long, fps: Int = FPS): Int =
        ((durationMs.coerceAtLeast(MIN_CLIP_MS) * fps) / 1_000L).toInt().coerceAtLeast(1)

    /** Presentation timestamp in nanoseconds for frame [frameIndex] at [fps]. */
    fun framePtsNs(frameIndex: Int, fps: Int = FPS): Long =
        (frameIndex.toLong() * 1_000_000_000L) / fps.toLong()

    /** Song position in milliseconds corresponding to video frame [frameIndex] of a song that plays at [speed]. */
    fun framePositionMs(startMs: Long, frameIndex: Int, fps: Int = FPS, speed: Float = 1f): Long =
        startMs + (frameIndex * 1_000.0 * speed / fps).toLong()
}

/** What a drag on the bar of a clip moves. */
enum class ClipPart { START, END, WHOLE }
