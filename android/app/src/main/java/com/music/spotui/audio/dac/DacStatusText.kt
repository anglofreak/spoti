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
package com.music.spotui.audio.dac

import android.view.View
import com.music.spotui.stream.Lang
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What [DacOutput] does, in the words of the settings pages. */
object DacStatusText {
    /** The value of the row that opens the page: "Off", what plays, or the DAC that waits for a song. */
    @JvmStatic
    fun value(): String {
        val status = DacOutput.status.value
        return when {
            DacOutput.mode() == DacMode.OFF -> "Off"
            status.sampleRate > 0 -> Lang.name(format(status))
            DacOutput.ready.value && status.deviceName.isNotEmpty() -> Lang.name(status.deviceName)
            else -> "On"
        }
    }

    /** The DAC of the chosen mode, or what is missing. */
    @JvmStatic
    fun device(): String {
        val name = DacOutput.status.value.deviceName
        return when {
            name.isNotEmpty() -> Lang.name(name)
            DacOutput.mode() == DacMode.BUILT_IN -> "Built-in DAC"
            else -> "USB DAC"
        }
    }

    /** What the DAC gets now, or why it gets nothing. */
    @JvmStatic
    fun line(): String {
        val status = DacOutput.status.value
        val mode = DacOutput.mode()
        return when {
            status.sampleRate > 0 -> if (status.converted) Lang.format("{} · converted", format(status)) else Lang.name(format(status))
            status.problem != null -> problem(status.problem, mode, status.refusedRate)
            DacOutput.ready.value -> "Ready"
            mode == DacMode.BUILT_IN -> "Connect headphones to use it"
            else -> "Connect a USB DAC to use it"
        }
    }

    private fun problem(problem: DacProblem, mode: DacMode, rate: Int): String = when (problem) {
        DacProblem.PERMISSION -> "Spoti may not use this DAC yet"
        DacProblem.VOLUME -> "This DAC has no volume control"
        DacProblem.FORMAT -> Lang.format("Your DAC has no bit-perfect mode for {}", rate(rate))
        DacProblem.REFUSED -> when (mode) {
            DacMode.USB_DIRECT -> "The DAC did not respond"
            DacMode.BUILT_IN -> "No exclusive access on this device"
            else -> if (rate == 0) "No bit-perfect mode on this phone" else "Android refused the bit-perfect mixer"
        }
    }

    /** "44.1 kHz · 24-bit" */
    @JvmStatic
    fun format(status: DacOutput.Status): String = "${rate(status.sampleRate)} · ${status.bits}-bit"

    internal fun rate(hz: Int): String = String.format(Locale.ROOT, "%.1f", hz / 1000.0).removeSuffix(".0") + " kHz"

    /** Runs [update] on the main thread for every change of the output while [view] is in its window. */
    @JvmStatic
    fun follow(view: View, update: Runnable) {
        val follower = object : View.OnAttachStateChangeListener {
            private var following: Job? = null

            override fun onViewAttachedToWindow(v: View) {
                following?.cancel()
                following = CoroutineScope(Dispatchers.Main).launch {
                    combine(DacOutput.status, DacOutput.ready, DacVolume.level) { _, _, _ -> }.collect { update.run() }
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                following?.cancel()
                following = null
            }
        }
        view.addOnAttachStateChangeListener(follower)
        // A page adds its rows to a window that is already shown.
        if (view.isAttachedToWindow) follower.onViewAttachedToWindow(view)
    }
}
