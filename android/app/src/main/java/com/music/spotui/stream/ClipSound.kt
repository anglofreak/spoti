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
package com.music.spotui.stream

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * What the listener hears a song with: the equalizer, the effects, the loudness, the speed and the pitch. It is applied
 * to a clip of the song that is written into a file, beside the player, which it does not change.
 */
@OptIn(UnstableApi::class)
internal class ClipSound private constructor(
    private val song: SongTag?,
    private val effect: SoundEffect,
    private val equalizer: SoundConfig?,
    /** How fast the song plays; 1 is as it was recorded. */
    val speed: Float,
    private val pitch: Float,
) {
    companion object {
        /** What [song] plays with now. Main thread. */
        fun of(context: Context, song: SongsModel?): ClipSound {
            val tag = SongTag.of(song)
            val track = SongTag.trackOf(tag)
            val list = PlayingSong.contextKey(SongPlayer.currentState())
            val speed = SpeedsAndEffects.speedFor(context, track, list)
            return ClipSound(tag, SpeedsAndEffects.fxFor(context, track, list), SoundFx.songConfig(context, track), speed[0], speed[1])
        }
    }

    /**
     * Begins a clip of stereo samples at [rate] Hz. Its first [lead] frames set the reverb and the levels going, as the
     * part of the song before the clip does in the player, and are left out of the result.
     */
    fun begin(rate: Int, lead: Int): Clip = Clip(rate, lead)

    inner class Clip(rate: Int, private var lead: Int) {
        // Neither ended nor reset: both would save what it measured of the song, as if all of it had been played.
        private val sound = SoundProcessor()
        private val sonic = SonicAudioProcessor()

        init {
            sound.configure(AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
            sound.flush(StreamMetadata.DEFAULT)
            sound.fx(effect)
            sound.config(equalizer)
            sonic.setSpeed(speed)
            sonic.setPitch(pitch)
            sonic.configure(AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
            sonic.flush(StreamMetadata.DEFAULT)
        }

        /** Adds [count] frames of both channels from [from] on, and hands [take] the finished ones as 16-bit pairs and their number. */
        fun add(left: FloatArray, right: FloatArray, from: Int, count: Int, take: (ShortArray, Int) -> Unit) {
            val input = ByteBuffer.allocate(count * 8).order(ByteOrder.nativeOrder())
            for (i in from until from + count) input.putFloat(left[i]).putFloat(right[i])
            input.flip()
            song?.let(sound::tag)
            sound.queueInput(input)
            val heard = sound.output.order(ByteOrder.nativeOrder()).asFloatBuffer()
            val skipped = minOf(lead, heard.remaining() / 2)
            lead -= skipped
            heard.position(skipped * 2)
            val pcm = ShortArray(heard.remaining()) { (heard.get() * 32_768f).roundToInt().coerceIn(-32_768, 32_767).toShort() }
            if (!sonic.isActive) return take(pcm, pcm.size / 2)
            val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.nativeOrder())
            bytes.asShortBuffer().put(pcm)
            sonic.queueInput(bytes)
            stretched(take)
        }

        /** Hands [take] what the change of speed still holds. */
        fun end(take: (ShortArray, Int) -> Unit) {
            if (!sonic.isActive) return
            sonic.queueEndOfStream()
            stretched(take)
        }

        private fun stretched(take: (ShortArray, Int) -> Unit) {
            while (true) {
                val out = sonic.output.order(ByteOrder.nativeOrder()).asShortBuffer()
                if (!out.hasRemaining()) return
                val pcm = ShortArray(out.remaining()).also(out::get)
                take(pcm, pcm.size / 2)
            }
        }
    }
}
