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

package com.music.spotui.podcast.watch

import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.podcast.npv.TranscriptTiming

/** What is spoken at a moment as one short line, of which the first [lit] characters were said already. */
internal data class CaptionLine(val text: String, val lit: Int)

/** The longest line that is shown at once; a longer sentence goes on in the next one. */
private const val LINE_LENGTH = 38

/** How long a sentence stays after its last word when nothing follows it. */
private const val STAYS_MS = 2_500L

/** The longest line of the subtitles over a picture, which are up to two lines high. */
private const val SUBTITLE_LENGTH = 42

/** The sentence spoken at [ms] and how much of it was said, or null while nobody speaks and when the transcript does not say when. */
private fun Transcript.saidAt(ms: Long): CaptionLine? {
    if (timing == TranscriptTiming.NONE) return null
    val index = activeIndex(ms)
    val line = spoken.getOrNull(index) ?: return null
    // Without the times of its words nobody knows when a sentence ends: it stays until the next one.
    if (line.marks.isNotEmpty() && ms > line.marks.last().startMs + STAYS_MS) return null
    return CaptionLine(line.text, spokenChars(index, ms).coerceIn(0, line.text.length))
}

/** The line spoken at [ms], or null while nobody speaks and when the transcript does not say when. */
internal fun Transcript.captionAt(ms: Long): CaptionLine? {
    val (text, said) = saidAt(ms) ?: return null
    var from = 0
    while (from < text.length) {
        val to = endOfLine(text, from, LINE_LENGTH)
        // The word that is being said belongs to the line that begins with it.
        if (said <= to || to >= text.length) return text.substring(from, to).trimEnd().let { CaptionLine(it, (said - from).coerceIn(0, it.length)) }
        from = to
    }
    return null
}

/** The subtitles at [ms]: the two lines of the sentence in which the word stands that is being said, or none. */
internal fun Transcript.subtitleAt(ms: Long): List<String> {
    val (text, said) = saidAt(ms) ?: return emptyList()
    var from = 0
    while (from < text.length) {
        val half = endOfLine(text, from, SUBTITLE_LENGTH)
        val to = if (half < text.length) endOfLine(text, half, SUBTITLE_LENGTH) else half
        if (said <= to || to >= text.length) return listOf(text.substring(from, half).trim(), text.substring(half, to).trim()).filter { it.isNotEmpty() }
        from = to
    }
    return emptyList()
}

/** Where the line that begins at [from] ends: after the last whole word that fits, with the space behind it. */
private fun endOfLine(text: String, from: Int, length: Int): Int {
    if (text.length - from <= length) return text.length
    val space = text.lastIndexOf(' ', from + length)
    return if (space > from) space + 1 else (from + length).coerceAtMost(text.length)
}
