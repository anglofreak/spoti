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
import android.media.AudioDeviceInfo
import android.os.Handler
import android.os.Looper
import com.music.spotui.audio.dac.DacMode
import com.music.spotui.audio.dac.DacOutput
import com.music.spotui.audio.dac.OutputSink
import com.music.spotui.device.DeviceChoices
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.pow

/**
 * Keeps the app's own level below the limit that the listener chose for the device in use. The phone's
 * volume stays as it is.
 *
 * The limit is a factor on the volume of every [OutputSink], which Android applies while it mixes. The
 * samples, the sound settings and the volumes that a blend or a pause sets are not touched, and the
 * limit counts at once, also for sound that waits in Android's buffer. A lower one is applied as soon as
 * its device appears, and a higher one gradually once Android has settled on the device.
 *
 * The same factor holds how loud the music is beside another app ([beside]).
 */
object DeviceLevel {
    private const val STEP_MS = 20L

    /** The largest step up, a decibel and a half: from the lowest limit to none in four fifths of a second. */
    private const val STEP = 1.1885022f

    /** Forty decibels down: below it a sound that fades to silence ends, and from here one comes back. */
    private const val FAINT = 0.01f

    private val sinks: MutableSet<OutputSink> = Collections.newSetFromMap(WeakHashMap())
    private val volumes: MutableSet<LimitedVolume> = Collections.newSetFromMap(WeakHashMap())
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var limit = 1f
    private var goal = 1f
    private val rise = Runnable { rise() }
    private var beside = 1f
    private var besideGoal = 1f
    private val fade = Runnable { fade() }

    /** The factor in use; 1 without a limit and without another app that is heard. */
    @Volatile
    @JvmStatic
    var now = 1f
        private set

    /** Has [sink] keep the limit from now on. */
    fun watch(sink: OutputSink) {
        synchronized(sinks) {
            sinks.add(sink)
            sink.limit(now)
        }
    }

    /** The device [key] of the kind [kind] is in use. Main thread. */
    @JvmStatic
    fun follow(context: Context, key: String, kind: Int) {
        goal = of(context, key, kind)
        main.removeCallbacks(rise)
        if (goal <= limit) use(goal) else rise()
    }

    /** One of [devices] has just connected, or the device [key] takes over: it is never louder than its limit. Main thread. */
    @JvmStatic
    fun expect(context: Context, key: String, kind: Int, devices: Array<out AudioDeviceInfo>) {
        if (DeviceChoices.devices(context).isEmpty()) return
        val connected = devices.filter { it.isSink }.mapNotNull { device ->
            SoundRoute.kind(device.type).takeIf { it >= 0 }?.let { SoundRoute.of(it, device.productName?.toString()) }
        }
        val lowest = minOf(of(context, key, kind), connected.minOfOrNull { of(context, it.key, it.kind) } ?: 1f)
        if (lowest >= limit) return
        main.removeCallbacks(rise)
        use(lowest)
    }

    /** Plays with [percent] while the listener moves the slider of the device in use. Main thread. */
    @JvmStatic
    fun preview(percent: Int) {
        main.removeCallbacks(rise)
        goal = factor(percent)
        use(goal)
    }

    private fun of(context: Context, key: String, kind: Int): Float =
        if (isFixed(kind)) 1f else factor(DeviceChoices.limit(context, key))

    /** Whether a device of the kind [kind] gets the songs unchanged and cannot be turned down by the app. */
    @JvmStatic
    fun isFixed(kind: Int): Boolean =
        DacOutput.needsDecodedAudio() && kind == if (DacOutput.mode() == DacMode.BUILT_IN) SoundRoute.WIRED else SoundRoute.USB

    /** The share of the full sound for a limit in [percent], as a volume slider has it: 50 is an eighth. 1 for 100, exactly. */
    internal fun factor(percent: Int): Float = if (percent >= DeviceChoices.NO_LIMIT) 1f else (percent / 100.0).pow(3).toFloat()

    private fun rise() {
        val next = limit * STEP
        use(if (next >= goal) goal else next)
        if (limit < goal) main.postDelayed(rise, STEP_MS)
    }

    /**
     * Has the music play with [share] of its sound while another app is heard, and with all of it again for 1:
     * gradually, or [atOnce] when nothing of it is heard yet. Main thread.
     */
    fun beside(share: Float, atOnce: Boolean = false) {
        besideGoal = share
        main.removeCallbacks(fade)
        if (!atOnce) return fade()
        beside = share
        apply(limit * beside)
    }

    private fun fade() {
        beside = when {
            beside > besideGoal -> (beside / STEP).takeIf { it > maxOf(besideGoal, FAINT) } ?: besideGoal
            else -> minOf(maxOf(beside, FAINT) * STEP, besideGoal)
        }
        apply(limit * beside)
        if (beside != besideGoal) main.postDelayed(fade, STEP_MS)
    }

    private fun use(factor: Float) {
        limit = factor
        apply(limit * beside)
    }

    private fun apply(factor: Float) {
        if (factor == now) return
        synchronized(sinks) {
            now = factor
            sinks.forEach { it.limit(factor) }
        }
        synchronized(volumes) { volumes.toList() }.forEach(LimitedVolume::give)
    }

    internal fun watch(volume: LimitedVolume) {
        synchronized(volumes) { volumes.add(volume) }
    }
}

/**
 * The volume of a player that does not play through an [OutputSink], such as that of a preview: [give] gets
 * [level] without what the device in use may not have, also when that changes while it plays. It counts for as
 * long as somebody holds it. Main thread.
 */
class LimitedVolume(private val set: (Float) -> Unit) {
    var level = 0f
        set(value) {
            field = value
            give()
        }

    init {
        DeviceLevel.watch(this)
    }

    internal fun give() = set(level * DeviceLevel.now)
}
