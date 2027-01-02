/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (playback/audio/bitperfect/usb/UsbDirectTransport.kt),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.music.spotui.audio.dac.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.util.Log
import com.music.spotui.audio.dac.DacDriver
import com.music.spotui.audio.dac.DacException
import com.music.spotui.audio.dac.DacProblem
import com.music.spotui.audio.dac.DacTransport
import java.nio.ByteBuffer

/** The native part of [UsbTransport] (`cpp/dac/usb_output.c`). */
internal object UsbNative {
    init {
        System.loadLibrary("spotdac")
    }

    /** [candidates] has the values of [encode] for each way to play, best first. */
    external fun open(fd: Int, candidates: IntArray): Long
    external fun chosen(handle: Long): Int
    external fun capacity(handle: Long): Int
    external fun write(handle: Long, data: ByteBuffer, offset: Int, count: Int): Int
    external fun setPlaying(handle: Long, playing: Boolean)
    external fun flush(handle: Long)
    external fun frames(handle: Long): Long
    external fun control(handle: Long, input: Boolean, request: Int, value: Int, index: Int, data: ByteArray): ByteArray
    external fun close(handle: Long)

    fun encode(plans: List<UsbDescriptors.Plan>): IntArray = plans.flatMap { plan ->
        val a = plan.alternate
        listOf(
            a.control, a.interface_, a.alternate, if (a.uac2) 1 else 0, a.clock,
            plan.data.address, plan.data.maxPacket, plan.data.interval, if (plan.data.rateControl) 1 else 0,
            plan.feedback?.address ?: -1, plan.feedback?.maxPacket ?: 0, plan.feedback?.interval ?: 0,
            plan.format.sampleRate, plan.format.channels, plan.format.subslot,
        )
    }.toIntArray()
}

/**
 * A USB DAC driven by the app itself. Android opens the device, and the native part sends the samples to
 * it, in place of Android's USB audio driver for as long as this is open.
 *
 * The volume is that of the DAC, not of the samples. Before the first sound it is lowered to at most
 * -40 dB; the level the listener chose earlier on this DAC follows, but never above the level the DAC had
 * itself. When this is closed, the DAC gets back the level it had. A DAC without a volume control plays
 * only when the listener allowed it.
 */
