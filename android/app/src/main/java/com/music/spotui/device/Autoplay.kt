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
 * That the service is in the foreground before the music starts, which Android 15 asks for, follows
 * Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/app/src/main/kotlin/com/metrolist/music/playback/MusicService.kt),
 * Copyright (C) the Metrolist contributors, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */
package com.music.spotui.device

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaSessionService
import com.music.spotui.alarm.AlarmStore
import com.music.spotui.auto.CarConnection
import com.music.spotui.bedtime.Bedtime
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.di.SongPlayer
import com.music.spotui.modes.AppModes
import com.music.spotui.net.SharedHttp
import com.music.spotui.play.ChosenList
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.notification.ForegroundWatch
import com.music.spotui.ui.notification.PlaybackService
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts the music that the listener chose for a device when it connects, and what played last when the
 * app is opened ([PlayOnOpen]). [AutoplayReceiver] hears of the connection, [AutoplayRules] decide, and
 * [PlaybackService] plays. Where Android does not let the app
 * start from the background, nothing happens and nothing is shown.
 */
internal object Autoplay {
    const val TAG = "SpotishitAutoplay"
    const val ACTION = "com.music.spotui.device.AUTOPLAY"

    /** Devices play a sound of their own when they connect, and lose the first moment of what follows. */
    private const val SETTLE_MS = 1_200L
    private const val ASK_MS = 5_000L
    private const val ASK_AGAIN_MS = 700L

    /** By then a song has started or will not. */
    private const val START_MS = 40_000L

