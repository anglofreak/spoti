/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (playback/audio/bitperfect/usb/UsbDescriptors.kt),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.music.spotui.audio.dac.usb

import com.music.spotui.audio.dac.DacPcm

/**
 * Reads the USB Audio Class descriptors of a DAC and chooses what can carry a song at its own rate
 * and sample size: the alternate setting, the endpoint and the clock.
 *
 * Only plain PCM output of class 1 and 2 with one or two channels is accepted. An ambiguous clock,
 * implicit feedback and several configurations are refused rather than guessed, because a wrong guess
 * is a DAC that plays at the wrong rate. The descriptors come from the device, so every length is
 * checked.
 */
internal object UsbDescriptors {

    class MalformedDescriptorException(message: String) : Exception(message)

    data class Endpoint(
        val address: Int = 0,
        val attributes: Int = 0,
        val maxPacket: Int = 0,
        val interval: Int = 0,
        val syncAddress: Int = 0,
        val rateControl: Boolean = false,
    )

    data class Alternate(
        val control: Int = 0,
        val interface_: Int = 0,
        val alternate: Int = 0,
        val uac2: Boolean = false,
        val terminal: Int = 0,
        val clock: Int = 0,
        val channels: Int = 0,
        val bits: Int = 0,
        val subslot: Int = 0,
        val pcm: Boolean = false,
        val rates: List<Pair<Int, Int>> = emptyList(),
        val endpoints: List<Endpoint> = emptyList(),
    )

    data class Device(
        val vendor: Int = 0,
        val product: Int = 0,
        val revision: Int = 0,
        val alternates: List<Alternate> = emptyList(),
    )

    /** What goes over the cable: the rate, the bits the DAC plays and the bytes of one sample. */
    data class OutputFormat(
        val sampleRate: Int,
        val channels: Int,
        val bits: Int,
        val subslot: Int,
    )

    /** One way to play: which setting and clock to select and which endpoints to use. */
    data class Plan(val alternate: Alternate, val format: OutputFormat, val data: Endpoint, val feedback: Endpoint?)

    private fun u16le(b: ByteArray, at: Int) = (b[at].toInt() and 255) or ((b[at + 1].toInt() and 255) shl 8)
    private fun u24le(b: ByteArray, at: Int) = u16le(b, at) or ((b[at + 2].toInt() and 255) shl 16)
    private fun u32le(b: ByteArray, at: Int) = u16le(b, at) or (u16le(b, at + 2) shl 16)

    fun parse(bytes: ByteArray): Device {
        var vendor = 0
        var product = 0
        var revision = 0
        val alternates = mutableListOf<Alternate>()
        var current: Alternate? = null
        var control = 0
        var isControl = false
        val clocks = HashMap<Pair<Int, Int>, Int>()
        var offset = 0
        var configurations = 0
        while (offset < bytes.size) {
            val length = bytes[offset].toInt() and 255
            if (length < 2 || offset + length > bytes.size) throw MalformedDescriptorException("malformed USB descriptor")
            val d = bytes.copyOfRange(offset, offset + length)
            offset += length
            fun u(i: Int) = d[i].toInt() and 255
            when (u(1)) {
                2 -> {
                    configurations++
                    if (configurations > 1) {
                        throw MalformedDescriptorException("Multiple USB configurations are not supported")
                    }
                }
                1 -> if (length >= 18) {
                    vendor = u16le(d, 8)
                    product = u16le(d, 10)
                    revision = u16le(d, 12)
                }
                4 -> if (length >= 9) {
                    current?.let(alternates::add)
                    current = null
                    isControl = u(5) == 1 && u(6) == 1 && u(7) == 0x20
                    if (u(5) == 1 && u(6) == 1) control = u(2)
                    if (u(5) == 1 && u(6) == 2 && u(3) > 0 && (u(7) == 0 || u(7) == 0x20)) {
                        current = Alternate(control = control, interface_ = u(2), alternate = u(3), uac2 = u(7) == 0x20)
                    }
                }
                0x24 -> if (isControl && length >= 9 && u(2) == 2) {
                    // UAC2 input terminal: which clock source drives it.
                    clocks[control to u(3)] = u(7)
                } else {
                    current = current?.let { a -> classSpecific(a, d, length) }
                }
                5 -> if (length >= 7) {
                    current = current?.let { a ->
                        val packet = u16le(d, 4)
                        a.copy(
                            endpoints = a.endpoints + Endpoint(
                                address = u(2),
                                attributes = u(3),
                                maxPacket = (packet and 0x7ff) * (1 + ((packet shr 11) and 3)),
                                interval = u(6),
                                syncAddress = if (length > 8) u(8) else 0,
                            ),
                        )
                    }
                }
                0x25 -> if (length >= 4 && u(2) == 1) {
                    current = current?.let { a ->
                        val last = a.endpoints.lastOrNull()
                        if (a.uac2 || last == null) {
                            a
                        } else {
                            a.copy(endpoints = a.endpoints.dropLast(1) + last.copy(rateControl = u(3) and 1 != 0))
                        }
                    }
                }
            }
        }
        current?.let(alternates::add)
        return Device(
            vendor = vendor,
            product = product,
            revision = revision,
            alternates = alternates.map { it.copy(clock = clocks[it.control to it.terminal] ?: 0) },
        )
    }

