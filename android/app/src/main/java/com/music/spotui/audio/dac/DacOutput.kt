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
 * Adapted from BitChord's BitPerfectOutput (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.content.Context
import android.content.SharedPreferences
import android.hardware.usb.UsbDevice
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.audio.dac.usb.UsbDacs
import com.music.spotui.audio.dac.usb.UsbTransport
import com.music.spotui.di.SongPlayer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How songs reach a DAC without being changed on the way; chosen on the page "Bit-perfect". */
enum class DacMode(internal val id: String, private val firstSdk: Int) {
    /** Through Android's mixer, as every other sound. */
    OFF("off", 0),

    /** The app drives the USB DAC itself. */
    USB_DIRECT("usb", 0),

    /** The headphone output of a device with a DAC of its own, for this app alone. */
    BUILT_IN("built_in", 27),

    /** The bit-perfect mixer of Android 14. */
    USB_ANDROID("usb_android", 34),
    ;

    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= firstSdk
}

/** A player that plays through [DacOutput]. */
interface DacOwner {
    /** When this player last started to be heard, as a number that only grows; the DAC belongs to the latest. */
    val demand: Long

    /** Another player wants the DAC. Called on any thread. */
    fun yieldDac()
}

/** What a [DacSink] asks of [DacOutput]. */
interface DacOutputs {
    /** Whether a song in this format would go to the DAC. */
    fun accepts(rate: Int, channels: Int, bits: Int): Boolean

    /**
     * The output for [owner], or null while another player still has it. Throws [DacException] when the DAC
     * refuses, after which [accepts] says no to this format for a while.
     */
    fun acquire(owner: DacOwner, rate: Int, channels: Int, bits: Int): DacTransport?

    /** Whether the output [owner] has is still what [acquire] would give. */
    fun isCurrent(owner: DacOwner, rate: Int, channels: Int, bits: Int): Boolean

    /** [owner] needs the output no longer. It stays open for a moment, unless it [failed]. */
    fun release(owner: DacOwner, failed: Boolean)

    /** Says what the output [owner] has plays, for the settings page. */
    fun playing(owner: DacOwner, sourceRate: Int, converted: Boolean)

    /** Says that a song of [rate] Hz plays through Android, because the DAC does not take it. */
    fun passedOver(rate: Int)

    /** Counts the moments at which a playing song may have to change its output. */
    fun changes(): Int

    /** A number for [DacOwner.demand]. */
    fun nextDemand(): Long

    /**
     * Whether a song that does not go to the DAC has to wait before it plays through Android: until the
     * output is closed, and after the app's own USB driver until Android has the DAC again. Until then
     * the song would play on the speaker. A player that was heard after [demand] keeps the DAC.
     */
    fun ordinaryOutputWaits(demand: Long): Boolean
}

/**
 * The one output to a DAC that Android's mixer does not touch.
 *
 * The next song is prepared in a second player, but a DAC has room for one stream. The player that
 * started to be heard last gets it, and the one before gives it back. The output then stays open for
 * some seconds, so that the next song in the same format goes on without the DAC noticing.
 */
object DacOutput : DacOutputs {
    private const val TAG = "SpotishitDac"
    private const val PREFS = "spotishit_sound"
    private const val MODE = "bit_perfect_mode"
    private const val FIXED_VOLUME = "dac_fixed_volume"
    private const val CONVERT = "dac_convert"

    /** The switch of releases up to 2.3.0, which stood for [DacMode.USB_ANDROID]. */
    private const val OLD_SWITCH = "bit_perfect_usb"

    /** How long an output without a player stays open. */
    private const val PARKED_MS = 5_000L

    /** How long Android may need to take a DAC back. */
    private const val HANDBACK_MS = 3_000L

    /** What the output does, for the settings page. */
    data class Status(
        val deviceName: String = "",
        /** The format the DAC gets now, or 0 while nothing plays there. */
        val sampleRate: Int = 0,
        val bits: Int = 0,
        /** The DAC does not take the song as it is, so it is converted. */
        val converted: Boolean = false,
        /** Why the last song did not go there. */
        val problem: DacProblem? = null,
        /** The sample rate of the song that did not fit. */
        val refusedRate: Int = 0,
    )

    private val currentStatus = MutableStateFlow(Status())
    val status: StateFlow<Status> = currentStatus

    private val readiness = MutableStateFlow(false)

    /** Whether a mode is on and its DAC is connected and usable, so that songs go there. */
    val ready: StateFlow<Boolean> = readiness

