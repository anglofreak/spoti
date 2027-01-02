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

package com.music.spotui.room

import com.music.spotui.data.entity.SongsModel

/**
 * Lightweight static gate read by playback, audio, queue, and UI code.
 *
 * A listener who never opens Listen together only reads volatile booleans here: no room engine,
 * WebSocket, coroutine scope, timer, or storage object is allocated or loaded until a room starts.
 */
object RoomGate {
    @JvmField
    @Volatile
    var active: Boolean = false

    @JvmField
    @Volatile
    var isGuest: Boolean = false

    @JvmField
    @Volatile
    var guestCanControl: Boolean = false

    @JvmField
    @Volatile
    var guestFollowing: Boolean = false

    /** Set while the room engine itself mutates the local player so its own calls skip guest guards. */
    @JvmField
    @Volatile
    var internalPlayerCall: Boolean = false

    /** True while crossfade and Automix transitions must rest. */
    @JvmStatic
    fun suppressesTransitions(): Boolean = active

    /** True while user speed, nightcore pitch, and skip silence must rest at 1.0x / off. */
    @JvmStatic
    fun suppressesSpeedAndSkipSilence(): Boolean = active

    /** True while hardware audio offload must rest so position and drift speed stay controllable. */
    @JvmStatic
    fun suppressesOffload(): Boolean = active

    /** True while A-B loop must rest. */
    @JvmStatic
    fun suppressesAbLoop(): Boolean = active

    /** True while Bluetooth/headset auto-play on connect must start nothing. */
    @JvmStatic
    fun suppressesAutoplayOnConnect(): Boolean = active

    /** True while AI blocking, hidden songs, skip rules, and DJ must leave the queue untouched. */
    @JvmStatic
    fun suppressesQueueFilters(): Boolean = active

    /** True while tracks played in a room must not teach the listener's taste profile. */
    @JvmStatic
    fun suppressesTasteLearning(): Boolean = active && isGuest

    /** True while podcast episodes must play as audio only (never video). */
    @JvmStatic
    fun suppressesPodcastVideo(): Boolean = active

    /** True while Cast, Spotify Connect, and TV output must be dimmed/blocked. */
    @JvmStatic
    fun suppressesExternalOutputs(): Boolean = active

    /** True when a guest action on play/pause/seek/next/previous must route through the room. */
    @JvmStatic
    fun interceptsGuestControl(): Boolean = active && isGuest && !internalPlayerCall

    /** True when guest repeat/shuffle controls are dimmed. */
    @JvmStatic
    fun dimsRepeatAndShuffle(): Boolean = active && isGuest

    /** Hooks installed only while a room is open; null otherwise. */
    @Volatile
    var onGuestChoice: ((query: String, chosen: Boolean) -> Boolean)? = null

    @Volatile
    var onGuestHold: (() -> Boolean)? = null

    @Volatile
    var onGuestGoOn: (() -> Boolean)? = null

    @Volatile
    var onGuestPlay: (() -> Boolean)? = null

    @Volatile
    var onGuestPause: (() -> Boolean)? = null

    @Volatile
    var onGuestSeek: ((Long) -> Boolean)? = null

    @Volatile
    var onGuestNext: (() -> Boolean)? = null

    @Volatile
    var onGuestPrevious: (() -> Boolean)? = null

    @Volatile
    var onGuestAddToQueue: ((SongsModel) -> Boolean)? = null

    @Volatile
    var onPlayerStateChanged: (() -> Unit)? = null

    @Volatile
    var onGuestInterrupted: (() -> Unit)? = null

    /**
     * A song is about to start in place of the room's. [chosen] tells that the listener asked for
     * it; a start that nobody marked can also be the queue going on. True when it must not start.
     */
    @JvmStatic
    fun interceptChoice(query: String, chosen: Boolean): Boolean = interceptsGuestControl() && onGuestChoice?.invoke(query, chosen) == true

    /** Another part of the app pauses the music, such as Previews or the sleep timer: that is for this listener alone. */
    @JvmStatic
    fun interceptHold(): Boolean = interceptsGuestControl() && onGuestHold?.invoke() == true

    /** Another part of the app lets the music go on: the room is heard again where it is now. */
    @JvmStatic
    fun interceptGoOn(): Boolean = interceptsGuestControl() && onGuestGoOn?.invoke() == true

    /** Invoked by playback surfaces below all UI/notification/Auto/watch/headset/widget layers. */
    @JvmStatic
    fun interceptPlay(): Boolean = if (interceptsGuestControl()) onGuestPlay?.invoke() == true else false

    @JvmStatic
    fun interceptPause(): Boolean = if (interceptsGuestControl()) onGuestPause?.invoke() == true else false

    @JvmStatic
    fun interceptSeek(positionMs: Long): Boolean = if (interceptsGuestControl()) onGuestSeek?.invoke(positionMs) == true else false

    @JvmStatic
    fun interceptNext(): Boolean = if (interceptsGuestControl()) onGuestNext?.invoke() == true else false

    @JvmStatic
    fun interceptPrevious(): Boolean = if (interceptsGuestControl()) onGuestPrevious?.invoke() == true else false

    @JvmStatic
    fun interceptAddToQueue(song: SongsModel): Boolean =
        if (active && isGuest && !internalPlayerCall) onGuestAddToQueue?.invoke(song) == true else false

    @JvmStatic
    fun notifyPlayerChanged() {
        if (active) onPlayerStateChanged?.invoke()
    }

    /** Called on call/audio-focus loss, headset unplug, or external device takeover. */
    @JvmStatic
    fun notifyInterrupted() {
        if (active && isGuest) onGuestInterrupted?.invoke()
    }

    internal inline fun <T> asInternal(block: () -> T): T {
        val prev = internalPlayerCall
        internalPlayerCall = true
        return try {
            block()
        } finally {
            internalPlayerCall = prev
        }
    }

    internal fun reset() {
        active = false
        isGuest = false
        guestCanControl = false
        guestFollowing = false
        internalPlayerCall = false
        onGuestChoice = null
        onGuestHold = null
        onGuestGoOn = null
        onGuestPlay = null
        onGuestPause = null
        onGuestSeek = null
        onGuestNext = null
        onGuestPrevious = null
        onGuestAddToQueue = null
        onPlayerStateChanged = null
        onGuestInterrupted = null
    }
}