    /** AS_GENERAL and FORMAT_TYPE, the two class-specific descriptors that describe a stream. */
    private fun classSpecific(a: Alternate, d: ByteArray, length: Int): Alternate {
        fun u(i: Int) = d[i].toInt() and 255
        var result = a
        if (length >= 7 && u(2) == 1) {
            result = result.copy(terminal = u(3))
            if (result.uac2 && length >= 16 && u(5) == 1) {
                result = result.copy(pcm = u32le(d, 6) and 1 != 0, channels = u(10))
            } else if (!result.uac2) {
                result = result.copy(pcm = u16le(d, 5) == 1)
            }
        }
        if (length >= 6 && u(2) == 2 && u(3) == 1) {
            if (result.uac2) {
                result = result.copy(subslot = u(4), bits = u(5))
            } else if (length >= 8) {
                val count = u(7)
                val rates = if (count == 0 && length >= 14) {
                    listOf(u24le(d, 8) to u24le(d, 11))
                } else if (length >= 8 + count * 3) {
                    (0 until count).map { val rate = u24le(d, 8 + it * 3); rate to rate }
                } else {
                    emptyList()
                }
                result = result.copy(channels = u(4), subslot = u(5), bits = u(6), rates = result.rates + rates)
            }
        }
        return result
    }

    /** The settings of [device] that carry [rate], [channels] and at least [bits] unchanged, the smallest samples first. */
    fun formats(device: Device, rate: Int, channels: Int, bits: Int): List<Pair<Alternate, OutputFormat>> =
        device.alternates.filter { a ->
            a.pcm && a.channels == channels && channels in 1..2 && a.subslot in 2..4 &&
                a.bits >= bits && a.bits <= a.subslot * 8 && (!a.uac2 || a.clock != 0) &&
                (a.uac2 || a.rates.any { (min, max) -> rate in min..max })
        }.map { it to OutputFormat(rate, channels, it.bits, it.subslot) }.sortedBy { it.second.subslot }

    /**
     * Everything this DAC might carry a song on, best first. Without [convert], only the song's own rate
     * at sample sizes that hold it. With it: its own rate first, then the others in the order of
     * [DacPcm.rankRates], and for each rate the sample sizes that hold the source before the largest of
     * those that do not. Class 2 DACs list no rates here, so all of them are candidates, and the native
     * part finds out which the DAC's clock takes.
     */
    fun dacFormats(device: Device, rate: Int, channels: Int, sourceBits: Int, convert: Boolean): List<Pair<Alternate, OutputFormat>> =
        if (!convert) {
            formats(device, rate, channels, sourceBits)
        } else {
            DacPcm.rankRates(rate, DacPcm.STANDARD_RATES + rate).flatMap { candidate ->
                val (whole, narrower) = formats(device, candidate, channels, 16).partition { (alternate, _) -> alternate.bits >= sourceBits }
                whole + narrower.sortedByDescending { (alternate, _) -> alternate.bits }
            }
        }

    /**
     * The endpoints for [format], or null when they do not fit: an isochronous output, a feedback endpoint
     * when the output runs on the DAC's own clock, and with class 1 a rate that is fixed or can be set.
     * The native part checks the bandwidth, which depends on the speed of the connection.
     */
    fun plan(alternate: Alternate, format: OutputFormat): Plan? {
        val data = alternate.endpoints.firstOrNull {
            it.address and 0x80 == 0 && it.attributes and 3 == 1 && it.attributes and 0x30 == 0
        } ?: return null
        if (data.interval !in 1..4 || data.maxPacket == 0 || data.maxPacket > 3072) return null
        val feedback = alternate.endpoints.firstOrNull {
            it.address and 0x80 != 0 && it.attributes and 3 == 1 &&
                (it.address == data.syncAddress || it.attributes and 0x30 == 0x10)
        }
        // The DAC then expects the rate to follow its recording side, which is not supported.
        if ((data.attributes shr 2) and 3 == 1 && feedback == null) return null
        if (feedback != null && feedback.maxPacket !in 3..64) return null
        if (!alternate.uac2 && !data.rateControl && alternate.rates != listOf(format.sampleRate to format.sampleRate)) {
            return null
        }
        return Plan(alternate, format, data, feedback)
    }
}
