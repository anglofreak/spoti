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
 * The receiver follows PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/service/BluetoothAutoPlayReceiver.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt). Changed: the choice belongs to single devices, and a device that
 * was lost for a moment is not taken for one that was just switched on.
 */
package com.music.spotui.device

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.music.spotui.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Hears that a Bluetooth device connected and has [Autoplay] start what the listener chose for it.
 *
 * Exported because Bluetooth (another uid) sends the broadcasts; they are protected, so no other app
 * can send them. Disabled in the manifest while nothing is chosen for any device ([enable]), as every
 * connection would otherwise start the app only to find that out.
 */
class AutoplayReceiver : BroadcastReceiver() {
    // Nothing is read before isAllowed() passed.
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (!isAllowed(app)) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val isLowEnergy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_AUTO) == BluetoothDevice.TRANSPORT_LE
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                // A headset that plays over classic Bluetooth drops its LE link by itself.
                val plays = isLowEnergy && app.getSystemService(AudioManager::class.java).bluetoothOutputs()
                    .any { it.isClassic && it.isAt(device.address) }
                if (!plays) AutoplayMemory.gone(app, device.address, runCatching { device.name }.getOrNull())
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> connected(app, device, isLowEnergy)
        }
    }

    // Only called once isAllowed() passed.
    @SuppressLint("MissingPermission")
    private fun connected(app: Context, device: BluetoothDevice, isLowEnergy: Boolean) {
        val audio = app.getSystemService(AudioManager::class.java)
        val target = BluetoothAutoPlayTarget(
            address = device.address,
            outputIdsBefore = audio.bluetoothOutputs().mapTo(HashSet()) { it.id },
            isLowEnergy = isLowEnergy,
            name = runCatching { device.name }.getOrNull(),
        )
        // Headsets connect twice, over classic Bluetooth and LE. The first is waited for.
        if (waiting[device.address]?.isActive == true) return
        val pending = goAsync()
        waiting[device.address] = scope.launch {
            try {
                val output = target.awaitRoute(ROUTE_TIMEOUT_MS, audio::bluetoothOutputs)
                if (output == null) Log.d(Autoplay.TAG, "the connected device plays no audio") else Autoplay.connected(app, output, device.address)
            } catch (error: Exception) {
                Log.w(Autoplay.TAG, "not started", error)
            } finally {
                waiting.remove(device.address)
                pending?.finish()
            }
        }
    }

    companion object {
        /** Android lets the app start a foreground service for ten seconds after the broadcast. */
        private const val ROUTE_TIMEOUT_MS = 8_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /** By address; main thread. */
        private val waiting = HashMap<String, Job>()

        /** Whether the app may hear of connections: since Android 12 the listener is asked for it. */
        @JvmStatic
        fun isAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        internal fun enable(context: Context, on: Boolean) {
            if (BuildConfig.IS_TV) return
            val receiver = ComponentName(context, AutoplayReceiver::class.java)
            val wanted = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            runCatching {
                val packages = context.packageManager
                if (packages.getComponentEnabledSetting(receiver) != wanted) {
                    packages.setComponentEnabledSetting(receiver, wanted, PackageManager.DONT_KILL_APP)
                }
            }.onFailure { Log.w(Autoplay.TAG, "receiver not switched", it) }
        }
    }
}
