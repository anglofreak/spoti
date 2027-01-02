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
package com.music.spotui.recognize

import com.music.spotui.wear.shared.RecognitionSignature
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/** Sound for tests in place of the microphone: [samples], and nothing after them. Without [pace] it comes as fast as it is read. */
internal class TestSound(private val samples: ShortArray, private val opens: Boolean = true, private val pace: Long = 0, private val withheld: Boolean = false) : SoundSource {
    val opened = AtomicInteger()
    val closed = AtomicInteger()

    @Volatile var read = 0
        private set

    /** Whether it is listened to now. */
    @Volatile var on = false
        private set

    override fun open(): Boolean {
        opened.incrementAndGet()
        on = opens
        return opens
    }

    override fun read(into: ShortArray): Int {
        check(on) { "read without an open microphone" }
        if (pace > 0) Thread.sleep(pace)
        val count = minOf(into.size, samples.size - read)
        samples.copyInto(into, 0, read, read + count)
        read += count
        return count
    }

    override fun isWithheld() = withheld

    override fun close() {
        if (on) closed.incrementAndGet()
        on = false
    }

    val seconds get() = read / RecognitionSignature.SAMPLE_RATE.toFloat()

    companion object {
        /** Short tones, one in every second, of which a fingerprint has peaks. */
        fun tones(seconds: Int = 20): ShortArray {
            val rate = RecognitionSignature.SAMPLE_RATE
            return ShortArray(rate * seconds) { i ->
                if (i % rate < rate * 120 / 1000) (sin(2 * PI * 1_000 * i / rate) * (9_000 + 1_500 * (i / rate % 3))).toInt().toShort() else 0
            }
        }

        fun silence(seconds: Int = 20) = ShortArray(RecognitionSignature.SAMPLE_RATE * seconds)
    }
}
