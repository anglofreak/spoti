/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (playback/audio/bitperfect/usb/UsbDirectDevices.kt),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */
package com.music.spotui.audio.dac.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * The connected USB DAC: which device it is, Android's permission to open it, what it takes, and the
 * volume the listener chose on it.
 */
internal object UsbDacs {
    private const val TAG = "SpotishitDac"

    private lateinit var app: Context
    private lateinit var volumes: SharedPreferences
    private lateinit var permissionAction: String

    /** The device the listener was asked about since it was connected; Android asks no second time by itself. */
    private var asked: Int? = null

    /** Descriptors do not change while a device is connected, and every song asks for them. */
    private val described = HashMap<Int, UsbDescriptors.Device>()
    private val raw = HashMap<Int, ByteArray>()

    /** Volumes of DACs without a serial number, for as long as they are connected. */
    private val unnamed = HashMap<Int, Double>()

    /**
     * Follows DACs as they are plugged in and out. [changed] is told after every change, on the main
     * thread, and [detached] before it which device is gone.
     */
    @Synchronized
    fun follow(context: Context, changed: () -> Unit, detached: (Int) -> Unit) {
        if (::app.isInitialized) return
        app = context.applicationContext
        volumes = app.getSharedPreferences("spotishit_dac_volume", Context.MODE_PRIVATE)
        permissionAction = "${app.packageName}.USB_DAC_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
                if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                    forget(device.deviceId)
                    detached(device.deviceId)
                }
                changed()
            }
        }
        val filter = IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @Synchronized
    private fun forget(id: Int) {
        described.remove(id)
        raw.remove(id)
        unnamed.remove(id)
        if (asked == id) asked = null
    }

    private fun manager(context: Context): UsbManager? = context.getSystemService(UsbManager::class.java)

    /** The first connected device that plays sound, or null. */
    fun connected(context: Context): UsbDevice? =
        runCatching { manager(context)?.deviceList?.values }.getOrNull().orEmpty().sortedBy { it.deviceId }.firstOrNull { device ->
            (0 until device.interfaceCount).any {
                device.getInterface(it).run { interfaceClass == UsbConstants.USB_CLASS_AUDIO && interfaceSubclass == 2 && plays(this) }
            }
        }

    /** Whether the interface sends sound to the device; a microphone has only the other direction. */
    private fun plays(face: android.hardware.usb.UsbInterface): Boolean =
        (0 until face.endpointCount).any { face.getEndpoint(it).direction == UsbConstants.USB_DIR_OUT }

    fun isAllowed(context: Context, device: UsbDevice): Boolean = manager(context)?.hasPermission(device) == true

    /** Has Android ask the listener for access to the connected DAC, once per connection or when [again]. */
    @Synchronized
    fun askPermission(context: Context, again: Boolean) {
        val device = connected(context) ?: return
        if (isAllowed(context, device) || (asked == device.deviceId && !again)) return
        asked = device.deviceId
        val answer = PendingIntentCompat.getBroadcast(
            context, device.deviceId, Intent(permissionAction).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT, true,
        )
        runCatching { manager(context)?.requestPermission(device, answer) }.onFailure {
            asked = null
            Log.w(TAG, "USB permission not asked", it)
        }
    }

    /** What [device] can play a song with, best first; empty without permission. */
    @Synchronized
    fun plans(context: Context, device: UsbDevice, rate: Int, channels: Int, bits: Int, convert: Boolean): List<UsbDescriptors.Plan> {
        val known = described[device.deviceId] ?: runCatching { UsbDescriptors.parse(descriptors(context, device) ?: return emptyList()) }
            .onFailure { Log.w(TAG, "USB descriptors not understood", it) }
            .getOrDefault(UsbDescriptors.Device())
            .also { described[device.deviceId] = it }
        return UsbTransport.plans(known, rate, channels, bits, convert)
    }

    private fun descriptors(context: Context, device: UsbDevice): ByteArray? = raw[device.deviceId] ?: run {
        val connection = runCatching { manager(context)?.openDevice(device) }.getOrNull() ?: return null
        try {
            connection.rawDescriptors?.also { raw[device.deviceId] = it }
        } finally {
            connection.close()
        }
    }

    fun open(context: Context, device: UsbDevice, plans: List<UsbDescriptors.Plan>, allowFixedVolume: Boolean): UsbTransport {
        val connection = manager(context)?.openDevice(device)
            ?: throw com.music.spotui.audio.dac.DacException("USB device refused")
        return UsbTransport.open(connection, device, plans, allowFixedVolume, rememberedVolume(device))
    }

    /** The volume the listener last chose on this very DAC, in dB. */
    @Synchronized
    private fun rememberedVolume(device: UsbDevice): Double? {
        val serial = serialOf(device) ?: return unnamed[device.deviceId]
        return volumes.getFloat(serial, Float.NaN).takeIf { it.isFinite() }?.toDouble()
    }

    /** A DAC without a serial number is not told apart from others of its kind, so its volume is kept only while it is connected. */
    @Synchronized
    fun rememberVolume(device: UsbDevice, db: Double) {
        if (!db.isFinite()) return
        val serial = serialOf(device)
        if (serial == null) unnamed[device.deviceId] = db else volumes.edit().putFloat(serial, db.toFloat()).apply()
    }

    private fun serialOf(device: UsbDevice): String? =
        runCatching { device.serialNumber }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}
