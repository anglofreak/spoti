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
 * Derived from Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/network/PortableMessageCodec.kt
 * and ListenTogetherMessageCodec.kt), Copyright (C) 2026 Metrolist Project,
 * GNU General Public License version 3 (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import okio.Buffer
import okio.GzipSink
import okio.buffer

/**
 * Hand-written protobuf3 codec for Listen together wire frames. Uses okio without pulling in
 * protobuf runtime libraries, enforces envelope and payload size limits, and skips unknown fields
 * and unknown message types as required by server/PROTOCOL.md.
 */
class RoomCodec(
    var compressionEnabled: Boolean = false,
) {
    companion object {
        const val MAX_ENVELOPE_BYTES = 256 * 1024
        const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024
    }

    /** Encodes [payload] into a wire Envelope frame for [msgType] and [requestId]. */
    fun encode(
        msgType: String,
        payload: Any? = null,
        requestId: Long = 0L,
    ): ByteArray {
        require(msgType in knownMessageTypes) { "Unsupported room message type: $msgType" }
        require(payloadMatchesMessageType(msgType, payload)) { "Invalid room payload: $msgType" }
        var bytes = payload?.let(::encodePayload) ?: byteArrayOf()
        require(bytes.size <= MAX_PAYLOAD_BYTES) { "Room payload exceeds the size limit" }
        var compressed = false
        if (compressionEnabled && bytes.size > 100) {
            val gzip = compressRoomPayload(bytes)
            if (gzip.size < bytes.size) {
                bytes = gzip
                compressed = true
            }
        }
        return protoMessage {
            string(1, msgType)
            bytes(2, bytes)
            bool(3, compressed)
            long(4, requestId)
        }.also { require(it.size <= MAX_ENVELOPE_BYTES) { "Room envelope exceeds the size limit" } }
    }

    /** Decodes and decompresses a wire Envelope frame, validating UTF-8 and size limits. */
    fun decodeEnvelope(data: ByteArray): RoomEnvelope {
        require(data.size <= MAX_ENVELOPE_BYTES) { "Room envelope exceeds the size limit" }
        val envelope = ProtoFields(data)
        val type = envelope.string(1)
        require(type.isNotEmpty()) { "Missing room message type" }
        val encoded = envelope.bytes(2)
        val payload = if (envelope.bool(3)) decompressRoomPayload(encoded, MAX_PAYLOAD_BYTES) else encoded
        require(payload.size <= MAX_PAYLOAD_BYTES) { "Room payload exceeds the size limit" }
        return RoomEnvelope(type, payload, envelope.long(4))
    }

    fun decode(data: ByteArray): Pair<String, ByteArray> = decodeEnvelope(data).let { it.type to it.payload }

    /**
     * Decodes [payloadBytes] for [msgType]. Unknown message types return null so newer server
     * messages are skipped safely without breaking older apps.
     */
    fun decodePayload(
        msgType: String,
        payloadBytes: ByteArray,
    ): Any? {
        require(payloadBytes.size <= MAX_PAYLOAD_BYTES) { "Room payload exceeds the size limit" }
        if (msgType !in knownMessageTypes) return null
        if (payloadBytes.isEmpty() && msgType in payloadlessMessageTypes) return null
        val f = ProtoFields(payloadBytes)
        return when (msgType) {
            MessageTypes.CREATE_ROOM -> CreateRoomPayload(f.string(1), f.optionalString(100))

            MessageTypes.JOIN_ROOM -> JoinRoomPayload(f.string(1), f.string(2), f.optionalString(100))

            MessageTypes.PREVIEW_ROOM -> PreviewRoomPayload(f.string(1))

            MessageTypes.ROOM_PREVIEW -> RoomPreviewPayload(f.string(1), f.string(2), f.optionalString(3), f.long(4).toInt())

            MessageTypes.OFFER_SOUND -> OfferSoundPayload(f.string(1), f.long(2), f.string(3))

            MessageTypes.SOUND_OFFERED -> SoundOfferedPayload(f.string(1), f.string(2), f.string(3))

            MessageTypes.SOUNDS -> SoundsPayload(f.repeated(1).map { it.sound() })

            MessageTypes.LEAVE_ROOM -> LeaveRoomPayload(endForAll = f.bool(100))

            MessageTypes.APPROVE_JOIN -> ApproveJoinPayload(f.string(1))

            MessageTypes.REJECT_JOIN -> RejectJoinPayload(f.string(1), f.optionalString(2))

            MessageTypes.PLAYBACK_ACTION, MessageTypes.SYNC_PLAYBACK -> PlaybackActionPayload(
                action = f.string(1),
                trackId = f.optionalString(2),
                position = f.long(3),
                trackInfo = f.nested(4)?.track(),
                insertNext = f.bool(5).takeIf { it },
                queue = f.repeated(6).map { it.track() },
                queueTitle = f.optionalString(7),
                volume = f.float(8),
                serverTime = f.long(9).takeIf { it > 0 },
                revision = f.long(10),
                capturedAtServerTime = f.long(11).takeIf { it > 0 },
                replaceQueue = f.bool(12),
                originUserId = f.optionalString(13),
                hostSequence = f.long(14),
            )

            MessageTypes.BUFFER_READY -> BufferReadyPayload(f.string(1), f.long(2))

            MessageTypes.KICK_USER -> KickUserPayload(f.string(1), f.optionalString(2))

            MessageTypes.TRANSFER_HOST -> TransferHostPayload(f.string(1))

            MessageTypes.PING -> PingPayload(
                clientTime = f.long(1),
                sequence = f.long(2),
                hasPosition = f.bool(3),
                trackId = f.optionalString(4),
                position = f.long(5),
                positionCapturedAtServerTime = f.long(6),
                hasStateHash = f.bool(7),
                stateHash = f.long(8) and 0xFFFF_FFFFL,
            )

            MessageTypes.RECONNECT -> ReconnectPayload(f.string(1))

            MessageTypes.SUGGEST_TRACK -> SuggestTrackPayload(f.nested(1).orEmpty().track())

            MessageTypes.APPROVE_SUGGESTION -> ApproveSuggestionPayload(
                suggestionId = f.string(1),
                placed = f.bool(100),
            )

            MessageTypes.REJECT_SUGGESTION -> RejectSuggestionPayload(f.string(1), f.optionalString(2))

            MessageTypes.ROOM_SETTINGS -> RoomSettingsPayload(settings = f.nested(1)?.roomSettings())

            MessageTypes.GUEST_ACTION -> GuestActionPayload(
                action = f.string(1),
                trackId = f.optionalString(2),
                position = f.long(3),
                beforeId = f.optionalString(4),
                userId = f.optionalString(5),
                username = f.optionalString(6),
            )

            MessageTypes.ROOM_CREATED -> RoomCreatedPayload(f.string(1), f.string(2), f.string(3)).also {
                require(it.roomCode.isNotBlank() && it.userId.isNotBlank() && it.sessionToken.isNotBlank()) {
                    "Missing room identifiers"
                }
            }

            MessageTypes.JOIN_REQUEST -> JoinRequestPayload(
                userId = f.string(1),
                username = f.string(2),
                removedBefore = f.bool(100),
                picture = f.optionalString(101),
            )

            MessageTypes.JOIN_APPROVED -> JoinApprovedPayload(
                roomCode = f.string(1),
                userId = f.string(2),
                sessionToken = f.string(3),
                state = requireNotNull(f.nested(4)) { "Missing room state" }.room(),
            ).also {
                require(it.sessionToken.isNotBlank()) { "Missing room session token" }
                validateRoomResponse(it.roomCode, it.userId, it.state)
            }

            MessageTypes.JOIN_REJECTED -> JoinRejectedPayload(
                reason = f.string(1),
                code = f.optionalString(100),
            )

            MessageTypes.USER_JOINED -> UserJoinedPayload(f.string(1), f.string(2), f.optionalString(100))

            MessageTypes.USER_LEFT -> UserLeftPayload(f.string(1), f.string(2))

            MessageTypes.BUFFER_WAIT -> BufferWaitPayload(f.string(1), f.strings(2))

            MessageTypes.BUFFER_COMPLETE -> BufferCompletePayload(f.string(1))

            MessageTypes.ERROR -> ErrorPayload(
                code = f.string(1),
                message = f.string(2),
                retryAfterMs = f.long(100),
            )

            MessageTypes.PONG -> PongPayload(
                clientTime = f.long(1),
                serverReceiveTime = f.long(2),
                serverSendTime = f.long(3),
                sequence = f.long(4),
                driftValid = f.bool(5),
                driftMs = f.long(6),
                stateMismatch = f.bool(7),
            )

            MessageTypes.HOST_CHANGED -> HostChangedPayload(
                newHostId = f.string(1),
                newHostName = f.string(2),
                temporary = f.bool(100),
            )

            MessageTypes.KICKED -> KickedPayload(
                reason = f.string(1),
                code = f.optionalString(100),
            )

            MessageTypes.SYNC_STATE -> SyncStatePayload(
                currentTrack = f.nested(1)?.track(),
                isPlaying = f.bool(2),
                position = f.long(3),
                lastUpdate = f.long(4),
                queue = f.repeated(5).map { it.track() },
                volume = f.float(6),
                revision = f.long(7),
                queueTitle = f.optionalString(8),
            )

            MessageTypes.RECONNECTED -> ReconnectedPayload(
                roomCode = f.string(1),
                userId = f.string(2),
                state = requireNotNull(f.nested(3)) { "Missing room state" }.room(),
                isHost = f.bool(4),
            ).also {
                validateRoomResponse(it.roomCode, it.userId, it.state)
            }

            MessageTypes.USER_RECONNECTED -> UserReconnectedPayload(f.string(1), f.string(2))

            MessageTypes.USER_DISCONNECTED -> UserDisconnectedPayload(f.string(1), f.string(2))

            MessageTypes.SUGGESTION_RECEIVED -> SuggestionReceivedPayload(
                suggestionId = f.string(1),
                fromUserId = f.string(2),
                fromUsername = f.string(3),
                trackInfo = f.nested(4).orEmpty().track(),
            )

            MessageTypes.SUGGESTION_APPROVED -> SuggestionApprovedPayload(
                suggestionId = f.string(1),
                trackInfo = f.nested(2).orEmpty().track(),
            )

            MessageTypes.SUGGESTION_REJECTED -> SuggestionRejectedPayload(f.string(1), f.optionalString(2))

            MessageTypes.CLIENT_CAPABILITIES -> ClientCapabilities(
                supportsProtobuf = f.bool(1),
                supportsCompression = f.bool(2),
                clientVersion = f.string(3),
                features = f.strings(4),
                protocol = f.long(100).toInt(),
                guestOnly = f.bool(101),
            )

            MessageTypes.SERVER_CAPABILITIES -> ServerCapabilities(
                supportsProtobuf = f.bool(1),
                supportsCompression = f.bool(2),
                serverVersion = f.string(3),
                features = f.strings(4),
                canHost = f.bool(5),
            )

            MessageTypes.SERVER_RESTARTING -> ServerRestartingPayload(f.long(1), f.optionalString(2))

            MessageTypes.SUGGESTION_SUBMITTED -> SuggestionSubmittedPayload(
                suggestionId = f.string(1),
                trackInfo = f.nested(2).orEmpty().track(),
            )

            else -> null
        }.also(::validatePlaybackPayload)
    }

    private fun encodePayload(payload: Any): ByteArray =
        protoMessage {
            when (payload) {
                is CreateRoomPayload -> {
                    string(1, payload.username)
                    string(100, payload.picture)
                }

                is JoinRoomPayload -> {
                    string(1, payload.roomCode)
                    string(2, payload.username)
                    string(100, payload.picture)
                }

                is PreviewRoomPayload -> string(1, payload.roomCode)

                is RoomPreviewPayload -> {
                    string(1, payload.roomCode)
                    string(2, payload.hostName)
                    string(3, payload.hostPicture)
                    long(4, payload.people.toLong())
                }

                is OfferSoundPayload -> {
                    string(1, payload.trackId)
                    long(2, payload.size)
                    string(3, payload.mime)
                }

                is SoundOfferedPayload -> {
                    string(1, payload.trackId)
                    string(2, payload.soundId)
                    string(3, payload.key)
                }

                is SoundsPayload -> payload.sounds.forEach { nested(1, encodeSound(it)) }

                is LeaveRoomPayload -> bool(100, payload.endForAll)

                is ApproveJoinPayload -> string(1, payload.userId)

                is RejectJoinPayload -> {
                    string(1, payload.userId)
                    string(2, payload.reason)
                }

                is PlaybackActionPayload -> {
                    string(1, payload.action)
                    string(2, payload.trackId)
                    long(3, payload.position ?: 0L)
                    payload.trackInfo?.let { nested(4, encodeTrack(it)) }
                    bool(5, payload.insertNext == true)
                    payload.queue?.forEach { nested(6, encodeTrack(it)) }
                    string(7, payload.queueTitle)
                    float(8, payload.volume ?: 0f)
                    long(9, payload.serverTime ?: 0L)
                    long(10, payload.revision)
                    long(11, payload.capturedAtServerTime ?: 0L)
                    bool(12, payload.replaceQueue)
                    string(13, payload.originUserId)
                    long(14, payload.hostSequence)
                }

                is PingPayload -> {
                    long(1, payload.clientTime)
                    long(2, payload.sequence)
                    bool(3, payload.hasPosition)
                    string(4, payload.trackId)
                    long(5, payload.position)
                    long(6, payload.positionCapturedAtServerTime)
                    bool(7, payload.hasStateHash)
                    long(8, payload.stateHash and 0xFFFF_FFFFL)
                }

                is BufferReadyPayload -> {
                    string(1, payload.trackId)
                    long(2, payload.trackRevision)
                }

                is KickUserPayload -> {
                    string(1, payload.userId)
                    string(2, payload.reason)
                }

                is TransferHostPayload -> string(1, payload.newHostId)

                is SuggestTrackPayload -> nested(1, encodeTrack(payload.trackInfo))

                is ApproveSuggestionPayload -> {
                    string(1, payload.suggestionId)
                    bool(100, payload.placed)
                }

                is RejectSuggestionPayload -> {
                    string(1, payload.suggestionId)
                    string(2, payload.reason)
                }

                is ReconnectPayload -> string(1, payload.sessionToken)

                is ClientCapabilities -> {
                    bool(1, payload.supportsProtobuf)
                    bool(2, payload.supportsCompression)
                    string(3, payload.clientVersion)
                    payload.features.forEach { string(4, it) }
                    long(100, payload.protocol.toLong())
                    bool(101, payload.guestOnly)
                }

                is ServerCapabilities -> {
                    bool(1, payload.supportsProtobuf)
                    bool(2, payload.supportsCompression)
                    string(3, payload.serverVersion)
                    payload.features.forEach { string(4, it) }
                    bool(5, payload.canHost)
                }

                is ServerRestartingPayload -> {
                    long(1, payload.etaMs)
                    string(2, payload.reason)
                }

                is SuggestionSubmittedPayload -> {
                    string(1, payload.suggestionId)
                    nested(2, encodeTrack(payload.trackInfo))
                }

                is RoomSettingsPayload -> payload.settings?.let { nested(1, encodeSettings(it)) }

                is GuestActionPayload -> {
                    string(1, payload.action)
                    string(2, payload.trackId)
                    long(3, payload.position)
                    string(4, payload.beforeId)
                    string(5, payload.userId)
                    string(6, payload.username)
                }

                is RoomCreatedPayload -> {
                    string(1, payload.roomCode)
                    string(2, payload.userId)
                    string(3, payload.sessionToken)
                }

                is JoinRequestPayload -> {
                    string(1, payload.userId)
                    string(2, payload.username)
                    bool(100, payload.removedBefore)
                    string(101, payload.picture)
                }

                is JoinApprovedPayload -> {
                    string(1, payload.roomCode)
                    string(2, payload.userId)
                    string(3, payload.sessionToken)
                    nested(4, encodeRoom(payload.state))
                }

                is JoinRejectedPayload -> {
                    string(1, payload.reason)
                    string(100, payload.code)
                }

                is UserJoinedPayload -> {
                    string(1, payload.userId)
                    string(2, payload.username)
                    string(100, payload.picture)
                }

                is UserLeftPayload -> {
                    string(1, payload.userId)
                    string(2, payload.username)
                }

                is BufferWaitPayload -> {
                    string(1, payload.trackId)
                    payload.waitingFor.forEach { string(2, it) }
                }

                is BufferCompletePayload -> string(1, payload.trackId)

                is ErrorPayload -> {
                    string(1, payload.code)
                    string(2, payload.message)
                    long(100, payload.retryAfterMs)
                }

                is PongPayload -> {
                    long(1, payload.clientTime)
                    long(2, payload.serverReceiveTime)
                    long(3, payload.serverSendTime)
                    long(4, payload.sequence)
                    bool(5, payload.driftValid)
                    long(6, payload.driftMs)
                    bool(7, payload.stateMismatch)
                }

                is HostChangedPayload -> {
                    string(1, payload.newHostId)
                    string(2, payload.newHostName)
                    bool(100, payload.temporary)
                }

                is KickedPayload -> {
                    string(1, payload.reason)
                    string(100, payload.code)
                }

                is SyncStatePayload -> {
                    payload.currentTrack?.let { nested(1, encodeTrack(it)) }
                    bool(2, payload.isPlaying)
                    long(3, payload.position)
                    long(4, payload.lastUpdate)
                    payload.queue?.forEach { nested(5, encodeTrack(it)) }
                    float(6, payload.volume ?: 0f)
                    long(7, payload.revision)
                    string(8, payload.queueTitle)
                }

                is ReconnectedPayload -> {
                    string(1, payload.roomCode)
                    string(2, payload.userId)
                    nested(3, encodeRoom(payload.state))
                    bool(4, payload.isHost)
                }

                is UserReconnectedPayload -> {
                    string(1, payload.userId)
                    string(2, payload.username)
                }

                is UserDisconnectedPayload -> {
                    string(1, payload.userId)
                    string(2, payload.username)
                }

                is SuggestionReceivedPayload -> {
                    string(1, payload.suggestionId)
                    string(2, payload.fromUserId)
                    string(3, payload.fromUsername)
                    nested(4, encodeTrack(payload.trackInfo))
                }

                is SuggestionApprovedPayload -> {
                    string(1, payload.suggestionId)
                    nested(2, encodeTrack(payload.trackInfo))
                }

                is SuggestionRejectedPayload -> {
                    string(1, payload.suggestionId)
                    string(2, payload.reason)
                }

                else -> error("Unsupported room payload")
            }
        }

    private fun encodeTrack(track: TrackInfo): ByteArray =
        protoMessage {
            string(1, track.id)
            string(2, track.title)
            string(3, track.artist)
            string(4, track.album)
            long(5, track.duration)
            string(6, track.thumbnail)
            string(7, track.suggestedBy)
            string(100, track.isrc)
            long(101, track.explicit.toLong())
            string(102, track.addedBy)
        }

    private fun encodeSettings(settings: RoomSettings): ByteArray =
        protoMessage {
            bool(1, settings.guestsControl)
            bool(2, settings.openDoor)
        }

    private fun encodeSound(sound: SharedSound): ByteArray =
        protoMessage {
            string(1, sound.trackId)
            string(2, sound.soundId)
            long(3, sound.size)
            string(4, sound.mime)
        }

    private fun encodeRoom(room: RoomState): ByteArray =
        protoMessage {
            string(1, room.roomCode)
            string(2, room.hostId)
            room.users.forEach { user ->
                nested(
                    3,
                    protoMessage {
                        string(1, user.userId)
                        string(2, user.username)
                        bool(3, user.isHost)
                        bool(4, user.isConnected)
                        string(100, user.picture)
                    },
                )
            }
            room.currentTrack?.let { nested(4, encodeTrack(it)) }
            bool(5, room.isPlaying)
            long(6, room.position)
            long(7, room.lastUpdate)
            float(8, room.volume)
            room.queue.forEach { nested(9, encodeTrack(it)) }
            long(10, room.revision)
            string(11, room.queueTitle)
            room.settings?.let { nested(100, encodeSettings(it)) }
            string(101, room.ownerId)
            room.sounds.forEach { nested(102, encodeSound(it)) }
        }

    private fun ProtoFields.track(): TrackInfo =
        TrackInfo(
            id = string(1),
            title = string(2),
            artist = string(3),
            album = optionalString(4),
            duration = long(5),
            thumbnail = optionalString(6),
            suggestedBy = optionalString(7),
            isrc = optionalString(100),
            explicit = long(101).toInt(),
            addedBy = optionalString(102),
        )

    private fun ProtoFields.roomSettings(): RoomSettings =
        RoomSettings(
            guestsControl = bool(1),
            openDoor = bool(2),
        )

    private fun ProtoFields.room(): RoomState =
        RoomState(
            roomCode = string(1),
            hostId = string(2),
            users = repeated(3).map { UserInfo(it.string(1), it.string(2), it.bool(3), it.bool(4), it.optionalString(100)) },
            currentTrack = nested(4)?.track(),
            isPlaying = bool(5),
            position = long(6),
            lastUpdate = long(7),
            volume = float(8),
            queue = repeated(9).map { it.track() },
            revision = long(10),
            queueTitle = optionalString(11),
            settings = nested(100)?.roomSettings(),
            ownerId = optionalString(101),
            sounds = repeated(102).map { it.sound() },
        )

    private fun ProtoFields.sound(): SharedSound = SharedSound(string(1), string(2), long(3), string(4))
}

internal fun compressRoomPayload(data: ByteArray): ByteArray {
    val output = Buffer()
    GzipSink(output).buffer().use { it.write(data) }
    return output.readByteArray()
}

internal fun decompressRoomPayload(
    data: ByteArray,
    limit: Int,
): ByteArray {
    if (data.isEmpty()) throw IllegalArgumentException("Empty compressed room payload")
    try {
        // GZIPInputStream supports concatenated gzip members and verifies CRC/length trailers.
        return GZIPInputStream(ByteArrayInputStream(data)).use { gzip ->
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = gzip.read(chunk)
                if (read == -1) break
                total += read
                require(total <= limit) { "Compressed room payload exceeds the size limit" }
                output.write(chunk, 0, read)
            }
            output.toByteArray()
        }
    } catch (error: IllegalArgumentException) {
        throw error
    } catch (error: Exception) {
        throw IllegalArgumentException("Invalid compressed room payload", error)
    }
}