internal class UsbTransport private constructor(
    private val connection: UsbDeviceConnection,
    private var handle: Long,
    val device: UsbDevice,
    format: UsbDescriptors.OutputFormat,
    private val volumeControl: UsbVolume.Volume?,
) : DacTransport {
    override val driver = DacDriver.USB_DIRECT
    override val deviceName = device.productName.orEmpty().trim()
    override val sampleRate = format.sampleRate
    override val channelCount = format.channels
    override val containerBits = format.subslot * 8
    override val validBits = format.bits
    override val bufferFrames = UsbNative.capacity(handle).toLong()

    @Volatile
    private var failure: String? = null
    private var lastFrames = 0L

    val volume: UsbVolume.Snapshot? get() = volumeControl?.snapshot

    /** Held while the volume is read or set, so that the output is not closed meanwhile. */
    private val volumeLock = Any()

    /** Sets the volume of the DAC; called on a thread of its own. */
    fun setVolume(db: Double): UsbVolume.Snapshot = synchronized(volumeLock) {
        check(handle != 0L) { "closed" }
        checkNotNull(volumeControl) { "no volume control" }.set(control(handle), db)
    }

    /** The DAC was unplugged. */
    fun detached() {
        failure = "USB disconnected"
    }

    override fun write(buffer: ByteBuffer) {
        val count = call { UsbNative.write(handle, buffer, buffer.position(), buffer.remaining()) }
        buffer.position(buffer.position() + count)
    }

    override fun play() = call { UsbNative.setPlaying(handle, true) }

    override fun pause() = call { UsbNative.setPlaying(handle, false) }

    override fun flush() {
        call { UsbNative.flush(handle) }
        lastFrames = 0L
    }

    /** The native part goes on with silence, which it does not count. */
    override fun stop() = Unit

    override fun playedFrames(): Long {
        if (handle == 0L || failure != null) return lastFrames
        lastFrames = maxOf(lastFrames, runCatching { UsbNative.frames(handle) }.getOrDefault(lastFrames))
        return lastFrames
    }

    override fun release() {
        val open = synchronized(volumeLock) {
            if (handle == 0L) return
            if (failure == null) runCatching { volumeControl?.restore(control(handle)) }
            handle.also { handle = 0L }
        }
        // The native part ends every transfer and gives the DAC back before Android closes the device.
        UsbNative.close(open)
        runCatching { connection.close() }
    }

    private inline fun <T> call(block: () -> T): T {
        failure?.let { throw DacException(it) }
        return try {
            block()
        } catch (error: IllegalStateException) {
            failure = error.message ?: "USB output failed"
            throw DacException(failure!!, error)
        }
    }

    companion object {
        private const val TAG = "SpotishitDac"

        private fun control(handle: Long) = UsbControl { input, request, value, index, data ->
            val answer = UsbNative.control(handle, input, request, value, index, data)
            if (input) answer.copyInto(data)
        }

        /** Opens [device] in the first of [plans] it takes. Closes [connection] when that fails. */
        fun open(
            connection: UsbDeviceConnection,
            device: UsbDevice,
            plans: List<UsbDescriptors.Plan>,
            allowFixedVolume: Boolean,
            rememberedDb: Double?,
        ): UsbTransport {
            var handle = 0L
            try {
                handle = UsbNative.open(connection.fileDescriptor, UsbNative.encode(plans))
                val plan = plans[UsbNative.chosen(handle)]
                val volume = openVolume(connection.rawDescriptors, plan, control(handle))
                if (volume == null && !allowFixedVolume) throw DacException("no volume control", problem = DacProblem.VOLUME)
                if (volume != null && rememberedDb != null) restoreLevel(volume, control(handle), rememberedDb)
                return UsbTransport(connection, handle, device, plan.format, volume)
            } catch (error: Throwable) {
                if (handle != 0L) UsbNative.close(handle)
                runCatching { connection.close() }
                throw error as? DacException ?: DacException(error.message ?: "USB output refused", error)
            }
        }

        /** The volume of the DAC, already lowered for the start, or null when it has none that is safe to use. */
        private fun openVolume(raw: ByteArray?, plan: UsbDescriptors.Plan, control: UsbControl): UsbVolume.Volume? {
            val feature = UsbVolume.feature(raw ?: return null, plan.alternate.control, plan.alternate.terminal, plan.format.channels) ?: return null
            return runCatching { UsbVolume.Volume.open(control, feature) }.onFailure { Log.w(TAG, "DAC volume not usable: ${it.message}") }.getOrNull()
        }

        /**
         * Brings the DAC back to the level the listener chose. That level may lie below what the DAC offers
         * today, and never goes above the one the DAC had when it was opened.
         */
        private fun restoreLevel(volume: UsbVolume.Volume, control: UsbControl, db: Double) {
            val limits = volume.snapshot
            runCatching { volume.set(control, minOf(maxOf(db, limits.minDb), limits.restoreLimitDb)) }
                .onFailure { Log.w(TAG, "DAC volume not restored", it) }
        }

        /** Every way [device] could carry a song, best first; only unchanged without [convert]. */
        fun plans(device: UsbDescriptors.Device, rate: Int, channels: Int, bits: Int, convert: Boolean): List<UsbDescriptors.Plan> =
            UsbDescriptors.dacFormats(device, rate, channels, bits, convert)
                .mapNotNull { (alternate, format) -> UsbDescriptors.plan(alternate, format) }
                .take(MOST_PLANS)

        private const val MOST_PLANS = 32
    }
}