    /** The DAC of the chosen mode. */
    private class Found(
        val name: String,
        val usb: UsbDevice? = null,
        val output: AudioDeviceInfo? = null,
        val mixers: List<AudioMixerAttributes> = emptyList(),
        val problem: DacProblem? = null,
    ) {
        val key: String get() = "${usb?.deviceId}/${output?.id}/${mixers.size}/$problem"
    }

    /** A format on a DAC; an open output is used again for the same one. */
    private data class Request(
        val mode: DacMode, val device: String, val rate: Int, val channels: Int, val bits: Int, val convert: Boolean, val fixedVolume: Boolean,
    )

    @Volatile
    private var app: Context? = null

    @Volatile
    private var chosen = DacMode.OFF

    @Volatile
    private var convert = false

    @Volatile
    private var fixedVolume = false

    @Volatile
    private var found: Found? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val failures = FailedOpens()
    private val demands = AtomicLong()
    private val changeCount = AtomicInteger()

    // The output that is open, and whose it is.
    private var owner: DacOwner? = null
    private var transport: DacTransport? = null
    private var request: Request? = null
    private var parkedAt = 0L

    /** The same output for threads that must not wait for it to be opened. */
    @Volatile
    private var usb: UsbTransport? = null

    /** When the USB driver let go of the DAC, until Android has it again. */
    private var handedBackAt = 0L

    /** Whether Android played through the DAC before the USB driver took it. */
    private var wasWithAndroid = false

    /** Whether any of the above can keep a player's ordinary output waiting. */
    @Volatile
    private var involved = false

    // ---- The settings ----

    @JvmStatic
    fun mode(): DacMode = chosen

    @JvmStatic
    fun convertsForDac(): Boolean = convert

    @JvmStatic
    fun allowsFixedVolume(): Boolean = fixedVolume

    @JvmStatic
    fun setMode(context: Context, mode: DacMode) {
        prefs(context).edit().putString(MODE, mode.id).remove(OLD_SWITCH).apply()
        init(context)
        if (mode == DacMode.USB_DIRECT) UsbDacs.askPermission(context, again = true)
    }

    @JvmStatic
    fun setConvert(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(CONVERT, on).apply()
        init(context)
    }

    @JvmStatic
    fun setFixedVolume(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(FIXED_VOLUME, on).apply()
        init(context)
    }

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun savedMode(prefs: SharedPreferences): DacMode {
        val id = prefs.getString(MODE, null) ?: return if (prefs.getBoolean(OLD_SWITCH, false)) DacMode.USB_ANDROID else DacMode.OFF
        return DacMode.entries.firstOrNull { it.id == id && it.isSupported } ?: DacMode.OFF
    }

