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
package com.music.spotui.alarm

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * A tone that the app makes itself: three short beeps and a pause, again and again. It is heard where
 * the phone has no alarm sound that can be played, and quietly during a call.
 */
internal class AlarmTone {
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(ALARM_SOUND)
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(PERIOD * 2)
        .build()

    init {
        track.write(samples(), 0, PERIOD)
        track.setLoopPoints(0, PERIOD, -1)
        track.setVolume(0f)
        track.play()
    }

    fun volume(level: Float) {
        track.setVolume(level)
    }

    fun release() {
        runCatching { track.stop() }
        track.release()
    }

    companion object {
        private const val RATE = 22_050

        /** The samples of one round, which lasts 1.6 seconds. */
        private const val PERIOD = RATE * 8 / 5

        internal fun samples(): ShortArray {
            val beep = RATE / 8
            val edge = RATE / 200
            return ShortArray(PERIOD) { at ->
                val round = at / (beep * 2)
                val inside = at % (beep * 2)
                if (round >= 3 || inside >= beep) return@ShortArray 0
                val softness = (minOf(inside, beep - inside).toFloat() / edge).coerceAtMost(1f)
                val time = at.toDouble() / RATE
                val wave = 0.75 * sin(2 * PI * 880 * time) + 0.25 * sin(2 * PI * 1760 * time)
                (wave * softness * 0.8 * Short.MAX_VALUE).toInt().toShort()
            }
        }
    }
}

/** Sound of an alarm: it has a volume of its own on the phone, and "Do not disturb" lets it through. */
internal val ALARM_SOUND: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()
