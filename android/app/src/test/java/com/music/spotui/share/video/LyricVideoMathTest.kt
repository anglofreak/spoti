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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests lyric video clip selection, frame timing, audio trimming/fades, and MP4 fast-start rewriting. */
class LyricVideoMathTest {

    private fun timedLines(count: Int, stepMs: Long = 5_000L): List<StudioLine> =
        (0 until count).map { i ->
            val start = (i + 1) * stepMs
            StudioLine(start, "Line $i", sungUntilMs = start + stepMs - 200L)
        }

    @Test
    fun defaultClipStartsAtActiveLineAndTargetsThirtySeconds() {
        val lines = timedLines(20, stepMs = 5_000L) // 5 s .. 105 s
        val clip = LyricClipRange.defaultClip(lines, startLineHint = null, positionMs = 21_000L, songDurationMs = 120_000L)
        // Active line at 21 s is index 3 (starts at 20 s).
        assertEquals(3, clip.startLine)
        assertEquals(20_000L, clip.startMs)
        assertTrue("Default clip should not exceed 30 s", clip.durationMs <= LyricClipRange.DEFAULT_CLIP_MS)
        assertTrue("Default clip should span multiple lines (~30 s)", clip.durationMs >= 25_000L)
    }

    @Test
    fun clipHandlesEnforceSixtySecondMaximumAndLineBounds() {
        val lines = timedLines(30, stepMs = 5_000L)
        val initial = LyricClipRange.defaultClip(lines, startLineHint = 0, positionMs = 0L, songDurationMs = 180_000L)
        val stretched = LyricClipRange.moveEnd(lines, initial, newEndLine = 25, songDurationMs = 180_000L)
        assertEquals(25, stretched.endLine)
        assertTrue("Clip must never exceed 60 s", stretched.durationMs <= LyricClipRange.MAX_CLIP_MS)
        assertTrue("Start line should advance when end moves past 60 s", stretched.startLine > 0)

        val pulledBack = LyricClipRange.moveStart(lines, stretched, newStartLine = 0, songDurationMs = 180_000L)
        assertEquals(0, pulledBack.startLine)
        assertTrue("End line should pull back to keep clip <= 60 s", pulledBack.durationMs <= LyricClipRange.MAX_CLIP_MS)
    }

    @Test
    fun aDragMovesOneEndOrTheWholeClipToTheNearestLine() {
        val lines = timedLines(30, stepMs = 5_000L)
        val clip = LyricClipRange.defaultClip(lines, startLineHint = 4, songDurationMs = 180_000L)
        fun moved(part: ClipPart, toMs: Long) = LyricClipRange.moved(lines, clip, part, toMs, 180_000L)
        assertEquals(35_000L, moved(ClipPart.START, 36_900L).startMs)
        assertEquals(clip.endMs, moved(ClipPart.START, 36_900L).endMs)
        assertEquals(clip.startMs, moved(ClipPart.END, 70_500L).startMs)
        assertEquals(69_800L, moved(ClipPart.END, 70_500L).endMs)
        val whole = moved(ClipPart.WHOLE, 101_000L)
        assertEquals(100_000L, whole.startMs)
        assertEquals(clip.durationMs, whole.durationMs)
        // At the end of the song the clip keeps the lines that are left.
        assertEquals(29, moved(ClipPart.WHOLE, 180_000L).endLine)
    }

    @Test
    fun aClipOfThirtySecondsFitsIntoTenMegabytes() {
        fun bytes(ms: Long) = (LyricClipRange.bitrateFor(ms) + AudioClipMath.TARGET_BITRATE).toLong() * ms / 8_000L
        assertTrue(bytes(30_000L) < 10_000_000L)
        assertTrue(LyricClipRange.bitrateFor(5_000L) > LyricClipRange.bitrateFor(30_000L))
        assertEquals(LyricClipRange.bitrateFor(45_000L), LyricClipRange.bitrateFor(60_000L))
    }

    @Test
    fun frameTimesAreExactAtThirtyFps() {
        assertEquals(900, LyricClipRange.frameCount(30_000L, 30))
        assertEquals(0L, LyricClipRange.framePtsNs(0, 30))
        assertEquals(1_000_000_000L, LyricClipRange.framePtsNs(30, 30))
        assertEquals(30_000_000_000L, LyricClipRange.framePtsNs(900, 30))
        assertEquals(12_000L, LyricClipRange.framePositionMs(12_000L, 0, 30))
        assertEquals(13_000L, LyricClipRange.framePositionMs(12_000L, 30, 30))
        assertEquals(12_500L, LyricClipRange.framePositionMs(12_000L, 15, 30))
        // A song at half the speed has come half as far after a second of the video.
        assertEquals(12_500L, LyricClipRange.framePositionMs(12_000L, 30, 30, speed = 0.5f))
    }

