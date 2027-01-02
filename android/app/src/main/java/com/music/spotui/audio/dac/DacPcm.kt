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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round

/**
 * Changes how PCM samples are written without changing their values: no gain, no dither and no
 * resampling.
 *
 * Android's FLAC decoder and the FFmpeg decoder give 16-bit samples or floating-point ones, and only
 * the latter carry 24 bits. Such a sample is taken back to the integer it was made from. Two scalings
 * occur: a division by 2^23, and Media3's multiplication by 1 / 0x7FFFFFFF. Both stay within a quarter
 * of a step of the integer, so rounding finds it, and [isExact24] confirms it. A sample that fits
 * neither comes from a lossy decoder.
 */
internal object DacPcm {
    private val INTEGER_BITS = listOf(16, 24, 32)

    /** The rates to try on an output that does not say what it takes. */
    val STANDARD_RATES = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000, 705_600, 768_000)

    /** Media3's factor from integer to float, kept to the bit so that its result can be derived again. */
    private const val MEDIA3_FLOAT_FACTOR = 1.0 / 0x7FFFFFFF

    /** The smallest of the [supported] sample sizes that holds [sourceBits], or null. */
    fun outputBits(sourceBits: Int, supported: Collection<Int>): Int? =
        supported.filter { it in INTEGER_BITS && it >= sourceBits }.minOrNull()

    /** [outputBits], or else the largest size the DAC has. */
    fun dacBits(sourceBits: Int, supported: Collection<Int>): Int? =
        outputBits(sourceBits, supported) ?: supported.filter { it in INTEGER_BITS }.maxOrNull()

    /**
     * The rates of [offered] for a song of [source] Hz, best first: its own; a multiple of it, which
     * keeps everything; the highest one below it of the same family, which has the simplest ratio;
     * then the other family, the nearest above before the highest below.
     */
    fun rankRates(source: Int, offered: Collection<Int>): List<Int> {
        fun family(rate: Int) = rate % 11_025 == 0
        return offered.distinct()
            .filter { it == source || DacFormatConverter.canResample(source, it) }
            .sortedWith(
                compareBy<Int> {
                    when {
                        it == source -> 0
                        family(it) == family(source) && it > source -> 1
                        family(it) == family(source) -> 2
                        it > source -> 3
                        else -> 4
                    }
                }.thenBy { if (it > source) it else -it },
            )
    }

    /** How many bits an output needs for [encoding], or null when it is not a PCM format this class reads. */
    fun sourceBits(encoding: Int): Int? = when (encoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        else -> null
    }

    fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    /**
     * Writes as many samples of [input] as fit into [output] as little-endian integers in containers of
     * [containerBits], of which the DAC plays the upper [validBits]. Both buffers move on by what was
     * written. It stops before the first sample that has more than [validBits] bits, and returns false
     * then; a sample of a lossy decoder is rounded to 24 bits instead.
     */
    fun convert(input: ByteBuffer, encoding: Int, channels: Int, containerBits: Int, validBits: Int, output: ByteBuffer): Boolean {
        val inFrame = bytesPerSample(encoding) * channels
        val outFrame = containerBits / 8 * channels
        val frames = minOf(input.remaining() / inFrame, output.remaining() / outFrame)
        input.order(byteOrder(encoding))
        output.order(ByteOrder.LITTLE_ENDIAN)
        val lost = if (validBits >= 32) 0 else (1 shl (32 - validBits)) - 1
        val narrower = validBits < (sourceBits(encoding) ?: 0)
        repeat(frames) {
            val inStart = input.position()
            val outStart = output.position()
            repeat(channels) {
                val sample = read(input, encoding, narrower)
                if (narrower && (sample == null || sample and lost != 0)) {
                    input.position(inStart)
                    output.position(outStart)
                    return false
                }
                putSample(output, sample ?: 0, containerBits)
            }
        }
        return true
    }

    /**
     * The next sample, moved to the upper end of 32 bits. With [exactOnly], null stands for a
     * floating-point sample that was not made from an integer.
     */
    private fun read(input: ByteBuffer, encoding: Int, exactOnly: Boolean): Int? = when (bytesPerSample(encoding)) {
        2 -> input.short.toInt() shl 16
        3 -> read24(input, isBigEndian(encoding)) shl 8
        else -> if (encoding == C.ENCODING_PCM_FLOAT) {
            val value = input.float
            val recovered = recover24(value)
            if (exactOnly && !isExact24(value, recovered)) null else recovered shl 8
        } else {
            input.int
        }
    }

    /** Writes a sample from the upper end of 32 bits into a little-endian container of [bits]. */
    fun putSample(output: ByteBuffer, sample: Int, bits: Int) {
        when (bits) {
            16 -> output.putShort((sample shr 16).toShort())
            24 -> {
                output.put((sample shr 8).toByte())
                output.put((sample shr 16).toByte())
                output.put((sample shr 24).toByte())
            }
            else -> output.putInt(sample)
        }
    }

    /** The next sample of [input], which must be in [byteOrder], between -1 and 1. */
    fun readNormalized(input: ByteBuffer, encoding: Int): Double = when (bytesPerSample(encoding)) {
        2 -> input.short / 32_768.0
        3 -> read24(input, isBigEndian(encoding)) / 8_388_608.0
        else -> if (encoding == C.ENCODING_PCM_FLOAT) {
            input.float.toDouble().takeUnless(Double::isNaN) ?: 0.0
        } else {
            input.int / 2_147_483_648.0
        }
    }

    fun byteOrder(encoding: Int): ByteOrder = if (isBigEndian(encoding)) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN

    /** The 24-bit integer a floating-point sample stands for. */
    fun recover24(value: Float): Int {
        if (value.isNaN()) return 0
        return round(value.toDouble() * 0x7FFFFFFF / 256.0).coerceIn(-8_388_608.0, 8_388_607.0).toInt()
    }

    /** Whether [value] is what one of the two known scalings makes of [sample]. */
    fun isExact24(value: Float, sample: Int): Boolean =
        value == sample / 8_388_608f || value == (MEDIA3_FLOAT_FACTOR * (sample shl 8)).toFloat()

    private fun isBigEndian(encoding: Int): Boolean =
        encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN ||
            encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN ||
            encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN

    private fun read24(input: ByteBuffer, bigEndian: Boolean): Int {
        val a = input.get().toInt() and 255
        val b = input.get().toInt() and 255
        val c = input.get().toInt()
        return if (bigEndian) (a shl 24 shr 8) or (b shl 8) or (c and 255) else (c shl 16) or (b shl 8) or a
    }
}