    /**
     * Reads the settings, and with a mode on follows the connected devices. Called when the app starts and
     * after every change of a setting, on the main thread.
     */
    @JvmStatic
    fun init(context: Context) {
        val prefs = prefs(context)
        chosen = savedMode(prefs)
        convert = prefs.getBoolean(CONVERT, false)
        fixedVolume = prefs.getBoolean(FIXED_VOLUME, false)
        if (app == null) {
            if (chosen == DacMode.OFF) return
            val application = context.applicationContext
            app = application
            application.getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = lookAgain()
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = lookAgain()
            }, main)
            UsbDacs.follow(application, ::lookAgain, ::onDetached)
        }
        failures.clear()
        changeCount.incrementAndGet()
        lookAgain()
    }

    // ---- The device ----

    /** Finds the DAC of the chosen mode again, after a device came or went. Main thread. */
    private fun lookAgain() {
        val context = app ?: return
        if (chosen == DacMode.USB_DIRECT) UsbDacs.askPermission(context, again = false)
        val before = found
        val now = runCatching { find(context) }.onFailure { Log.w(TAG, "no DAC found", it) }.getOrNull()
        found = now
        if (now?.key != before?.key) {
            failures.clear()
            changeCount.incrementAndGet()
            currentStatus.value = Status(deviceName = now?.name.orEmpty(), problem = now?.problem)
        }
        val usable = now != null && now.problem == null
        if (readiness.value != usable) {
            readiness.value = usable
            if (usable) com.music.spotui.audio.PauseFade.finish()
            // A DAC that gets the songs unchanged has no volume limit.
            com.music.spotui.stream.SoundFx.applyExternal(context)
            // Sound that Android's decoder plays by itself never reaches this output.
            SongPlayer.refreshAudioOffload()
        }
        if (involved) volumeThread.execute(::endOutdated)
    }

    /** Has a player give back an output that a change of the settings or devices made outdated. */
    @Synchronized
    private fun endOutdated() {
        val now = request ?: return
        if (now == requestFor(now.rate, now.channels, now.bits)) return
        owner?.yieldDac() ?: close()
    }

    private fun find(context: Context): Found? {
        val audio = context.getSystemService(AudioManager::class.java) ?: return null
        return when (chosen) {
            DacMode.OFF -> null
            DacMode.USB_DIRECT -> UsbDacs.connected(context)?.let {
                Found(it.productName.orEmpty().trim(), usb = it, problem = if (UsbDacs.isAllowed(context, it)) null else DacProblem.PERMISSION)
            }
            DacMode.BUILT_IN -> BuiltInTransport.output(audio)?.let { Found(deviceName(it), output = it) }
            DacMode.USB_ANDROID -> {
                if (Build.VERSION.SDK_INT < 34) return null
                val device = usbOutput(audio) ?: return null
                val mixers = MixerTransport.offered(audio, device)
                Found(deviceName(device), output = device, mixers = mixers, problem = if (mixers.isEmpty()) DacProblem.REFUSED else null)
            }
        }
    }

    private fun usbOutput(audio: AudioManager): AudioDeviceInfo? = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    /** The DAC that plays was unplugged. The song pauses, as it does with headphones, instead of going on on the speaker. */
    private fun onDetached(id: Int) {
        val open = usb?.takeIf { it.device.deviceId == id } ?: return
        val playing = synchronized(this) { owner != null }
        open.detached()
        if (playing) SongPlayer.pause()
    }

    // ---- What the players ask ----

    override fun changes(): Int = changeCount.get()

    override fun nextDemand(): Long = demands.incrementAndGet()

    /** True while songs go to the DAC, so they have to be decoded by the app and must not be blended. */
    @JvmStatic
    fun needsDecodedAudio(): Boolean = readiness.value

    private fun requestFor(rate: Int, channels: Int, bits: Int): Request? {
        val device = found?.takeIf { it.problem == null } ?: return null
        return Request(chosen, device.key, rate, channels, bits, convert, fixedVolume)
    }

    override fun accepts(rate: Int, channels: Int, bits: Int): Boolean {
        val context = app ?: return false
        val device = found ?: return false
        val wanted = requestFor(rate, channels, bits) ?: return false
        if (failures.contains(wanted)) return false
        val fits = when (chosen) {
            DacMode.OFF -> false
            DacMode.USB_DIRECT -> UsbDacs.plans(context, device.usb ?: return false, rate, channels, bits, convert).isNotEmpty()
            // Only an attempt tells whether Android grants a stream of its own.
            DacMode.BUILT_IN -> true
            DacMode.USB_ANDROID -> Build.VERSION.SDK_INT >= 34 && MixerTransport.choose(device.mixers, rate, channels, bits, convert) != null
        }
        return fits
    }

    @Synchronized
    override fun acquire(owner: DacOwner, rate: Int, channels: Int, bits: Int): DacTransport? {
        this.owner?.let { current ->
            if (current === owner) return transport
            if (owner.demand > current.demand) current.yieldDac()
            return null
        }
        val wanted = requestFor(rate, channels, bits) ?: throw DacException("no DAC")
        if (transport != null && request != wanted) close()
        try {
            val open = transport ?: open(wanted)
            this.owner = owner
            transport = open
            request = wanted
            usb = open as? UsbTransport
            involved = true
            DacVolume.onSnapshot(usb?.volume)
            return open
        } catch (error: Exception) {
            Log.i(TAG, "$rate Hz, $channels ch, $bits bit: ${error.message}")
            failures.mark(wanted)
            if (wanted.mode == DacMode.USB_DIRECT) {
                // Android's driver may have lost the DAC for a moment.
                handedBackAt = SystemClock.elapsedRealtime()
                involved = true
            }
            val refusal = error as? DacException ?: DacException("refused", error)
            currentStatus.value = Status(found?.name.orEmpty(), problem = refusal.problem, refusedRate = rate)
            throw refusal
        }
    }

    private fun open(wanted: Request): DacTransport {
        val context = app ?: throw DacException("off")
        val device = found ?: throw DacException("no DAC")
        val audio = context.getSystemService(AudioManager::class.java) ?: throw DacException("no audio service")
        val (_, _, rate, channels, bits) = wanted
        val began = SystemClock.elapsedRealtime()
        val opened = when (wanted.mode) {
            DacMode.OFF -> throw DacException("off")
            DacMode.USB_DIRECT -> {
                val dac = device.usb ?: throw DacException("no DAC")
                val plans = UsbDacs.plans(context, dac, rate, channels, bits, wanted.convert)
                if (plans.isEmpty()) throw DacException("format", problem = DacProblem.FORMAT)
                wasWithAndroid = usbOutput(audio) != null || lookForHandback()
                UsbDacs.open(context, dac, plans, wanted.fixedVolume)
            }
            DacMode.BUILT_IN -> BuiltInTransport.open(audio, rate, channels, bits, wanted.convert)
            DacMode.USB_ANDROID -> {
                if (Build.VERSION.SDK_INT < 34) throw DacException("Android version")
                val output = device.output ?: throw DacException("no DAC")
                val mixer = MixerTransport.choose(device.mixers, rate, channels, bits, wanted.convert)
                    ?: throw DacException("format", problem = DacProblem.FORMAT)
                MixerTransport.open(audio, output, mixer, channels)
            }
        }
        Log.i(
            TAG,
            "${opened.driver} on ${opened.deviceName}: ${opened.sampleRate} Hz, ${opened.validBits} of ${opened.containerBits} bit " +
                "for $rate Hz, $bits bit, opened in ${SystemClock.elapsedRealtime() - began} ms",
        )
        return opened
    }

    @Synchronized
    override fun isCurrent(owner: DacOwner, rate: Int, channels: Int, bits: Int): Boolean =
        this.owner !== owner || request == requestFor(rate, channels, bits)

    @Synchronized
    override fun release(owner: DacOwner, failed: Boolean) {
        if (this.owner !== owner) return
        this.owner = null
        val open = transport ?: return
        currentStatus.value = Status(found?.name.orEmpty(), problem = if (failed) DacProblem.REFUSED else found?.problem)
        if (failed) return close()
        try {
            open.pause()
            open.flush()
        } catch (error: DacException) {
            return close()
        }
        parkedAt = SystemClock.elapsedRealtime()
        // Closing waits for the DAC, which the main thread must not do.
        main.postDelayed({ volumeThread.execute(::closeIfParked) }, PARKED_MS)
    }

    @Synchronized
    private fun closeIfParked() {
        if (owner == null && transport != null && SystemClock.elapsedRealtime() - parkedAt >= PARKED_MS - 50) close()
    }

    /** Closes the output that is open. */
    private fun close() {
        val open = transport ?: return
        transport = null
        request = null
        usb = null
        DacVolume.onSnapshot(null)
        runCatching { open.release() }.onFailure { Log.w(TAG, "DAC not released", it) }
        if (open.driver == DacDriver.USB_DIRECT) handedBackAt = SystemClock.elapsedRealtime() else involved = false
    }

    override fun ordinaryOutputWaits(demand: Long): Boolean = involved && lookForHandback(demand)

    @Synchronized
    private fun lookForHandback(demand: Long): Boolean {
        owner?.let { current ->
            if (demand <= current.demand) return false
            current.yieldDac()
            return true
        }
        close()
        return involved && lookForHandback().also { involved = it }
    }

    /** Whether Android is about to have the DAC again that the USB driver let go. */
    private fun lookForHandback(): Boolean {
        val context = app ?: return false
        return wasWithAndroid && SystemClock.elapsedRealtime() - handedBackAt < HANDBACK_MS && UsbDacs.connected(context) != null &&
            context.getSystemService(AudioManager::class.java)?.let(::usbOutput) == null
    }

    override fun playing(owner: DacOwner, sourceRate: Int, converted: Boolean) {
        val open = synchronized(this) { transport.takeIf { this.owner === owner } } ?: return
        currentStatus.value = Status(open.deviceName, open.sampleRate, open.validBits, converted)
    }

    override fun passedOver(rate: Int) {
        val now = currentStatus.value
        // A refusal by the DAC or by Android says more.
        if (readiness.value && now.refusedRate != rate) {
            currentStatus.value = Status(found?.name.orEmpty(), problem = DacProblem.FORMAT, refusedRate = rate)
        }
    }

    /** The name of the DAC while the app's own USB driver has it and Android does not list it, or null. */
    @JvmStatic
    fun directDeviceName(): String? = usb?.deviceName

    // ---- The volume of the DAC ----

    private val wantedVolume = AtomicReference<Double?>(null)
    private val volumeThread by lazy { Executors.newSingleThreadExecutor { Thread(it, "Spoti-DAC-volume") } }

    /** Sets the DAC's own volume. A slider asks faster than a DAC answers, so only the latest value is sent. */
    internal fun setHardwareVolume(db: Double) {
        if (wantedVolume.getAndSet(db) != null) return
        volumeThread.execute {
            val target = wantedVolume.getAndSet(null) ?: return@execute
            val dac = usb ?: return@execute
            runCatching { dac.setVolume(target) }
                .onSuccess { snapshot ->
                    UsbDacs.rememberVolume(dac.device, snapshot.currentDb)
                    if (wantedVolume.get() == null && usb === dac) DacVolume.onSnapshot(snapshot)
                }
                .onFailure { Log.w(TAG, "DAC volume not changed", it) }
        }
    }
}
