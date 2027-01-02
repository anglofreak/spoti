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
package com.music.spotui.audio

import com.music.spotui.audio.dac.DacOutput
import com.music.spotui.audio.dac.DacVolume
import com.music.spotui.cast.SpeakerCast

/**
 * The volume of an output that the phone's own volume does not reach: a Cast speaker, or a DAC that the app
 * drives itself. While there is one, the volume keys and the system's volume panel change it.
 */
object OutputVolume {
    private const val CAST_STEPS = 20

    /** Whether the volume keys belong to such an output now. */
    val isActive: Boolean get() = SpeakerCast.active || DacVolume.level.value != null

    /** Steps from silent to full. */
    val steps: Int get() = if (SpeakerCast.active) CAST_STEPS else DacVolume.STEPS

    /** The volume from 0 to 1. */
    val level: Float get() = if (SpeakerCast.active) SpeakerCast.volume.value else DacVolume.level.value ?: 0f

    val step: Int get() = Math.round(level * steps)

    /** The name of the output, or null when there is none. */
    val name: String? get() = if (SpeakerCast.active) SpeakerCast.activeName.value else DacOutput.directDeviceName()

    fun setStep(value: Int) {
        val fraction = value.toFloat() / steps
        if (SpeakerCast.active) SpeakerCast.setVolume(fraction) else DacVolume.set(fraction)
    }

    /** One press of a volume key. Returns false when the phone's own volume has to change. */
    fun adjust(up: Boolean): Boolean = SpeakerCast.adjustVolume(up) || DacVolume.step(if (up) 1 else -1)
}
