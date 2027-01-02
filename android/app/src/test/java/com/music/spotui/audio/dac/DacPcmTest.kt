/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (playback/audio/bitperfect/BitPerfectPcm.kt),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.music.spotui.audio.dac

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class DacPcmTest {

    private fun convert(input: ByteBuffer, encoding: Int, outputBits: Int, channels: Int = 1): Pair<ByteBuffer, Boolean> {
        val output = ByteBuffer.allocate(input.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
        val exact = DacPcm.convert(input, encoding, channels, outputBits, outputBits, output)
        output.flip()
        return output to exact
    }

    private fun bytes(buffer: ByteBuffer): ByteArray = ByteArray(buffer.remaining()).also { buffer.get(it) }

    @Test
    fun selectsOnlyAnIntegerFormatWithEnoughPrecision() {
        assertEquals(24, DacPcm.outputBits(24, listOf(16, 32, 24)))
        assertEquals(32, DacPcm.outputBits(24, listOf(16, 32)))
        assertNull(DacPcm.outputBits(24, listOf(16)))
        assertNull(DacPcm.outputBits(32, listOf(16, 24)))
    }

    @Test
    fun preservesPacked24BitSamplesIncludingSignExtremes() {
        val samples = byteArrayOf(0, 0, -128, -1, -1, 127, -1, -1, -1, 1, 0, 0)
        val (result, exact) = convert(ByteBuffer.wrap(samples), C.ENCODING_PCM_24BIT, 24)
        assertArrayEquals(samples, bytes(result))
        assertTrue(exact)
    }

    @Test
    fun readsBigEndian24BitAsTheSameSamples() {
        val bigEndian = byteArrayOf(-128, 0, 0, 127, -1, -1, -1, -1, -1, 0, 0, 1)
        val littleEndian = byteArrayOf(0, 0, -128, -1, -1, 127, -1, -1, -1, 1, 0, 0)
        val (result, _) = convert(ByteBuffer.wrap(bigEndian), C.ENCODING_PCM_24BIT_BIG_ENDIAN, 24)
        assertArrayEquals(littleEndian, bytes(result))
    }

    @Test
    fun padsLeastSignificantBitsWithoutChangingSampleAmplitude() {
        val input = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(Short.MIN_VALUE).putShort(Short.MAX_VALUE).putShort(-1)
        input.flip()
        val (result, exact) = convert(input, C.ENCODING_PCM_16BIT, 32)
        assertEquals(Int.MIN_VALUE, result.int)
        assertEquals(0x7fff0000, result.int)
        assertEquals(-65536, result.int)
        assertTrue(exact)
    }

    @Test
    fun carries32BitIntegersUntouched() {
        val input = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(Int.MIN_VALUE).putInt(Int.MAX_VALUE).putInt(0x01234567)
        input.flip()
        val (result, exact) = convert(input, C.ENCODING_PCM_32BIT, 32)
        assertEquals(Int.MIN_VALUE, result.int)
        assertEquals(Int.MAX_VALUE, result.int)
        assertEquals(0x01234567, result.int)
        assertTrue(exact)
    }

    @Test
    fun decoderFloatRoundTripPreservesEveryBitOf24BitSamples() {
        val samples = sweep()
        val input = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) input.putFloat(sample / 8388608f)
        input.flip()
        val (result, exact) = convert(input, C.ENCODING_PCM_FLOAT, 32)
        for (sample in samples) assertEquals(sample shl 8, result.int)
        assertTrue(exact)
    }

    /** Media3's own int-to-float step multiplies by 1/0x7FFFFFFF, not 2^-31. */
    @Test
    fun media3FloatRoundTripPreservesEveryBitOf24BitSamples() {
        val samples = sweep()
        val input = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) input.putFloat(((1.0 / 0x7FFFFFFF) * (sample shl 8)).toFloat())
        input.flip()
        val (result, exact) = convert(input, C.ENCODING_PCM_FLOAT, 24)
        for (sample in samples) {
            val actual = (result.get().toInt() and 255) or
                ((result.get().toInt() and 255) shl 8) or
                (result.get().toInt() shl 16)
            assertEquals(sample, actual)
        }
        assertTrue(exact)
    }

    @Test
    fun floatOfALossyDecoderIsRoundedTo24Bits() {
        val input = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.00000001f).putFloat(1.5f).putFloat(Float.NaN)
        input.flip()
        val (result, exact) = convert(input, C.ENCODING_PCM_FLOAT, 32)
        assertTrue(exact)
        assertEquals(0, result.int)
        assertEquals(8_388_607 shl 8, result.int)
        assertEquals(0, result.int)
    }

    /** Most "24-bit" files of an extension and every 16-bit song decoded as floating point fit a 16-bit DAC. */
    @Test
    fun wideSamplesThatHold16BitsFitA16BitDacUnchanged() {
        val samples = List(1000) { Random(5 + it).nextInt(-32768, 32768) } + listOf(-32768, 32767, 0)
        val floats = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        val packed = ByteBuffer.allocate(samples.size * 3)
        for (sample in samples) {
            floats.putFloat(sample / 32768f)
            packed.put(0).put(sample.toByte()).put((sample shr 8).toByte())
        }
        floats.flip()
        packed.flip()
        for ((input, encoding) in listOf(floats to C.ENCODING_PCM_FLOAT, packed to C.ENCODING_PCM_24BIT)) {
            val (result, exact) = convert(input, encoding, 16)
            assertTrue(exact)
            for (sample in samples) assertEquals(sample.toShort(), result.short)
        }
    }

    @Test
    fun stopsAtTheFirstSampleThatWouldBeRounded() {
        val input = ByteBuffer.wrap(byteArrayOf(0, 1, 0, 0, 2, 0, 1, 3, 0, 0, 4, 0))
        val output = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        assertFalse(DacPcm.convert(input, C.ENCODING_PCM_24BIT, 2, 16, 16, output))
        assertEquals("the first frame is written", 4, output.position())
        assertEquals("the second is still there", 6, input.position())
    }

    /** A DAC that plays 24 of 32 bits is given 32, and 32-bit songs that need all of them are not passed off as unchanged. */
    @Test
    fun theDacsOwnDepthCountsNotTheContainer() {
        val input = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0x01234500).putInt(0x01234501)
        input.flip()
        val output = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        assertFalse(DacPcm.convert(input, C.ENCODING_PCM_32BIT, 1, 32, 24, output))
        assertEquals(4, output.position())
        assertEquals(0x01234500, output.getInt(0))
    }

    @Test
    fun convertsOnlyWholeFramesThatFitTheOutput() {
        val input = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        repeat(5) { input.putShort(it.toShort()) }
        input.flip()
        // Room for one stereo 24-bit frame and a bit more, but not two.
        val output = ByteBuffer.allocate(8)
        DacPcm.convert(input, C.ENCODING_PCM_16BIT, 2, 24, 24, output)
        assertEquals(6, output.position())
        assertEquals(4, input.position())
    }

    private fun sweep(): List<Int> {
        val random = Random(17)
        return listOf(-8388608, 8388607, -1, 0, 1) + List(10000) { random.nextInt(-8388608, 8388608) }
    }
}