    /** What other apps play their music, films and games as. */
    private val MUSIC = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)

    /** Music for the device [key], or without one because the app was opened. */
    private class Request(val key: String?, val start: Start)

    /** What the service is started for. It is not in the intent, as other apps can start that service too. */
    private var request: Request? = null

    /** A phone that has been on for less than this has its devices back rather than new ones. */
    private const val JUST_STARTED_MS = 3 * 60_000L

    /** The device with [address] can be heard now, as [output]. Main thread. */
    suspend fun connected(context: Context, output: BluetoothOutput, address: String) {
        if (com.music.spotui.room.RoomGate.suppressesAutoplayOnConnect()) return
        val key = output.key
        val choice = DeviceChoices.onConnect(context, key) ?: return
        val now = System.currentTimeMillis()
        val moment = moment(context)
        val start = AutoplayRules.decide(choice, moment, now, AutoplayMemory.goneAt(context, address, output.name), AutoplayMemory.cutAt(context))
        Log.i(TAG, "a chosen device connected: $start, $moment")
        if (start != Start.NOTHING) ask(context, Request(key, start))
    }

    /** The listener opened the app and has chosen that it plays then. Main thread. */
    fun opened(context: Context) {
        if (com.music.spotui.room.RoomGate.suppressesAutoplayOnConnect()) return
        CoroutineScope(Dispatchers.Main.immediate).launch {
            val moment = moment(context, opened = true)
            Log.i(TAG, "the app was opened: $moment")
            if (!moment.isWrongToOpen) ask(context, Request(null, Start.RESUME))
        }
    }

    private fun ask(context: Context, asked: Request) {
        request = asked
        try {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java).setAction(ACTION))
        } catch (error: Exception) {
            request = null
            Log.i(TAG, "Android refused the start", error)
        }
    }

    /**
     * Android started [service] for [connected] or [opened]. [resume] continues what played last and [play] starts a
     * list; both return false when there is nothing to play. Main thread.
     */
    fun started(
        service: MediaSessionService,
        scope: CoroutineScope,
        resume: () -> Boolean,
        play: suspend (ChosenList) -> Boolean,
    ) {
        val asked = request
        request = null
        if (asked == null) return ForegroundWatch.startedByKey(service)
        // The library keeps the state for a while after a pause. Its notification then stays the one that is shown.
        val own = !ForegroundWatch.inForeground(service)
        val shown = !own || goForeground(service)
        scope.launch {
            var started = false
            try {
                if (shown) started = start(service, asked, resume, play)
                // The media library shows its own notification once music plays, in the place of this one.
                if (started) withTimeoutOrNull(START_MS) { while (!SongPlayer.isPlaying()) delay(250) }
            } finally {
                val plays = SongPlayer.playingOrStarting() || SongPlayer.isBufferingOrLoading()
                if (own && shown && !(started && plays)) {
                    ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    if (!plays) service.stopSelf()
                } else if (!shown && !plays) {
                    service.stopSelf()
                }
            }
        }
    }

    private suspend fun start(
        context: Context,
        asked: Request,
        resume: () -> Boolean,
        play: suspend (ChosenList) -> Boolean,
    ): Boolean {
        // In a scope of its own: a request that hangs cannot be interrupted and is not waited for.
        val elsewhere = CoroutineScope(Dispatchers.IO).async { playsElsewhere(context) }
        if (asked.key != null) delay(SETTLE_MS)
        if (withTimeoutOrNull(ASK_MS) { elsewhere.await() } == true) {
            Log.i(TAG, "another device of the account plays")
            elsewhere.cancel()
            return false
        }
        elsewhere.cancel()
        // A call, another app or the car may have come first.
        val connected = asked.key == null || context.getSystemService(AudioManager::class.java).bluetoothOutputs().any { it.key == asked.key }
        val moment = moment(context, opened = asked.key == null)
        if (!connected || (if (asked.key == null) moment.isWrongToOpen else moment.isWrong)) {
            Log.i(TAG, "no longer the moment: connected $connected, $moment")
            return false
        }
        // A device that is only shown here and is paused stays so; the music plays on this phone.
        if (RemoteFollow.live) RemoteFollow.release()
        val list = asked.key?.let { DeviceChoices.onConnect(context, it) }?.list
        return if (asked.start == Start.LIST && list != null) play(list) else resume()
    }

    /**
     * Whether Spotify says that another device of the account plays. An app that was closed has to connect
     * first and is asked again. Without a network there is no answer.
     */
    private suspend fun playsElsewhere(context: Context): Boolean {
        if (!AppModes.spotifyEnabled(context) || !SharedHttp.internetAllowed()) return false
        val network = context.getSystemService(ConnectivityManager::class.java)
        while (network.activeNetwork != null) {
            runCatching { ConnectManager.otherDevicePlaying() }.getOrNull()?.let { return it }
            delay(ASK_AGAIN_MS)
        }
        return false
    }

    /** What is going on. The player answers only on the main thread; what is read from storage or asked of the car does not belong there. */
    @MainThread
    private suspend fun moment(context: Context, opened: Boolean = false): Moment {
        val audio = context.getSystemService(AudioManager::class.java)
        val shown = context.getSystemService(UiModeManager::class.java)?.currentModeType
        val playing = SongPlayer.playingOrStarting() || SongPlayer.isBufferingOrLoading() || TvCast.active || SpeakerCast.active
        return withContext(Dispatchers.IO) {
            Moment(
                inCall = audio.mode != AudioManager.MODE_NORMAL,
                // Android counts the voice of a navigation app as music, and it often speaks when a drive begins.
                soundPlays = audio.isMusicActive && (!opened || audio.activePlaybackConfigurations.any { it.audioAttributes.usage in MUSIC }),
                playing = playing,
                inCar = shown == Configuration.UI_MODE_TYPE_CAR || CarConnection.projects(context),
                night = Bedtime.now(context).run { on && holds(LocalTime.now()) },
                alarm = AlarmStore.state(context).ringing != 0L,
                justStarted = SystemClock.elapsedRealtime() < JUST_STARTED_MS,
            )
        }
    }

    @SuppressLint("ForegroundServiceType")
    private fun goForeground(service: MediaSessionService): Boolean = runCatching {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(service, ForegroundWatch.KEY_NOTIFICATION, ForegroundWatch.quietNotification(service), type)
    }.onFailure { Log.i(TAG, "not in the foreground", it) }.isSuccess
}
