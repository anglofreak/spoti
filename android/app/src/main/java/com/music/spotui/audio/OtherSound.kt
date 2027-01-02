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

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.music.spotui.audio.dac.OutputSink
import com.music.spotui.dj.DjVoice
import com.music.spotui.stream.DeviceLevel
import java.util.Collections
import java.util.WeakHashMap

/**
 * Plays the music more quietly for as long as another app is heard, when the listener chose that for
 * [PlayAlongside].
 *
 * An app without audio focus is not told when another one plays. Android does list every player that is
 * active on the phone, without saying whose it is, so the app's own are counted and the rest belongs to
 * others. The list is asked for only while the setting needs it and music plays; Android calls when it
 * changes. Short signals, such as that of a notification or a key, do not count.
 */
object OtherSound {
    /** How long another app has to be heard before the music goes down, so a sound of a moment does not move it. */
    private const val SETTLE_MS = 250L

    /** How long it has to be silent before the music comes back, as between two clips that follow each other. */
    private const val GONE_MS = 1_000L

    /**
     * Ninety decibels down, which nobody hears. Newer versions of Android leave a player whose volume is exactly zero
     * out of the list, and the app's own ones could then not be counted; so silence is this while the list is followed.
     */
    const val SILENT = 3e-5f

    /** After this time without music the next song starts with the volume that the moment asks for. */
    private const val REST_MS = 1_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var app: Context? = null

    /** The players that are asked to play. */
    private val players = weakSet<Any>()

    /** The app's audio tracks; Android's own state says which of them are heard. */
    private val tracks = weakSet<AudioTrack>()

    /** Set while Android's list is followed. Changed on the main thread, to which everything below belongs. */
    @Volatile
    private var audio: AudioManager? = null

    @Volatile
    private var isLower = false
    private var isWaiting = false

    private val turn = Runnable {
        isWaiting = false
        if (isHeard() != isLower) lower(!isLower)
    }
    private val rest = Runnable { if (audio == null) lower(false) }

    private val chosen = Runnable { main.post(::follow) }

    private val changes = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) = look()
    }

    /** To be called before the first output is opened. */
    fun prepare(context: Context) {
        app = context.applicationContext
        PlayAlongside.addListener(chosen)
    }

    /** [track] belongs to the app. Any thread. */
    fun own(track: AudioTrack) {
        tracks.add(track)
    }

    /** Android takes [track] for stopped, whatever it says itself. Any thread. */
    fun disown(track: AudioTrack) {
        tracks.remove(track)
    }

    /**
     * The volume with which an output that is about to play begins, as a factor. The main thread, which follows
     * Android's list, may be busy at that moment, and the song would be heard with its full volume until then. From
     * [OutputSink.followed] on, [DeviceLevel] alone decides. 1 when nothing has to be turned down. Any thread.
     */
    fun beginning(): Float {
        if (audio != null || isLower || !isWanted()) return 1f
        val context = app ?: return 1f
        val manager = context.getSystemService(AudioManager::class.java) ?: return 1f
        return if (isHeard(manager)) DeviceLevel.now * share(context) else 1f
    }

    /** [player] was asked to play, or has stopped. Any thread. */
    fun plays(player: Any, on: Boolean) {
        val changed = if (on) players.add(player) else players.remove(player)
        if (changed && (audio != null || isWanted())) main.post(::follow)
    }

    /** The [volume] to give to a player of the app in place of this one. Any thread. */
    fun audible(volume: Float): Float = if (volume == 0f && audio != null) SILENT else volume

    private fun isWanted(): Boolean {
        val context = app ?: return false
        return PlayAlongside.enabled(context) && PlayAlongside.level(context) < PlayAlongside.NORMAL
    }

    /** Begins or ends to follow Android's list, as the setting and the music ask for. */
    private fun follow() {
        followIfWanted()
        synchronized(players) { players.filterIsInstance<OutputSink>() }.forEach(OutputSink::followed)
    }

    private fun followIfWanted() {
        val wanted = isWanted()
        if (!wanted || players.isEmpty()) return leave(wanted)
        main.removeCallbacks(rest)
        if (audio != null) {
            // The listener moves the slider while another app plays.
            if (isLower) lower(true)
            // Android does not call again for an app that has just become silent.
            return look()
        }
        val manager = app?.getSystemService(AudioManager::class.java) ?: return
        manager.registerAudioPlaybackCallback(changes, main)
        audio = manager
        // The song that starts now is not heard yet, so it begins with the right volume.
        lower(isHeard(), atOnce = true)
    }

    private fun leave(wanted: Boolean) {
        audio?.unregisterAudioPlaybackCallback(changes) ?: return
        audio = null
        settle()
        if (wanted) main.postDelayed(rest, REST_MS) else lower(false)
    }

    private fun look() {
        if (audio == null) return
        if (isHeard() == isLower) return settle()
        if (isWaiting) return
        isWaiting = true
        main.postDelayed(turn, if (isLower) GONE_MS else SETTLE_MS)
    }

    private fun settle() {
        isWaiting = false
        main.removeCallbacks(turn)
    }

    private fun lower(on: Boolean, atOnce: Boolean = false) {
        settle()
        isLower = on
        DeviceLevel.beside(app?.takeIf { on }?.let(::share) ?: 1f, atOnce)
    }

    /** How much of its volume the music keeps beside another app. */
    private fun share(context: Context): Float = maxOf(DeviceLevel.factor(PlayAlongside.level(context)), SILENT)

    /** Whether another app is heard: more players are active than the app has itself. */
    private fun isHeard(manager: AudioManager? = audio): Boolean {
        val active = manager?.activePlaybackConfigurations?.count { isLasting(it.audioAttributes) } ?: return false
        val own = synchronized(tracks) { tracks.count { it.playState == AudioTrack.PLAYSTATE_PLAYING } }
        return active > own + if (DjVoice.isHeard()) 1 else 0
    }

    /** Whether a sound with these [attributes] is more than a short signal. */
    @SuppressLint("SwitchIntDef")
    private fun isLasting(attributes: AudioAttributes): Boolean = when (attributes.usage) {
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
        AudioAttributes.USAGE_NOTIFICATION,
        AudioAttributes.USAGE_NOTIFICATION_EVENT,
        -> false
        AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> attributes.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION
        else -> true
    }

    private fun <T> weakSet(): MutableSet<T> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<T, Boolean>()))
}
