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
 * Adapted from BitChord's DacVolume (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import com.music.spotui.audio.dac.usb.UsbVolume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The volume of the DAC as one level from 0 to 1, for the volume keys, the system's volume panel and the
 * settings page.
 *
 * While the app drives a USB DAC itself, Android's media volume does not reach it, so this is the volume
 * then. [level] is null at any other time and for a DAC without a volume control.
 *
 * DACs reach down to -127 dB, where half of the way would be inaudible. The level therefore starts at
 * [FLOOR_DB], and only 0 is the DAC's own minimum. It moves at once and is corrected to the step the DAC
 * chose as soon as that was read back.
 */
object DacVolume {
    /** Presses of a volume key from silent to full. */
    const val STEPS = 25

    private const val FLOOR_DB = -80.0

    private val current = MutableStateFlow<Float?>(null)
    val level: StateFlow<Float?> = current

    private var limits: UsbVolume.Snapshot? = null

    /** Told by [DacOutput] what the DAC's volume is, or null when there is none to set. */
    @Synchronized
    internal fun onSnapshot(value: UsbVolume.Snapshot?) {
        limits = value?.takeIf { it.available }
        current.value = limits?.let(::fractionOf)
    }

    @JvmStatic
    @Synchronized
    fun set(fraction: Float) {
        val volume = limits ?: return
        val target = fraction.coerceIn(0f, 1f)
        current.value = target
        DacOutput.setHardwareVolume(dbOf(volume, target))
    }

    /** One press of a volume key, up (1) or down (-1). Returns false when there is no DAC volume. */
    @JvmStatic
    @Synchronized
    fun step(direction: Int): Boolean {
        val now = current.value ?: return false
        set((Math.round(now * STEPS) + direction).coerceIn(0, STEPS).toFloat() / STEPS)
        return true
    }

    internal fun fractionOf(volume: UsbVolume.Snapshot): Float {
        val floor = maxOf(volume.minDb, FLOOR_DB)
        if (volume.maxDb <= floor || volume.currentDb <= floor) return 0f
        return ((volume.currentDb - floor) / (volume.maxDb - floor)).toFloat().coerceIn(0f, 1f)
    }

    internal fun dbOf(volume: UsbVolume.Snapshot, fraction: Float): Double {
        if (fraction <= 0f) return volume.minDb
        val floor = maxOf(volume.minDb, FLOOR_DB)
        return floor + fraction * (volume.maxDb - floor)
    }
}
