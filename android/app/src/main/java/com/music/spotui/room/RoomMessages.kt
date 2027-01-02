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
 * Derived from Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/network/Protocol.kt
 * and ProtocolPayloadValidation.kt), Copyright (C) 2026 Metrolist Project,
 * GNU General Public License version 3 (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

/** Wire message types exchanged with the Listen together server. */
object MessageTypes {
    const val CREATE_ROOM = "create_room"
    const val JOIN_ROOM = "join_room"
    const val LEAVE_ROOM = "leave_room"
    const val APPROVE_JOIN = "approve_join"
    const val REJECT_JOIN = "reject_join"
    const val PLAYBACK_ACTION = "playback_action"
    const val BUFFER_READY = "buffer_ready"
    const val KICK_USER = "kick_user"
    const val TRANSFER_HOST = "transfer_host"
    const val PING = "ping"
    const val REQUEST_SYNC = "request_sync"
    const val RECONNECT = "reconnect"
    const val SUGGEST_TRACK = "suggest_track"
    const val APPROVE_SUGGESTION = "approve_suggestion"
    const val REJECT_SUGGESTION = "reject_suggestion"
    const val CLIENT_CAPABILITIES = "client_capabilities"
    const val ROOM_SETTINGS = "room_settings"
    const val GUEST_ACTION = "guest_action"
    const val PREVIEW_ROOM = "preview_room"
    const val OFFER_SOUND = "offer_sound"

    const val ROOM_CREATED = "room_created"
    const val JOIN_REQUEST = "join_request"
    const val JOIN_APPROVED = "join_approved"
    const val JOIN_REJECTED = "join_rejected"
    const val USER_JOINED = "user_joined"
    const val USER_LEFT = "user_left"
    const val SYNC_PLAYBACK = "sync_playback"
    const val BUFFER_WAIT = "buffer_wait"
    const val BUFFER_COMPLETE = "buffer_complete"
    const val ERROR = "error"
    const val PONG = "pong"
    const val HOST_CHANGED = "host_changed"
    const val KICKED = "kicked"
    const val SYNC_STATE = "sync_state"
    const val RECONNECTED = "reconnected"
    const val USER_RECONNECTED = "user_reconnected"
    const val USER_DISCONNECTED = "user_disconnected"
    const val SUGGESTION_RECEIVED = "suggestion_received"
    const val SUGGESTION_APPROVED = "suggestion_approved"
    const val SUGGESTION_REJECTED = "suggestion_rejected"
    const val SERVER_CAPABILITIES = "server_capabilities"
    const val ACK = "ack"
    const val SERVER_RESTARTING = "server_restarting"
    const val SUGGESTION_SUBMITTED = "suggestion_submitted"
    const val ROOM_PREVIEW = "room_preview"
    const val SOUND_OFFERED = "sound_offered"
    const val SOUNDS = "sounds"
}

/** Optional protocol features negotiated in client_capabilities / server_capabilities. */
object ProtocolFeatures {
    const val REQUEST_ID = "request_id"
    const val ORIGIN_TAG = "origin_tag"
    const val DRIFT_REPORT = "drift_report"
    const val DESYNC_CANARY = "desync_canary"
    const val SERVER_RESTARTING = "server_restarting"
    const val SUGGESTION_ACK = "suggestion_ack"
    const val REPLACE_QUEUE = "replace_queue"
    const val HOST_SEQUENCE = "host_sequence"
    const val TRACK_REVISION = "track_revision"
    const val UPDATE_TRACK = "update_track"
    const val GUEST_ACTIONS = "guest_actions"
    const val ROOM_SETTINGS = "room_settings"
    const val END_ROOM = "end_room"
    const val SOUND = "sound"
    const val ROOM_PREVIEW = "room_preview"

    val supported: List<String> = listOf(
        REQUEST_ID,
        ORIGIN_TAG,
        DRIFT_REPORT,
        DESYNC_CANARY,
        SERVER_RESTARTING,
        SUGGESTION_ACK,
        REPLACE_QUEUE,
        HOST_SEQUENCE,
        TRACK_REVISION,
        UPDATE_TRACK,
        GUEST_ACTIONS,
        ROOM_SETTINGS,
        END_ROOM,
        SOUND,
        ROOM_PREVIEW,
    )
}

/** Playback actions carried by playback_action and sync_playback messages. */
object PlaybackActions {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val SEEK = "seek"
    const val SKIP_NEXT = "skip_next"
    const val SKIP_PREV = "skip_prev"
    const val CHANGE_TRACK = "change_track"
    const val QUEUE_ADD = "queue_add"
    const val QUEUE_REMOVE = "queue_remove"
    const val QUEUE_CLEAR = "queue_clear"
    const val SYNC_QUEUE = "sync_queue"
    const val SET_VOLUME = "set_volume"
    const val UPDATE_TRACK = "update_track"
}

/** Actions a guest can forward to the host via guest_action. */
object GuestActions {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val SEEK = "seek"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val MOVE = "move"
    const val REMOVE = "remove"
}

/** Track metadata shared inside a room. */
data class TrackInfo(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val duration: Long = 0L,
    val thumbnail: String? = null,
    val suggestedBy: String? = null,
    val isrc: String? = null,
    val explicit: Int = 0,
    val addedBy: String? = null,
)

/** Participant entry in a room snapshot. */
data class UserInfo(
    val userId: String,
    val username: String,
    val isHost: Boolean = false,
    val isConnected: Boolean = false,
    val picture: String? = null,
)

/** The file that the host plays for a song, which the guests can play as well. Without [soundId] the host cannot share it. */
data class SharedSound(
    val trackId: String,
    val soundId: String = "",
    val size: Long = 0L,
    val mime: String = "",
)

/** Host-controlled room permissions. */
data class RoomSettings(
    val guestsControl: Boolean = false,
    val openDoor: Boolean = false,
)

/** Complete state of a room. */
data class RoomState(
    val roomCode: String,
    val hostId: String,
    val users: List<UserInfo> = emptyList(),
    val currentTrack: TrackInfo? = null,
    val isPlaying: Boolean = false,
    val position: Long = 0L,
    val lastUpdate: Long = 0L,
    val volume: Float = 0f,
    val queue: List<TrackInfo> = emptyList(),
    val revision: Long = 0L,
    val queueTitle: String? = null,
    val settings: RoomSettings? = null,
    val ownerId: String? = null,
    val sounds: List<SharedSound> = emptyList(),
) {
    /** Whose Jam it is, also while another person leads it for them. */
    val owner: UserInfo? get() = (ownerId?.ifEmpty { null } ?: hostId).let { id -> users.firstOrNull { it.userId == id } }
}

data class CreateRoomPayload(
    val username: String,
    val picture: String? = null,
)

data class JoinRoomPayload(
    val roomCode: String,
    val username: String,
    val picture: String? = null,
)

data class PreviewRoomPayload(
    val roomCode: String,
)

/** Whose room an invitation leads to. */
data class RoomPreviewPayload(
    val roomCode: String,
    val hostName: String,
    val hostPicture: String? = null,
    val people: Int = 0,
)

data class LeaveRoomPayload(
    val endForAll: Boolean = false,
)

data class ApproveJoinPayload(
    val userId: String,
)

data class RejectJoinPayload(
    val userId: String,
    val reason: String? = null,
)

data class PlaybackActionPayload(
    val action: String,
    val trackId: String? = null,
    val position: Long? = null,
    val trackInfo: TrackInfo? = null,
    val insertNext: Boolean? = null,
    val queue: List<TrackInfo>? = null,
    val queueTitle: String? = null,
    val volume: Float? = null,
    val serverTime: Long? = null,
    val revision: Long = 0L,
    val capturedAtServerTime: Long? = null,
    val replaceQueue: Boolean = false,
    val originUserId: String? = null,
    val hostSequence: Long = 0L,
)

data class PingPayload(
    val clientTime: Long = 0L,
    val sequence: Long = 0L,
    val hasPosition: Boolean = false,
    val trackId: String? = null,
    val position: Long = 0L,
    val positionCapturedAtServerTime: Long = 0L,
    val hasStateHash: Boolean = false,
    val stateHash: Long = 0L,
)

data class PongPayload(
    val clientTime: Long = 0L,
    val serverReceiveTime: Long = 0L,
    val serverSendTime: Long = 0L,
    val sequence: Long = 0L,
    val driftValid: Boolean = false,
    val driftMs: Long = 0L,
    val stateMismatch: Boolean = false,
)

data class BufferReadyPayload(
    val trackId: String,
    val trackRevision: Long = 0L,
)

data class KickUserPayload(
    val userId: String,
    val reason: String? = null,
)

data class TransferHostPayload(
    val newHostId: String,
)

data class SuggestTrackPayload(
    val trackInfo: TrackInfo,
)

data class SuggestionReceivedPayload(
    val suggestionId: String,
    val fromUserId: String,
    val fromUsername: String,
    val trackInfo: TrackInfo,
)

data class ApproveSuggestionPayload(
    val suggestionId: String,
    val placed: Boolean = false,
)

data class RejectSuggestionPayload(
    val suggestionId: String,
    val reason: String? = null,
)

data class SuggestionApprovedPayload(
    val suggestionId: String,
    val trackInfo: TrackInfo,
)

data class SuggestionRejectedPayload(
    val suggestionId: String,
    val reason: String? = null,
)

data class RoomCreatedPayload(
    val roomCode: String,
    val userId: String,
    val sessionToken: String,
)

data class JoinRequestPayload(
    val userId: String,
    val username: String,
    val removedBefore: Boolean = false,
    val picture: String? = null,
)

data class JoinApprovedPayload(
    val roomCode: String,
    val userId: String,
    val sessionToken: String,
    val state: RoomState,
)

data class JoinRejectedPayload(
    val reason: String,
    val code: String? = null,
)

data class UserJoinedPayload(
    val userId: String,
    val username: String,
    val picture: String? = null,
)

data class UserLeftPayload(
    val userId: String,
    val username: String,
)

data class BufferWaitPayload(
    val trackId: String,
    val waitingFor: List<String> = emptyList(),
)

data class BufferCompletePayload(
    val trackId: String,
)

data class ErrorPayload(
    val code: String,
    val message: String,
    val retryAfterMs: Long = 0L,
)

data class HostChangedPayload(
    val newHostId: String,
    val newHostName: String,
    val temporary: Boolean = false,
)

data class KickedPayload(
    val reason: String,
    val code: String? = null,
)

data class SyncStatePayload(
    val currentTrack: TrackInfo? = null,
    val isPlaying: Boolean = false,
    val position: Long = 0L,
    val lastUpdate: Long = 0L,
    val queue: List<TrackInfo>? = null,
    val volume: Float? = null,
    val revision: Long = 0L,
    val queueTitle: String? = null,
)

data class ReconnectPayload(
    val sessionToken: String,
)

data class ReconnectedPayload(
    val roomCode: String,
    val userId: String,
    val state: RoomState,
    val isHost: Boolean = false,
)

data class UserReconnectedPayload(
    val userId: String,
    val username: String,
)

data class UserDisconnectedPayload(
    val userId: String,
    val username: String,
)

data class ClientCapabilities(
    val supportsProtobuf: Boolean = false,
    val supportsCompression: Boolean = false,
    val clientVersion: String = "",
    val features: List<String> = emptyList(),
    val protocol: Int = 0,
    val guestOnly: Boolean = false,
)

data class ServerCapabilities(
    val supportsProtobuf: Boolean = false,
    val supportsCompression: Boolean = false,
    val serverVersion: String = "",
    val features: List<String> = emptyList(),
    val canHost: Boolean = false,
)

data class ServerRestartingPayload(
    val etaMs: Long = 0L,
    val reason: String? = null,
)

data class SuggestionSubmittedPayload(
    val suggestionId: String,
    val trackInfo: TrackInfo,
)

data class RoomSettingsPayload(
    val settings: RoomSettings? = null,
)

data class GuestActionPayload(
    val action: String,
    val trackId: String? = null,
    val position: Long = 0L,
    val beforeId: String? = null,
    val userId: String? = null,
    val username: String? = null,
)

/** Every shared song of the room, each time something changes. */
data class SoundsPayload(
    val sounds: List<SharedSound> = emptyList(),
)

/** The host's word about the file of a song. A [size] of 0 says that it is not shared. */
data class OfferSoundPayload(
    val trackId: String,
    val size: Long = 0L,
    val mime: String = "",
)

/** The answer to an offer: [key] lets this app add the pieces. */
data class SoundOfferedPayload(
    val trackId: String,
    val soundId: String = "",
    val key: String = "",
)

/** Unpacked envelope containing the message type, uncompressed payload bytes, and request ID. */
class RoomEnvelope(
    val type: String,
    val payload: ByteArray,
    val requestId: Long = 0L,
)

internal fun validateRoomResponse(
    roomCode: String,
    userId: String,
    state: RoomState,
) {
    require(roomCode.isNotBlank() && userId.isNotBlank() && state.hostId.isNotBlank()) {
        "Missing room identifiers"
    }
    require(state.roomCode == roomCode) { "Room state does not match response" }
}

internal fun validatePlaybackPayload(payload: Any?) {
    fun validateNumbers(
        position: Long?,
        volume: Float?,
        revision: Long,
    ) {
        require(position == null || position >= 0L) { "Invalid playback position" }
        require(volume == null || (volume.isFinite() && volume in 0f..1f)) { "Invalid playback volume" }
        require(revision >= 0L) { "Unsupported playback revision" }
    }

    when (payload) {
        is PlaybackActionPayload -> validateNumbers(payload.position, payload.volume, payload.revision)
        is SyncStatePayload -> validateNumbers(payload.position, payload.volume, payload.revision)
        is JoinApprovedPayload -> validateNumbers(payload.state.position, payload.state.volume, payload.state.revision)
        is ReconnectedPayload -> validateNumbers(payload.state.position, payload.state.volume, payload.state.revision)
    }
}

internal fun payloadMatchesMessageType(
    msgType: String,
    payload: Any?,
): Boolean =
    when (msgType) {
        MessageTypes.REQUEST_SYNC, MessageTypes.ACK -> payload == null
        MessageTypes.LEAVE_ROOM -> payload == null || payload is LeaveRoomPayload
        MessageTypes.CREATE_ROOM -> payload is CreateRoomPayload
        MessageTypes.JOIN_ROOM -> payload is JoinRoomPayload
        MessageTypes.APPROVE_JOIN -> payload is ApproveJoinPayload
        MessageTypes.REJECT_JOIN -> payload is RejectJoinPayload
        MessageTypes.PLAYBACK_ACTION, MessageTypes.SYNC_PLAYBACK -> payload is PlaybackActionPayload
        MessageTypes.BUFFER_READY -> payload is BufferReadyPayload
        MessageTypes.KICK_USER -> payload is KickUserPayload
        MessageTypes.TRANSFER_HOST -> payload is TransferHostPayload
        MessageTypes.PING -> payload is PingPayload
        MessageTypes.RECONNECT -> payload is ReconnectPayload
        MessageTypes.SUGGEST_TRACK -> payload is SuggestTrackPayload
        MessageTypes.APPROVE_SUGGESTION -> payload is ApproveSuggestionPayload
        MessageTypes.REJECT_SUGGESTION -> payload is RejectSuggestionPayload
        MessageTypes.CLIENT_CAPABILITIES -> payload is ClientCapabilities
        MessageTypes.ROOM_SETTINGS -> payload is RoomSettingsPayload
        MessageTypes.GUEST_ACTION -> payload is GuestActionPayload
        MessageTypes.PREVIEW_ROOM -> payload is PreviewRoomPayload
        MessageTypes.ROOM_PREVIEW -> payload is RoomPreviewPayload
        MessageTypes.OFFER_SOUND -> payload is OfferSoundPayload
        MessageTypes.SOUND_OFFERED -> payload is SoundOfferedPayload
        MessageTypes.SOUNDS -> payload is SoundsPayload
        MessageTypes.ROOM_CREATED -> payload is RoomCreatedPayload
        MessageTypes.JOIN_REQUEST -> payload is JoinRequestPayload
        MessageTypes.JOIN_APPROVED -> payload is JoinApprovedPayload
        MessageTypes.JOIN_REJECTED -> payload is JoinRejectedPayload
        MessageTypes.USER_JOINED -> payload is UserJoinedPayload
        MessageTypes.USER_LEFT -> payload is UserLeftPayload
        MessageTypes.BUFFER_WAIT -> payload is BufferWaitPayload
        MessageTypes.BUFFER_COMPLETE -> payload is BufferCompletePayload
        MessageTypes.ERROR -> payload is ErrorPayload
        MessageTypes.PONG -> payload is PongPayload
        MessageTypes.HOST_CHANGED -> payload is HostChangedPayload
        MessageTypes.KICKED -> payload is KickedPayload
        MessageTypes.SYNC_STATE -> payload is SyncStatePayload
        MessageTypes.RECONNECTED -> payload is ReconnectedPayload
        MessageTypes.USER_RECONNECTED -> payload is UserReconnectedPayload
        MessageTypes.USER_DISCONNECTED -> payload is UserDisconnectedPayload
        MessageTypes.SUGGESTION_RECEIVED -> payload is SuggestionReceivedPayload
        MessageTypes.SUGGESTION_APPROVED -> payload is SuggestionApprovedPayload
        MessageTypes.SUGGESTION_REJECTED -> payload is SuggestionRejectedPayload
        MessageTypes.SERVER_CAPABILITIES -> payload is ServerCapabilities
        MessageTypes.SERVER_RESTARTING -> payload is ServerRestartingPayload
        MessageTypes.SUGGESTION_SUBMITTED -> payload is SuggestionSubmittedPayload
        else -> false
    }

internal val knownMessageTypes: Set<String> = setOf(
    MessageTypes.CREATE_ROOM,
    MessageTypes.JOIN_ROOM,
    MessageTypes.LEAVE_ROOM,
    MessageTypes.APPROVE_JOIN,
    MessageTypes.REJECT_JOIN,
    MessageTypes.PLAYBACK_ACTION,
    MessageTypes.BUFFER_READY,
    MessageTypes.KICK_USER,
    MessageTypes.TRANSFER_HOST,
    MessageTypes.PING,
    MessageTypes.REQUEST_SYNC,
    MessageTypes.RECONNECT,
    MessageTypes.SUGGEST_TRACK,
    MessageTypes.APPROVE_SUGGESTION,
    MessageTypes.REJECT_SUGGESTION,
    MessageTypes.ROOM_SETTINGS,
    MessageTypes.GUEST_ACTION,
    MessageTypes.PREVIEW_ROOM,
    MessageTypes.ROOM_PREVIEW,
    MessageTypes.OFFER_SOUND,
    MessageTypes.SOUND_OFFERED,
    MessageTypes.SOUNDS,
    MessageTypes.ROOM_CREATED,
    MessageTypes.JOIN_REQUEST,
    MessageTypes.JOIN_APPROVED,
    MessageTypes.JOIN_REJECTED,
    MessageTypes.USER_JOINED,
    MessageTypes.USER_LEFT,
    MessageTypes.SYNC_PLAYBACK,
    MessageTypes.BUFFER_WAIT,
    MessageTypes.BUFFER_COMPLETE,
    MessageTypes.ERROR,
    MessageTypes.PONG,
    MessageTypes.HOST_CHANGED,
    MessageTypes.KICKED,
    MessageTypes.SYNC_STATE,
    MessageTypes.RECONNECTED,
    MessageTypes.USER_RECONNECTED,
    MessageTypes.USER_DISCONNECTED,
    MessageTypes.SUGGESTION_RECEIVED,
    MessageTypes.SUGGESTION_APPROVED,
    MessageTypes.SUGGESTION_REJECTED,
    MessageTypes.CLIENT_CAPABILITIES,
    MessageTypes.SERVER_CAPABILITIES,
    MessageTypes.ACK,
    MessageTypes.SERVER_RESTARTING,
    MessageTypes.SUGGESTION_SUBMITTED,
)

internal val payloadlessMessageTypes: Set<String> = setOf(
    MessageTypes.REQUEST_SYNC,
    MessageTypes.ACK,
)
