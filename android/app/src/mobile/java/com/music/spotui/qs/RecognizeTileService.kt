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
package com.music.spotui.qs

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.music.spotui.MainActivity
import com.music.spotui.stream.Lang
import com.music.spotui.ui.widget.WidgetLinks

/**
 * The Quick Settings tile that opens the page which listens to the music in the room. The system
 * lists it among the tiles that can be added; it runs only while the tile is shown or tapped.
 */
class RecognizeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        // The language of the app may be another one than that of the system.
        tile.label = Lang.t("Identify a song")
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        // On a locked phone the system asks for the unlock by itself and opens the page afterwards. An action
        // handed to unlockAndRun is lost when the panel closes with the unlock (seen on Android 15).
        openPage()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openPage() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction("com.music.spotui.qs.RECOGNIZE")
            .putExtra(WidgetLinks.EXTRA_KIND, WidgetLinks.KIND_RECOGNIZE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                startActivityAndCollapse(PendingIntent.getActivity(this, REQUEST_RECOGNIZE, intent, flags))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (error: RuntimeException) {
            Log.w("SpotishitTile", "could not open the page: ${error.javaClass.simpleName}")
        }
    }

    private companion object {
        const val REQUEST_RECOGNIZE = 0x5171
    }
}
