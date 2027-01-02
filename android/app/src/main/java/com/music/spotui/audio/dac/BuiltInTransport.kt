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
 * Adapted from BitChord's ExclusiveTransport (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.nio.ByteBuffer

/** The native part of [BuiltInTransport] (`cpp/dac/built_in_output.c`). */
internal object BuiltInNative {
    init {
        System.loadLibrary("spotdac")
    }

    external fun open(rate: Int, channels: Int, bits: Int, device: Int): Long
    external fun bits(handle: Long): Int
    external fun capacity(handle: Long): Int
    external fun write(handle: Long, data: ByteBuffer, offset: Int, count: Int): Int
    external fun start(handle: Long)
    external fun pause(handle: Long)
    external fun flush(handle: Long)
    external fun frames(handle: Long): Long
    external fun close(handle: Long)
}

/**
 * The headphone output of a music player or phone with a DAC of its own, opened for this app alone at
 * the song's rate. The native part accepts the stream only when Android granted exactly that. Only a
 * wired output is used, so nothing of it ever reaches the speaker.
 */
internal class BuiltInTransport private constructor(
    private val manager: AudioManager,
    private var handle: Long,
    override val sampleRate: Int,
    override val channelCount: Int,
    override val deviceName: String,
    private val deviceId: Int,
) : DacTransport {
    override val driver = DacDriver.BUILT_IN
    override val containerBits = BuiltInNative.bits(handle)
    override val bufferFrames = BuiltInNative.capacity(handle).toLong()

    @Volatile
    private var failure: String? = null

    /** The stream has no time while it is paused; the position must not go back meanwhile. */
    private var lastFrames = 0L

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.id == deviceId }) failure = "headphones disconnected"
        }
    }

    init {
        manager.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
    }

    override fun write(buffer: ByteBuffer) {
        val count = call { BuiltInNative.write(handle, buffer, buffer.position(), minOf(buffer.remaining(), MAX_WRITE)) }
        buffer.position(buffer.position() + count)
    }

    override fun play() = call { BuiltInNative.start(handle) }

    override fun pause() = call { BuiltInNative.pause(handle) }

    override fun flush() {
        call { BuiltInNative.flush(handle) }
        lastFrames = 0L
    }

    override fun stop() = Unit

    override fun playedFrames(): Long {
        if (handle == 0L || failure != null) return lastFrames
        lastFrames = maxOf(lastFrames, runCatching { BuiltInNative.frames(handle) }.getOrDefault(lastFrames))
        return lastFrames
    }

    override fun release() {
        runCatching { manager.unregisterAudioDeviceCallback(devices) }
        if (handle != 0L) BuiltInNative.close(handle)
        handle = 0L
    }

    private inline fun <T> call(block: () -> T): T {
        failure?.let { throw DacException(it) }
        return try {
            block()
        } catch (error: IllegalStateException) {
            failure = error.message ?: "output failed"
            throw DacException(failure!!, error)
        }
    }

    companion object {
        /** The native part takes no more at once. */
        private const val MAX_WRITE = 262_144

        /** Every attempt opens a stream, and a device without exclusive streams refuses them all. */
        private const val MAX_RATES = 3

        /** The wired output, or null when none is connected. */
        fun output(manager: AudioManager): AudioDeviceInfo? = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
        }

        fun open(manager: AudioManager, rate: Int, channels: Int, sourceBits: Int, convert: Boolean): BuiltInTransport {
            val wired = output(manager) ?: throw DacException("no wired output")
            val offered = wired.sampleRates.takeIf { it.isNotEmpty() }?.toList() ?: DacPcm.STANDARD_RATES
            val rates = if (convert) DacPcm.rankRates(rate, offered + rate).take(MAX_RATES) else listOf(rate)
            val sizes = if (convert) listOf(32, 24, 16).filter { it <= sourceBits } else listOf(sourceBits)
            var failure: Throwable? = null
            for (candidate in rates) for (bits in sizes) {
                try {
                    val handle = BuiltInNative.open(candidate, channels, bits, wired.id)
                    return BuiltInTransport(manager, handle, candidate, channels, deviceName(wired), wired.id)
                } catch (error: IllegalStateException) {
                    failure = error
                } catch (error: UnsatisfiedLinkError) {
                    throw DacException("not available", error)
                }
            }
            throw DacException("exclusive output refused", failure)
        }
    }
}

/** The name of [device] as its maker gives it. */
internal fun deviceName(device: AudioDeviceInfo): String = device.productName?.toString().orEmpty().trim()
