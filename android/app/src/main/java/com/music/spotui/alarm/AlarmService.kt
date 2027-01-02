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
package com.music.spotui.alarm

import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import com.music.spotui.AppProcess

/**
 * Rings: it plays the chosen music and, where none is heard, the phone's alarm sound, until the listener
 * answers. It lives in a process of its own, which can work before the phone was unlocked and goes on
 * when the app itself ends. The songs come from the app through [AlarmMusicService].
 */
class AlarmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var sound: AlarmSound? = null
    private var music: AlarmPlayer? = null
    private var phone: PhoneAlarm? = null
    private var callTone: AlarmTone? = null
    private var session: MediaSession? = null
    private var focus: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var vibrates = false
    private var endAt = 0L
    private var watchedAt = 0L
    private var told = ""
    private var bound = false
    private var unlockReceiver: BroadcastReceiver? = null

    /** The app, which knows the songs. */
    private var app: Messenger? = null
    private var foundNothing = false
    private var isOver = false

    /** The song that is heard, or "". */
    internal var song = ""
        private set

    override fun onCreate() {
        super.onCreate()
        runs = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            SNOOZE -> {
                MusicAlarm.snooze(this)
                stopSelf()
            }
            STOP -> {
                MusicAlarm.end(this)
                stopSelf()
            }
            PREPARE -> prepare()
            RING -> ring()
            // Android started the service again after the process had ended.
            else -> if (AlarmStore.state(this).ringing != 0L) ring() else stopSelf()
        }
        return if (sound != null) START_STICKY else START_NOT_STICKY
    }

    /** Looks for the first song shortly before the alarm, so that it is there in time. */
    private fun prepare() {
        if (sound != null || music != null) return
        if (!goForeground(ringing = false)) {
            stopSelf()
            return
        }
        hold(PREPARED_FOR)
        loadMusic()
        handler.postDelayed(giveUp, PREPARED_FOR)
    }

    private val giveUp = Runnable { if (sound == null) stopSelf() }

    private fun ring() {
        if (!goForeground(ringing = true)) {
            if (sound == null) refused(this)
            return
        }
        if (sound != null) return
        Log.i(MusicAlarm.TAG, "rings")
        if (!isMuted()) AlarmNotices.clearAlone(this)
        AlarmNotices.clearMissed(this)
        val now = SystemClock.elapsedRealtime()
        val rung = (System.currentTimeMillis() - AlarmStore.state(this).ringing).coerceIn(0L, AlarmRules.LONGEST)
        endAt = now + AlarmRules.LONGEST - rung
        hold(AlarmRules.LONGEST + PREPARED_FOR)
        sound = AlarmSound(now)
        current = this
        // The phone's sound is made ready at once, so it can begin at the moment it is needed.
        phone = PhoneAlarm(this)
        takeFocus()
        handler.post(tick)
        loadMusic()
        // They were looked for when the alarm was made ready, and none was found then.
        if (foundNothing) ask()
        listeners.toList().forEach { it() }
    }

    @SuppressLint("ForegroundServiceType")
    private fun goForeground(ringing: Boolean): Boolean = try {
        val notice = if (ringing) AlarmNotices.ringing(this, song, session()) else AlarmNotices.waiting(this)
        val id = if (ringing) AlarmNotices.RINGING else AlarmNotices.WAITING
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(id, notice)
        }
        // Android leaves the notification of a restricted app's service out and says nothing about it.
        if (ringing && MusicAlarm.isRestricted(this)) {
            AlarmNotices.show(this, notice)
            if (isMuted() && !AlarmNotices.ringsAlone(this)) AlarmNotices.ringAlone(this)
        }
        true
    } catch (error: Exception) {
        Log.w(MusicAlarm.TAG, "not in the foreground", error)
        false
    }

    /**
     * Whether Android lets nothing be heard of this service. Since Android 17 that is so for an app without a page
     * on the screen whose service is not in the foreground, and a restricted app gets none there.
     */
    private fun isMuted(): Boolean = Build.VERSION.SDK_INT >= ANDROID_17 && foregroundServiceType == ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE

    /** With notifications turned off, Android still shows those of a media session. Nothing can be searched for in an alarm. */
    @SuppressLint("MissingOnPlayFromSearch")
    private fun session(): MediaSession? {
        if (AlarmNotices.allowed(this)) return null
        return session ?: MediaSession(this, "SpotishitAlarm").apply {
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                    .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP).build(),
            )
            setCallback(object : MediaSession.Callback() {
                override fun onPause() {
                    answer(this@AlarmService, SNOOZE)
                }

                override fun onStop() {
                    answer(this@AlarmService, STOP)
                }
            }, handler)
            // Android shows no controls for something without a title.
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, AlarmStore.words(this@AlarmService).alarm).build())
            isActive = true
        }.also { session = it }
    }

    private val tick = object : Runnable {
        override fun run() {
            val sound = sound ?: return
            val now = SystemClock.elapsedRealtime()
            if (now >= endAt) {
                Log.i(MusicAlarm.TAG, "nobody answered")
                MusicAlarm.end(this@AlarmService, missed = true)
                stopSelf()
                return
            }
            handler.postDelayed(this, TICK)
            // One part that fails does not silence the others.
            runCatching { apply(sound, now) }.onFailure { Log.w(MusicAlarm.TAG, "sound", it) }
            val restricted = MusicAlarm.isRestricted(this@AlarmService)
            // Elsewhere the look is put off again and again; a restricted app needs to be woken by it.
            if (now - watchedAt > if (restricted) MusicAlarm.RESTRICTED_WATCH_MS + TICK else WATCH_EVERY) {
                watchedAt = now
                MusicAlarm.watch(this@AlarmService, restricted)
            }
        }
    }

    private fun apply(sound: AlarmSound, now: Long) {
        val inCall = isInCall()
        val heard = music?.heard() == true
        val mix = sound.mix(now, heard, inCall, silent = audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0)
        vibrate(mix.vibrates)
        callTone(mix.inCall, now)
        phone?.volume(mix.phone)
        music?.run {
            play(!mix.inCall)
            volume(mix.music)
        }
        val state = "music ${if (heard) "heard" else "not heard"}, phone ${if (mix.phone > 0f) if (phone?.isTone == true) "tone" else "sound" else "quiet"}, call $inCall"
        if (state != told) Log.i(MusicAlarm.TAG, state)
        told = state
        name(if (heard) music?.song?.let { (title, artist) -> if (artist.isBlank()) title else "$title · $artist" }.orEmpty() else song)
    }

    /**
     * Whether somebody talks on the phone or it rings. An app for calls can leave its mode behind when a
     * call is over, which must not silence the alarm: such a call counts only while something listens.
     */
    private fun isInCall(): Boolean = when (audio.mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_RINGTONE -> true
        AudioManager.MODE_IN_COMMUNICATION -> audio.activeRecordingConfigurations.isNotEmpty()
        else -> false
    }

    /** The page is open, and an app that is seen may have a service in the foreground where it could not before. */
    internal fun pageOpened() {
        if (!MusicAlarm.isRestricted(this)) return
        goForeground(ringing = true)
        if (!isMuted()) AlarmNotices.clearAlone(this)
    }

    /** Shows the song on the page and in the notification. */
    private fun name(now: String) {
        if (now == song) return
        song = now
        goForeground(ringing = true)
        listeners.toList().forEach { it() }
    }

    /** A short quiet tone every few seconds. */
    private fun callTone(inCall: Boolean, now: Long) {
        if (!inCall) {
            callTone?.release()
            callTone = null
            return
        }
        val tone = callTone ?: AlarmTone().also { callTone = it }
        tone.volume(if (now % CALL_EVERY < CALL_TONE) CALL_LEVEL else 0f)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(on: Boolean) {
        if (on == vibrates) return
        vibrates = on
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        if (on) vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION, 0), ALARM_SOUND) else vibrator.cancel()
    }

    /** Other apps pause meanwhile and go on afterwards. That one of them takes the focus back changes nothing here. */
    private fun takeFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ALARM_SOUND)
            .setOnAudioFocusChangeListener({ }, handler).build()
        focus = request
        runCatching { audio.requestAudioFocus(request) }
    }

    @SuppressLint("WakelockTimeout")
    private fun hold(ms: Long) {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spotishit:alarm").apply { setReferenceCounted(false) }.also { wakeLock = it }
        lock.acquire(ms)
    }

    private fun loadMusic() {
        if (bound || music != null) return
        // The app's files, and with them the chosen music, cannot be read before the first unlock.
        if (getSystemService(UserManager::class.java).isUserUnlocked) {
            askForSongs()
        } else if (unlockReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = askForSongs()
            }
            unlockReceiver = receiver
            ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    private fun askForSongs() {
        if (bound) return
        bound = runCatching {
            bindService(Intent(this, AlarmMusicService::class.java), connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        }.onFailure { Log.w(MusicAlarm.TAG, "app not reached", it) }.getOrDefault(false)
    }

    /** Asks the app for the songs. Each question is asked once the one before was answered. */
    private fun ask() {
        handler.removeCallbacks(askAgain)
        foundNothing = false
        runCatching { app?.send(Message.obtain(null, AlarmMusicService.LOAD).apply { replyTo = answers }) }
    }

    private val askAgain = Runnable { ask() }

    private val answers = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == AlarmMusicService.SONGS) runCatching { play(message.data) }.onFailure { Log.w(MusicAlarm.TAG, "no music", it) }
        true
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            app = Messenger(service)
            ask()
        }

        // Android connects again once the app runs again, and the songs then have other addresses.
        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(MusicAlarm.TAG, "the app has ended")
            app = null
            handler.removeCallbacks(askAgain)
        }
    }

    private fun play(data: Bundle) {
        val addresses = data.getStringArray(AlarmMusicService.ADDRESSES).orEmpty()
        val titles = data.getStringArray(AlarmMusicService.TITLES).orEmpty()
        val artists = data.getStringArray(AlarmMusicService.ARTISTS).orEmpty()
        Log.i(MusicAlarm.TAG, "${addresses.size} songs")
        if (isOver) return
        if (addresses.isEmpty()) {
            // The network may still be on its way back.
            foundNothing = true
            handler.postDelayed(askAgain, ASK_AGAIN)
            return
        }
        val player = music ?: AlarmPlayer(this, handler) { }.also { music = it }
        player.load(
            addresses.mapIndexed { at, address ->
                MediaItem.Builder().setUri(address)
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(titles.getOrNull(at)).setArtist(artists.getOrNull(at)).build())
                    .build()
            },
        )
    }

    override fun onDestroy() {
        Log.i(MusicAlarm.TAG, "service ends")
        isOver = true
        runs = false
        handler.removeCallbacksAndMessages(null)
        sound = null
        if (current === this) current = null
        MusicAlarm.endWatch(this)
        AlarmNotices.clearAlone(this)
        AlarmNotices.clearRinging(this)
        vibrate(false)
        runCatching { music?.release() }
        phone?.release()
        callTone?.release()
        session?.release()
        focus?.let { audio.abandonAudioFocusRequest(it) }
        if (bound) runCatching { unbindService(connection) }
        unlockReceiver?.let { unregisterReceiver(it) }
        wakeLock?.let { if (it.isHeld) it.release() }
        listeners.toList().forEach { it() }
        super.onDestroy()
        leaveSoon(this)
    }

    companion object {
        const val RING = "com.music.spotui.alarm.RING"
        const val PREPARE = "com.music.spotui.alarm.PREPARE"
        const val SNOOZE = "com.music.spotui.alarm.SNOOZE"
        const val STOP = "com.music.spotui.alarm.STOP"

        internal val VIBRATION = longArrayOf(0, 500, 500)
        private const val TICK = 250L
        private const val WATCH_EVERY = 30_000L

        /** So long before the alarm the first song is looked for. */
        internal const val AHEAD = 75_000L
        private const val PREPARED_FOR = 4 * 60_000L
        private const val ASK_AGAIN = 20_000L

        /** Shorter than the time after which Android puts a process that has nothing to do to sleep, which is ten seconds. */
        private const val LEAVE_AFTER = 4_000L
        private const val TOO_LATE = 1_000L
        private const val ANDROID_17 = 37
        private const val CALL_EVERY = 12_800L
        private const val CALL_TONE = 1_600L
        private const val CALL_LEVEL = 0.12f

        /** The service while it rings, and who wants to know when that changes; both only within the alarm's process. */
        internal var current: AlarmService? = null
            private set
        internal val listeners = ArrayList<() -> Unit>()

        internal fun ring(context: Context) {
            if (current != null) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, AlarmService::class.java).setAction(RING))
            } catch (error: Exception) {
                // Android 12 and later refuse this to an app in the background, except for an exact alarm.
                Log.w(MusicAlarm.TAG, "service refused", error)
                refused(context)
            }
        }

        /** The phone's alarm sound is heard from a notification until the service may start, which is tried again after an alarm of its own. */
        private fun refused(context: Context) {
            // The app cannot tell whether the alarm already rings in its own process.
            if (!isOwnProcess) return MusicAlarm.askAlarmProcess(context)
            val again = AlarmNotices.ringsAlone(context)
            if (!again) AlarmNotices.ringAlone(context)
            MusicAlarm.watch(context, MusicAlarm.isRestricted(context), refused = !again)
        }

        /** Whether there is a service, also one that only makes the alarm ready. */
        private var runs = false
        private val isOwnProcess get() = AppProcess.name.endsWith(":alarm")
        private val main by lazy { Handler(Looper.getMainLooper()) }

        private var leave: Runnable? = null

        /** Ends the process in a moment. It is there for the alarm alone, so it does not stay in memory afterwards. */
        internal fun leaveSoon(context: Context) {
            if (!isOwnProcess) return
            stay()
            val app = context.applicationContext
            val at = SystemClock.uptimeMillis() + LEAVE_AFTER
            leave = Runnable {
                if (runs || AlarmPage.isOpen) return@Runnable
                if (mayLeave(app, SystemClock.uptimeMillis() - at)) Process.killProcess(Process.myPid()) else leaveSoon(app)
            }.also { main.postAtTime(it, at) }
        }

        internal fun stay() {
            leave?.let(main::removeCallbacks)
            leave = null
        }

        /**
         * Whether nothing can need this process now. [late]: by how much the moment to leave was missed. A process that
         * Android had put to sleep goes on when an alarm wakes it, and must not end before it has heard of that.
         */
        internal fun mayLeave(context: Context, late: Long): Boolean =
            late < TOO_LATE && !AlarmStore.isUnwritten && AlarmStore.state(context).ringing == 0L && !MusicAlarm.isNear(context)

        internal fun prepare(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AlarmService::class.java).setAction(PREPARE)) }
                .onFailure { Log.i(MusicAlarm.TAG, "not prepared", it) }
        }

        /** Carries out [SNOOZE] or [STOP] for the page and the notification. */
        internal fun answer(context: Context, action: String) {
            // Stored first, so that it counts whatever becomes of the service.
            if (action == SNOOZE) MusicAlarm.snooze(context) else MusicAlarm.end(context)
            end(context)
        }

        internal fun end(context: Context) {
            context.stopService(Intent(context, AlarmService::class.java))
            MusicAlarm.endWatch(context)
            AlarmNotices.clearAlone(context)
        }
    }
}
