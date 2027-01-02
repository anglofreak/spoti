/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord's MixerTransport (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.music.spotui.audio.OtherSound
import java.nio.ByteBuffer

/**
 * The bit-perfect mixer of Android 14: Android opens the DAC in exactly the song's format, does not mix,
 * resample or change the volume, and mutes other sounds while the song plays.
 *
 * While sound is written, it is checked four times a second that the track still reaches this DAC with
 * these settings; another app or Android can change either at any time.
 */
@RequiresApi(34)
internal class MixerTransport private constructor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val mixer: AudioMixerAttributes,
    private val track: AudioTrack,
    override val sampleRate: Int,
    override val channelCount: Int,
    override val containerBits: Int,
) : DacTransport {
    override val driver = DacDriver.ANDROID_MIXER
    override val deviceName = deviceName(device)
    override val bufferFrames = track.bufferSizeInFrames.toLong()

    @Volatile
    private var failure: String? = null
    private var nextCheck = 0L

    // The head position of a track has 32 bits.
    private var lastHead = 0L
    private var wrapped = 0L
    private var written = 0L

    /** Nothing follows what was written. */
    private var ending = false

    // A stopped track counts from 0 again while it plays its rest, so the time tells how far it is.
    private var stoppedAt = 0L
    private var playedAtStop = 0L

    private val routing = AudioRouting.OnRoutingChangedListener {
        if (track.routedDevice?.id != device.id) failure = "output changed"
    }
    private val mixerListener = AudioManager.OnPreferredMixerAttributesChangedListener { attributes, changed, value ->
        if (attributes.usage == AudioAttributes.USAGE_MEDIA && changed.id == device.id && value != mixer) failure = "mixer changed"
    }

    init {
        track.addOnRoutingChangedListener(routing, Handler(Looper.getMainLooper()))
        manager.addOnPreferredMixerAttributesChangedListener(Runnable::run, mixerListener)
    }

    override fun write(buffer: ByteBuffer) {
        check()
        val taken = track.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        if (taken < 0) throw DacException("write failed: $taken")
        written += taken / (channelCount * containerBits / 8)
    }

    override fun play() {
        failure?.let { throw DacException(it) }
        track.play()
        nextCheck = SystemClock.elapsedRealtime() + CHECK_MS
        if (ending) stop()
    }

    override fun pause() {
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
    }

    override fun flush() {
        pause()
        track.flush()
        lastHead = 0L
        wrapped = 0L
        written = 0L
        ending = false
        stoppedAt = 0L
    }

    /**
     * An [AudioTrack] keeps back the end of the sound until its buffer is full enough, unless it is told
     * that nothing follows.
     */
    override fun stop() {
        ending = true
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return
        playedAtStop = playedFrames()
        stoppedAt = SystemClock.elapsedRealtime()
        track.stop()
    }

    override fun playedFrames(): Long {
        if (stoppedAt != 0L) return minOf(written, playedAtStop + (SystemClock.elapsedRealtime() - stoppedAt) * sampleRate / 1000)
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        if (head < lastHead) wrapped += 1L shl 32
        lastHead = head
        return wrapped + head
    }

    override fun release() {
        runCatching { track.removeOnRoutingChangedListener(routing) }
        runCatching { manager.removeOnPreferredMixerAttributesChangedListener(mixerListener) }
        runCatching { track.release() }
        runCatching { manager.clearPreferredMixerAttributes(ATTRIBUTES, device) }
    }

    private fun check() {
        failure?.let { throw DacException(it) }
        val now = SystemClock.elapsedRealtime()
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING || now < nextCheck) return
        nextCheck = now + CHECK_MS
        val routed = track.routedDevice
        // Android names the output a moment after the first sound arrived.
        if ((routed != null && routed.id != device.id) || manager.getPreferredMixerAttributes(ATTRIBUTES, device) != mixer) {
            failure = "output changed"
            throw DacException(failure!!)
        }
    }

    companion object {
        private const val CHECK_MS = 250L

        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        /** The bit-perfect formats Android offers for [device]; which these are depends on the phone. */
        fun offered(manager: AudioManager, device: AudioDeviceInfo): List<AudioMixerAttributes> =
            runCatching { manager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList()).filter {
                it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && bits(it.format.encoding) > 0
            }

        /** The one of [offered] for a song: at its own rate and size, or with [convert] the best there is. */
        fun choose(offered: List<AudioMixerAttributes>, rate: Int, channels: Int, sourceBits: Int, convert: Boolean): AudioMixerAttributes? {
            val fitting = offered.filter { it.format.channelMask == channelMask(channels) }
            val best = if (convert) DacPcm.rankRates(rate, fitting.map { it.format.sampleRate }).firstOrNull() else rate
            val atRate = fitting.filter { it.format.sampleRate == best }
            val sizes = atRate.map { bits(it.format.encoding) }
            val size = (if (convert) DacPcm.dacBits(sourceBits, sizes) else DacPcm.outputBits(sourceBits, sizes)) ?: return null
            return atRate.first { bits(it.format.encoding) == size }
        }

        fun open(manager: AudioManager, device: AudioDeviceInfo, mixer: AudioMixerAttributes, channels: Int): MixerTransport {
            if (!runCatching { manager.setPreferredMixerAttributes(ATTRIBUTES, device, mixer) }.getOrDefault(false)) {
                throw DacException("mixer refused")
            }
            var track: AudioTrack? = null
            try {
                val rate = mixer.format.sampleRate
                val bits = bits(mixer.format.encoding)
                val least = AudioTrack.getMinBufferSize(rate, channelMask(channels), mixer.format.encoding)
                if (least <= 0) throw DacException("format refused")
                track = AudioTrack.Builder()
                    .setAudioAttributes(ATTRIBUTES)
                    .setAudioFormat(mixer.format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(least * 2, rate / 5 * channels * bits / 8))
                    .build()
                if (track.state != AudioTrack.STATE_INITIALIZED || !track.setPreferredDevice(device) || track.sampleRate != rate) {
                    throw DacException("track refused")
                }
                OtherSound.own(track)
                return MixerTransport(manager, device, mixer, track, rate, channels, bits)
            } catch (error: Exception) {
                runCatching { track?.release() }
                runCatching { manager.clearPreferredMixerAttributes(ATTRIBUTES, device) }
                throw error as? DacException ?: DacException("track refused", error)
            }
        }

        private fun channelMask(channels: Int): Int =
            if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO

        /** The sample size of an integer format, or 0 for any other. */
        private fun bits(encoding: Int): Int = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 16
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            AudioFormat.ENCODING_PCM_32BIT -> 32
            else -> 0
        }
    }
}