private fun protoMessage(block: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(block).buffer.readByteArray()

private class ProtoWriter {
    val buffer = Buffer()

    fun long(
        field: Int,
        value: Long,
    ) {
        if (value == 0L) return
        varint((field shl 3).toLong())
        varint(value)
    }

    fun bool(
        field: Int,
        value: Boolean,
    ) = long(field, if (value) 1L else 0L)

    fun float(
        field: Int,
        value: Float,
    ) {
        if (value.toRawBits() == 0) return
        varint(((field shl 3) or 5).toLong())
        buffer.writeIntLe(value.toRawBits())
    }

    fun string(
        field: Int,
        value: String?,
    ) {
        if (!value.isNullOrEmpty()) nested(field, value.encodeToByteArray())
    }

    fun bytes(
        field: Int,
        value: ByteArray,
    ) {
        if (value.isNotEmpty()) nested(field, value)
    }

    fun nested(
        field: Int,
        value: ByteArray,
    ) {
        varint(((field shl 3) or 2).toLong())
        varint(value.size.toLong())
        buffer.write(value)
    }

    private fun varint(value: Long) {
        var remaining = value
        while (remaining and -128L != 0L) {
            buffer.writeByte((remaining.toInt() and 127) or 128)
            remaining = remaining ushr 7
        }
        buffer.writeByte(remaining.toInt())
    }
}

private class ProtoFields(
    data: ByteArray,
) {
    private data class Field(
        val wire: Int,
        val number: Long = 0,
        val bytes: ByteArray = byteArrayOf(),
    )

    private val fields = mutableMapOf<Int, MutableList<Field>>()

    init {
        val input = Buffer().write(data)
        var fieldCount = 0
        while (!input.exhausted()) {
            require(++fieldCount <= 16_384) { "Too many protobuf fields" }
            val tag = input.varint()
            require(tag in 1..0xffffffffL && tag ushr 3 != 0L) { "Invalid protobuf field tag" }
            val wire = (tag and 7).toInt()
            val field = when (wire) {
                0 -> Field(wire, input.varint())

                1 -> {
                    require(input.size >= 8) { "Truncated protobuf fixed64" }
                    Field(wire, input.readLongLe())
                }

                2 -> {
                    val length = input.varint()
                    require(length >= 0 && length <= input.size) { "Invalid protobuf field length" }
                    Field(wire, bytes = input.readByteArray(length))
                }

                5 -> {
                    require(input.size >= 4) { "Truncated protobuf fixed32" }
                    Field(wire, input.readIntLe().toLong())
                }

                else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wire")
            }
            fields.getOrPut((tag ushr 3).toInt()) { mutableListOf() }.add(field)
        }
    }

    private fun field(
        id: Int,
        wire: Int,
    ): Field? = fields[id]?.lastOrNull()?.also { require(it.wire == wire) { "Invalid protobuf wire type" } }

    fun long(id: Int): Long = field(id, 0)?.number ?: 0L

    fun bool(id: Int): Boolean = long(id) != 0L

    fun float(id: Int): Float = Float.fromBits(field(id, 5)?.number?.toInt() ?: 0)

    fun bytes(id: Int): ByteArray = field(id, 2)?.bytes ?: byteArrayOf()

    fun string(id: Int): String = decodeUtf8(bytes(id))

    fun optionalString(id: Int): String? = string(id).takeIf { it.isNotEmpty() }

    fun strings(id: Int): List<String> = byteFields(id).map(::decodeUtf8)

    private fun decodeUtf8(bytes: ByteArray): String =
        try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("Invalid UTF-8 in protobuf string", error)
        }

    fun repeated(id: Int): List<ProtoFields> = byteFields(id).map(::ProtoFields)

    fun nested(id: Int): ProtoFields? =
        fields[id]?.let { ProtoFields(Buffer().apply { byteFields(id).forEach { write(it) } }.readByteArray()) }

    private fun byteFields(id: Int): List<ByteArray> =
        fields[id].orEmpty().map {
            require(it.wire == 2) { "Invalid protobuf wire type" }
            it.bytes
        }
}

private fun ProtoFields?.orEmpty(): ProtoFields = this ?: ProtoFields(byteArrayOf())

private fun Buffer.varint(): Long {
    var value = 0L
    for (index in 0..9) {
        require(!exhausted()) { "Truncated protobuf varint" }
        val byte = readByte().toInt() and 255
        require(index < 9 || byte <= 1) { "Overflowing protobuf varint" }
        value = value or ((byte and 127).toLong() shl (index * 7))
        if (byte and 128 == 0) return value
    }
    throw IllegalArgumentException("Invalid protobuf varint")
}