    @Test
    fun audioFadeIn50msAndFadeOut300msMatchSpec() {
        val sr = 48_000
        val total = sr * 10L // 10 seconds
        assertEquals(0f, AudioClipMath.fadeGain(0L, total, sr), 0.001f)
        // Halfway through 50 ms fade-in (25 ms = 1200 samples) -> ~0.5
        assertEquals(0.5f, AudioClipMath.fadeGain(1_200L, total, sr), 0.01f)
        // At 50 ms (2400 samples) and middle -> 1.0
        assertEquals(1f, AudioClipMath.fadeGain(2_400L, total, sr), 0.001f)
        assertEquals(1f, AudioClipMath.fadeGain(total / 2L, total, sr), 0.001f)
        // Halfway through 300 ms fade-out (150 ms before end = 7200 samples remaining) -> ~0.5
        assertEquals(0.5f, AudioClipMath.fadeGain(total - 1L - 7_200L, total, sr), 0.01f)
        // Very last sample -> 0.0
        assertEquals(0f, AudioClipMath.fadeGain(total - 1L, total, sr), 0.001f)
    }

    @Test
    fun theFadeIsTheSameHoweverTheClipIsCutIntoBlocks() {
        val sr = 48_000
        val total = 24_000
        fun loud(frames: Int) = ShortArray(frames * 2) { if (it % 2 == 0) 16_000 else -16_000 }
        val whole = loud(total).also { AudioClipMath.fade(it, total, 0L, total.toLong(), sr) }
        val first = loud(1_000).also { AudioClipMath.fade(it, 1_000, 0L, total.toLong(), sr) }
        val rest = loud(total - 1_000).also { AudioClipMath.fade(it, total - 1_000, 1_000L, total.toLong(), sr) }
        assertArrayEquals(whole, first + rest)
        assertEquals(0, whole[0].toInt())
        assertEquals(16_000, whole[5_000 * 2].toInt())
        assertEquals(-16_000, whole[5_000 * 2 + 1].toInt())
        assertEquals(0, whole[whole.lastIndex].toInt())
    }

    @Test
    fun outputSampleRatePreserves44100And48000AndResamplesOthers() {
        assertEquals(44_100, AudioClipMath.outputSampleRate(44_100))
        assertEquals(48_000, AudioClipMath.outputSampleRate(48_000))
        assertEquals(48_000, AudioClipMath.outputSampleRate(22_050))
        assertEquals(48_000, AudioClipMath.outputSampleRate(96_000))
    }

    @Test
    fun mp4FastStartMovesMoovBeforeMdatAndShiftsStco() {
        fun atom(type: String, payload: ByteArray): ByteArray {
            val buf = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
            buf.putInt(8 + payload.size)
            buf.put(type.toByteArray(Charsets.US_ASCII))
            buf.put(payload)
            return buf.array()
        }
        val ftyp = atom("ftyp", ByteArray(8))
        val mdat = atom("mdat", ByteArray(64))
        // Original mdat payload starts at ftyp.size + 8 = 24.
        val origOffset = ftyp.size + 8
        val stcoPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(0) // version + flags
            .putInt(1) // 1 entry
            .putInt(origOffset)
            .array()
        val moov = atom("moov", atom("trak", atom("mdia", atom("minf", atom("stbl", atom("stco", stcoPayload))))))

        val input = File.createTempFile("faststart-in", ".mp4")
        val output = File.createTempFile("faststart-out", ".mp4")
        try {
            input.writeBytes(ftyp + mdat + moov)
            assertTrue(Mp4FastStart.moveMoovToFront(input, output))
            val outBytes = output.readBytes()
            assertEquals(input.length().toInt(), outBytes.size)
            // After ftyp (16 bytes), the next atom must now be moov!
            val secondType = String(outBytes, ftyp.size + 4, 4, Charsets.US_ASCII)
            assertEquals("moov", secondType)
            // The single stco entry must be shifted by moov.size.
            val stcoIndex = String(outBytes, Charsets.ISO_8859_1).indexOf("stco")
            val shiftedOffset = ByteBuffer.wrap(outBytes, stcoIndex + 12, 4).order(ByteOrder.BIG_ENDIAN).int
            assertEquals(origOffset + moov.size, shiftedOffset)
        } finally {
            input.delete()
            output.delete()
        }
    }
}
