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
import com.music.spotui.podcast.npv.TranscriptKind
import com.music.spotui.podcast.npv.TranscriptLine
import com.music.spotui.podcast.npv.TranscriptTiming
import com.music.spotui.podcast.npv.WordMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks single-line captions and two-line subtitles in [CaptionLine]. */
class CaptionLineTest {
    private fun wordTranscript(text: String, marks: List<WordMark>, startMs: Long = 1_000L): Transcript = Transcript(
        lines = listOf(
            TranscriptLine(0L, "Section Heading", TranscriptKind.TITLE),
            TranscriptLine(startMs, text, TranscriptKind.TEXT, marks),
        ),
        timing = TranscriptTiming.WORDS,
    )

    @Test
    fun returnsNothingWithoutTimingBeforeFirstLineOrAfterSilenceGap() {
        val untimed = Transcript(listOf(TranscriptLine(0L, "Static line")), TranscriptTiming.NONE)
        assertNull(untimed.captionAt(1_000L))
        assertTrue(untimed.subtitleAt(1_000L).isEmpty())

        val timed = wordTranscript("Hello there", listOf(WordMark(1_000L, 6), WordMark(1_500L, 5)))
        assertNull(timed.captionAt(999L))
        assertTrue(timed.subtitleAt(999L).isEmpty())

        // Stays for 2.5 s after the last word mark, then clears.
        assertEquals(CaptionLine("Hello there", 11), timed.captionAt(4_000L))
        assertEquals(listOf("Hello there"), timed.subtitleAt(4_000L))
        assertNull(timed.captionAt(4_001L))
        assertTrue(timed.subtitleAt(4_001L).isEmpty())
    }

    @Test
    fun captionAtWrapsLongSentencesAtWordBoundariesAndAdvancesWithSpokenWords() {
        val text = "one two three four five six seven eight nine ten"
        val marks = listOf(
            WordMark(1_000L, 34), // "one two three four five six seven "
            WordMark(2_000L, 6), // "eight "
            WordMark(3_000L, 8), // "nine ten"
        )
        val transcript = wordTranscript(text, marks)

        val firstLine = transcript.captionAt(1_500L)!!
        assertEquals("one two three four five six seven", firstLine.text)
        assertTrue("lit (${firstLine.lit}) should not exceed text length (${firstLine.text.length})", firstLine.lit <= firstLine.text.length)

        // Once "eight" begins, captionAt moves onto the second wrapped line.
        val secondLine = transcript.captionAt(2_000L)!!
        assertEquals("eight nine ten", secondLine.text)
        assertEquals(6, secondLine.lit)

        // A single word longer than 38 characters splits without looping.
        val unbreakable = "a".repeat(50)
        val hard = wordTranscript(unbreakable, listOf(WordMark(1_000L, 10), WordMark(2_000L, 40)))
        assertEquals(CaptionLine("a".repeat(38), 10), hard.captionAt(1_000L))
        assertEquals(CaptionLine("a".repeat(12), 12), hard.captionAt(2_000L))
    }

    @Test
    fun subtitleAtSplitsIntoPairsOfUpToFortyTwoCharacterLines() {
        val text = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau upsilon"
        val marks = listOf(
            WordMark(1_000L, 20),
            WordMark(3_000L, 85),
        )
        val transcript = wordTranscript(text, marks)

        val firstPair = transcript.subtitleAt(1_000L)
        assertEquals(2, firstPair.size)
        assertTrue(firstPair.all { it.length <= 42 })
        assertTrue(firstPair.first().startsWith("alpha"))

        val secondPair = transcript.subtitleAt(3_000L)
        assertTrue(secondPair.isNotEmpty() && secondPair.size <= 2)
        assertTrue(secondPair.all { it.length <= 42 })
        assertTrue(secondPair.last().endsWith("upsilon"))
    }
}
