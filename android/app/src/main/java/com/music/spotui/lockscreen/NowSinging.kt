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

package com.music.spotui.lockscreen

import android.content.Context
import android.os.SystemClock
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.notification.normalizeSessionArtworkUriString
import com.music.spotui.ui.widget.WidgetLyrics

/**
 * The playing song at one moment, with its synced lines: what a screen that follows the words needs
 * to draw by itself until it is told of the next moment.
 */
internal class NowSinging(
    val song: SongsModel,
    /** Address of the cover, matching [SessionCover]. */
    val cover: String?,
    val playing: Boolean,
    val durationMs: Long,
    /** Changes with [lines]. */
    val linesKey: String,
    val lines: List<LockGlowLyrics.Line>,
    private val positionMs: Long,
    private val takenAt: Long,
    private val speed: Float,
    private val offsetMs: Long,
) {
    /** The position in the song at [uptime] ([SystemClock.uptimeMillis]). */
    fun position(uptime: Long): Long {
        val moved = if (playing) ((uptime - takenAt) * speed).toLong() else 0L
        val at = positionMs + moved
        return if (durationMs > 0L) at.coerceIn(0L, durationMs) else at.coerceAtLeast(0L)
    }

    /** The position in the lyrics at [uptime]: the song's, with the listener's timing and a lead for drawing. */
    fun lyricsAt(uptime: Long): Long = position(uptime) - offsetMs + LEAD_MS

    /** How long, in ms, the lyrics take for [songMs] of the song at the current speed. */
    fun realTime(songMs: Long): Long = (songMs / speed).toLong()

    /**
     * Takes these moments from the player, for one screen, and asks for the lyrics of each song
     * once. They come from [WidgetLyrics], which shares the source and the cache of the lyrics screen.
     */
    class Reader(private val context: Context) {
        private var asked = ""
        private var generation = -1
        private var lines = emptyList<LockGlowLyrics.Line>()

        /** The current moment, or null while no song is loaded. Main thread. */
        fun now(): NowSinging? {
            val state = SongPlayer.currentState() ?: return null
            val queue = state.queue.value
            val id = state.songId.value
            val song = queue.getOrNull(state.songIndex.value)?.takeIf { it.id == id }
                ?: queue.firstOrNull { it.id == id } ?: return null
            if (song.title.isBlank()) return null
            val duration = SongPlayer.getDuration().takeIf { it > 0L } ?: song.durationMs.toLong().coerceAtLeast(0L)
            val name = "${song.spotifyTrackId}|${song.title}|${song.singer}"
            if (name != asked) {
                asked = name
                val length = song.durationMs.toLong().takeIf { it > 0L } ?: duration
                WidgetLyrics.want(context, song.spotifyTrackId, song.title, song.singer, length) {}
            }
            val current = WidgetLyrics.generation
            if (current != generation) {
                generation = current
                lines = linesOf(WidgetLyrics.current())
            }
            return NowSinging(
                song = song,
                cover = normalizeSessionArtworkUriString(state.coverUri.value),
                playing = state.playingState.value,
                durationMs = duration,
                linesKey = "$name|$generation",
                lines = lines,
                positionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L),
                takenAt = SystemClock.uptimeMillis(),
                speed = SongPlayer.getPlaybackSpeed().takeIf { it > 0f } ?: 1f,
                offsetMs = WidgetLyrics.offset(context),
            )
        }
    }

    companion object {
        /** A frame is seen a little after it is drawn, so the words light up this much earlier. */
        private const val LEAD_MS = 80L

        /** The lines in the form that [LockGlowLyrics] draws. */
        fun linesOf(source: List<WidgetLyrics.Line>): List<LockGlowLyrics.Line> = source.map { line ->
            val words = line.words.takeIf { it.isNotEmpty() }?.let { timed ->
                Array(timed.size) { longArrayOf(timed[it].from.toLong(), timed[it].to.toLong(), timed[it].start, timed[it].end) }
            }
            LockGlowLyrics.Line(line.start, line.end, line.text, words)
        }
    }
}

/** The cover the media session shows, as a JPEG, for screens that draw it themselves. */
internal object SessionCover {
    class Picture(val key: String, val bytes: ByteArray)

    @Volatile
    var latest: Picture? = null
        private set

    fun set(key: String, bytes: ByteArray) {
        if (latest?.key != key) latest = Picture(key, bytes)
    }
}
