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
 * Derived from Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/ListenTogetherPorts.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import kotlinx.coroutines.flow.StateFlow

/** Readiness of the local player for the current track. */
enum class RoomPlaybackReadiness {
    IDLE,
    BUFFERING,
    READY,
    FAILED,
}

/** Connection lifecycle of the room WebSocket. */
enum class RoomConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

/** Role of this device inside a room. */
enum class RoomRole {
    NONE,
    HOST,
    GUEST,
}

/** Pending request from a listener waiting for the host's approval. */
data class RoomJoinRequest(
    val userId: String,
    val username: String,
    val removedBefore: Boolean = false,
    val picture: String? = null,
)

/** Pending song suggestion sent by a guest. */
data class RoomSuggestion(
    val id: String,
    val fromUserId: String,
    val fromUsername: String,
    val trackInfo: TrackInfo,
)

/** Snapshot of local player state observed by the room host and guest controllers. */
data class LocalPlaybackSnapshot(
    val currentTrack: TrackInfo? = null,
    /** Also true while the song that is to play still loads. */
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val upcomingQueue: List<TrackInfo> = emptyList(),
    val readiness: RoomPlaybackReadiness = RoomPlaybackReadiness.IDLE,
    val fixedSpeed: Boolean = false,
    val isRepeatOne: Boolean = false,
    /** The song is not heard for a moment: an advertisement in an episode, or a call that holds the sound. */
    val isAdvertisement: Boolean = false,
)

/** Port connecting the pure room engine to the local audio player (SongPlayer on Android). */
interface RoomPlaybackPort {
    /** Current heard playback state (position includes output latency). */
    val snapshot: StateFlow<LocalPlaybackSnapshot>

    /** Refreshes [snapshot] from the underlying player before a reconciliation step. */
    suspend fun refreshSnapshot() {}

    /** Reads the heard playback position right now, including output delay. */
    fun currentHeardPositionMs(): Long

    /** How much sound is loaded after the current place; a jump inside it makes no pause. */
    fun loadedAheadMs(): Long = Long.MAX_VALUE

    /** Current playback speed factor (1.0f at normal speed). */
    fun currentSpeed(): Float

    /** True when the output cannot change speed (bit-perfect, USB DAC, or offload). */
    fun isFixedSpeedOutput(): Boolean = snapshot.value.fixedSpeed

    /** True when the player is in the middle of a transition between two tracks or two files of a track. */
    fun isTransitioningBetweenTracks(): Boolean = false

    /** True when the player already has [trackId] prepared as the next gapless track. */
    fun hasPreparedNextTrack(trackId: String): Boolean = false

    /** Replaces the player's current track and upcoming queue for a guest or host command. */
    suspend fun playRoomTrack(
        track: TrackInfo,
        upcoming: List<TrackInfo>,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean

    /** Replaces the upcoming queue without disturbing the currently playing track. */
    suspend fun replaceUpcomingQueue(upcoming: List<TrackInfo>)

    /** Starts or pauses local playback on behalf of the room. */
    suspend fun setPlaying(playing: Boolean)

    /** Seeks the local player to [positionMs] on behalf of the room. */
    suspend fun seekTo(positionMs: Long)

    /** Sets temporary pitch-preserving drift-correction speed (never called for fixedSpeed outputs). */
    fun setDriftSpeed(speed: Float)

    /** Keeps the player silent while a song is brought to the room's place, and lets it be heard again. */
    fun setSilent(silent: Boolean) {}

    /** When the song plays from another file than the host's, goes over to that one; true when it begins to. */
    fun takeSharedSound(): Boolean = false

    /** Skips to the next track (used by the host when carrying out a guest action). */
    suspend fun skipToNext()

    /** Skips to the previous track (used by the host when carrying out a guest action). */
    suspend fun skipToPrevious()

    /** Moves [trackId] before [beforeId] (or to the end when [beforeId] is null) on the host. */
    suspend fun moveTrackInQueue(trackId: String, beforeId: String?)

    /** Removes [trackId] from the host's upcoming queue. */
    suspend fun removeTrackFromQueue(trackId: String)

    /** Inserts a guest-suggested track into the host's queue after earlier guest additions. False when it cannot play here. */
    suspend fun insertGuestTrack(track: TrackInfo): Boolean

    /** Suspends transitions, speed/nightcore, A-B loop, skip silence, and offload while in a room. */
    fun enterRoomMode(isHost: Boolean)

    /**
     * Restores the listener's own queue and playback settings after leaving. A song that plays goes
     * on to its end. With [playsOther] they leave for another list, so the own queue goes to the
     * saved ones instead.
     */
    fun leaveRoomMode(playsOther: Boolean = false)
}

/** What a guest knows about the files that the host shares; see [RoomSound]. */
interface RoomSharedSound {
    /** Whether the host has still to say if it shares the song. */
    fun undecided(trackId: String): Boolean

    /** The host said nothing about the song in time. */
    fun goOnWithout(trackId: String)

    /** The host's file does not play here. */
    fun giveUp(trackId: String)
}

/** Resolves a room TrackInfo to a playable local/catalog match. */
fun interface RoomTrackResolver {
    suspend fun resolve(track: TrackInfo): TrackInfo?
}

/** WebSocket transport abstraction so the room engine can run against OkHttp or in-memory tests. */
interface RoomTransport {
    interface Listener {
        fun onOpen()
        fun onMessage(bytes: ByteArray)
        fun onClosing(code: Int, reason: String)
        fun onClosed(code: Int, reason: String)
        fun onFailure(error: Throwable, httpCode: Int? = null)
    }

    fun connect(url: String, listener: Listener)
    fun send(bytes: ByteArray): Boolean
    fun close(code: Int = 1000, reason: String = "")
}

/** Private storage for the open-door preference and the resumable seat. */
interface RoomStorage {
    var openDoorDefault: Boolean
    var savedSeat: SavedRoomSeat?
    var savedOwnQueueActive: Boolean
}

/** Resumable room seat persisted privately (never logged or backed up). */
data class SavedRoomSeat(
    val roomCode: String,
    val userId: String,
    val sessionToken: String,
    val isHost: Boolean,
    val hostName: String,
    val savedAtMs: Long,
)

/** One-shot events surfaced to UI or notification handlers. */
sealed interface RoomEvent {
    data class Error(val code: String, val retryAfterMs: Long = 0L) : RoomEvent
    data class Ended(val code: String) : RoomEvent
    data class JoinRequestArrived(val request: RoomJoinRequest) : RoomEvent
    data class JoinRequestCleared(val userId: String) : RoomEvent
    data object HostCannotPlayTrack : RoomEvent
    data object HostRoomFull : RoomEvent
}
