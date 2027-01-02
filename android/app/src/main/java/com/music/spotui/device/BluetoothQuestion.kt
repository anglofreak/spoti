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
package com.music.spotui.device

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.music.spotui.ui.components.openAppSettings
import com.music.spotui.update.findActivity

/**
 * Asks for the permission to hear that a Bluetooth device connected, which Android wants since version
 * 12. It is asked for when the listener first chooses music for a device, and at no other time.
 */
object BluetoothQuestion {
    /** A refusal that comes this soon is Android's own, which no longer shows the question. */
    private const val NOT_SHOWN_MS = 500L

    /** Runs [granted] when the app has the permission or gets it now. */
    @JvmStatic
    fun ask(context: Context, granted: Runnable) {
        if (AutoplayReceiver.isAllowed(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return granted.run()
        val activity = context.findActivity() as? ComponentActivity ?: return openAppSettings(context)
        val askedAt = SystemClock.elapsedRealtime()
        var launcher: ActivityResultLauncher<String>? = null
        launcher = activity.activityResultRegistry.register("bluetooth-$askedAt", ActivityResultContracts.RequestPermission()) { allowed ->
            launcher?.unregister()
            if (allowed) granted.run() else if (SystemClock.elapsedRealtime() - askedAt < NOT_SHOWN_MS) openAppSettings(context)
        }
        launcher.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }
}
