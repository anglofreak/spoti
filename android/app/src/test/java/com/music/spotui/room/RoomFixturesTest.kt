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

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Verifies RoomCodec and RoomRules byte-for-byte against server/fixtures/fixtures.json, generated
 * with protoc and shared by the server, desktop and phone clients.
 */
class RoomFixturesTest {
    private val codec = RoomCodec()

    private fun loadFixtures(): JSONObject {
        val candidates = listOf(
            File("../server/fixtures/fixtures.json"),
            File("../../server/fixtures/fixtures.json"),
            File("server/fixtures/fixtures.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate server/fixtures/fixtures.json from ${File(".").absolutePath}")
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test
    fun `all wire messages encode and decode byte for byte`() {
        val messages = loadFixtures().getJSONArray("messages")
        assertTrue("Expected fixture messages", messages.length() >= 40)
        for (i in 0 until messages.length()) {
            val entry = messages.getJSONObject(i)
            val name = entry.getString("name")
            val type = entry.getString("type")
            val requestId = parseUnsignedLong(entry.get("request_id"))
            val expectedJson = entry.getJSONObject("json")
            val expectedBytes = hexToBytes(entry.getString("frame"))
            val payload = jsonToPayload(type, expectedJson)

            // Verify encoding matches protoc byte-for-byte.
            val encoded = codec.encode(type, payload, requestId)
            assertArrayEquals("Encode mismatch for [$name] ($type)", expectedBytes, encoded)

            // Verify decoding restores the exact fields and request ID.
            val env = codec.decodeEnvelope(expectedBytes)
            assertEquals("Type mismatch for [$name]", type, env.type)
            assertEquals("Request ID mismatch for [$name]", requestId, env.requestId)
            val decoded = codec.decodePayload(env.type, env.payload)
            assertEquals("Decode mismatch for [$name] ($type)", payloadToCanonicalJson(type, decoded), expectedJson.toString())
        }
    }

    @Test
    fun `compressed fixtures decode including multi member gzip`() {
        val compressed = loadFixtures().getJSONArray("compressed")
        assertTrue(compressed.length() >= 2)
        for (i in 0 until compressed.length()) {
            val entry = compressed.getJSONObject(i)
            val name = entry.getString("name")
            val type = entry.getString("type")
            val requestId = parseUnsignedLong(entry.get("request_id"))
            val expectedJson = entry.getJSONObject("json")
            val bytes = hexToBytes(entry.getString("frame"))

            val env = codec.decodeEnvelope(bytes)
            assertEquals("Type mismatch for [$name]", type, env.type)
            assertEquals("Request ID mismatch for [$name]", requestId, env.requestId)
            val decoded = codec.decodePayload(env.type, env.payload)
            assertEquals("Compressed decode mismatch for [$name]", payloadToCanonicalJson(type, decoded), expectedJson.toString())
        }
    }

    @Test
    fun `forward compatibility fixtures ignore unknown fields and keep last scalar`() {
        val later = loadFixtures().getJSONArray("later")
        assertTrue(later.length() >= 3)
        for (i in 0 until later.length()) {
            val entry = later.getJSONObject(i)
            val name = entry.getString("name")
            val type = entry.getString("type")
            val requestId = parseUnsignedLong(entry.get("request_id"))
            val expectedJson = entry.getJSONObject("json")
            val bytes = hexToBytes(entry.getString("frame"))

            val env = codec.decodeEnvelope(bytes)
            assertEquals(type, env.type)
            assertEquals(requestId, env.requestId)
            val decoded = codec.decodePayload(env.type, env.payload)
            assertEquals("Forward-compat mismatch for [$name]", payloadToCanonicalJson(type, decoded), expectedJson.toString())
        }
    }

    @Test
    fun `damaged fixtures are rejected cleanly`() {
        val damaged = loadFixtures().getJSONArray("damaged")
        assertTrue(damaged.length() >= 9)
        for (i in 0 until damaged.length()) {
            val entry = damaged.getJSONObject(i)
            val name = entry.getString("name")
            val bytes = hexToBytes(entry.getString("frame"))
            try {
                val env = codec.decodeEnvelope(bytes)
                codec.decodePayload(env.type, env.payload)
                fail("Expected refusal for damaged fixture [$name]")
            } catch (_: IllegalArgumentException) {
                // Expected orderly refusal.
            }
        }
    }

    @Test
    fun `name cleaning matches fixtures and Malayalam final letter rule`() {
        val names = loadFixtures().getJSONArray("names")
        assertTrue(names.length() >= 20)
        for (i in 0 until names.length()) {
            val entry = names.getJSONObject(i)
            assertEquals(
                "Name clean mismatch at index $i",
                entry.getString("out"),
                RoomRules.cleanName(entry.getString("in")),
            )
        }
        // Updated PROTOCOL.md §7 rule 3: U+200D directly after U+0D4D stays at end of word.
        val malayalam = "രാജന്\u200d"
        assertEquals(malayalam, RoomRules.cleanName(malayalam))
        assertEquals("$malayalam.", RoomRules.cleanName("$malayalam."))
    }

    @Test
    fun `text cleaning matches fixtures`() {
        val texts = loadFixtures().getJSONArray("texts")
        assertTrue(texts.length() >= 5)
        for (i in 0 until texts.length()) {
            val entry = texts.getJSONObject(i)
            assertEquals(
                "Text clean mismatch at index $i",
                entry.getString("out"),
                RoomRules.cleanText(entry.getString("in")),
            )
        }
    }

    @Test
    fun `picture allowlist matches fixtures`() {
        val pictures = loadFixtures().getJSONArray("pictures")
        assertTrue(pictures.length() >= 15)
        for (i in 0 until pictures.length()) {
            val entry = pictures.getJSONObject(i)
            val address = entry.getString("address")
            assertEquals(
                "Picture check mismatch for [$address]",
                entry.getBoolean("allowed"),
                RoomRules.pictureAllowed(address),
            )
        }
    }

    @Test
    fun `state hash matches fixtures`() {
        val cases = loadFixtures().getJSONArray("state_hash")
        assertTrue(cases.length() >= 4)
        for (i in 0 until cases.length()) {
            val entry = cases.getJSONObject(i)
            val current = if (entry.isNull("current")) null else entry.getString("current")
            val queueJson = entry.getJSONArray("queue")
            val queue = List(queueJson.length()) { queueJson.getString(it) }
            assertEquals(
                "State hash mismatch at index $i",
                entry.getLong("hash"),
                roomStateHash(current, queue),
            )
        }
    }

    @Test
    fun `song cost matches fixtures`() {
        val cases = loadFixtures().getJSONArray("song_cost")
        assertTrue(cases.length() >= 3)
        for (i in 0 until cases.length()) {
            val entry = cases.getJSONObject(i)
            val track = jsonToTrack(entry.getJSONObject("song"))
            assertEquals(
                "Song cost mismatch at index $i",
                entry.getInt("cost"),
                RoomRules.songCost(track),
            )
        }
    }

    // ---- JSON <-> Payload fixture converters ----

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun parseUnsignedLong(value: Any): Long =
        when (value) {
            is Number -> value.toLong()
            is String -> java.lang.Long.parseUnsignedLong(value)
            else -> error("Unexpected unsigned integer: $value")
        }

    private fun parseSignedLong(value: Any): Long =
        when (value) {
            is Number -> value.toLong()
            is String -> value.toLong()
            else -> error("Unexpected signed integer: $value")
        }

    private fun JSONObject.optSignedLong(key: String, default: Long = 0L): Long =
        if (has(key) && !isNull(key)) parseSignedLong(get(key)) else default

    private fun JSONObject.optUnsignedLong(key: String, default: Long = 0L): Long =
        if (has(key) && !isNull(key)) parseUnsignedLong(get(key)) else default

    private fun JSONObject.optNonEmptyString(key: String): String? =
        if (has(key) && !isNull(key)) getString(key).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.optStringList(key: String): List<String> {
        if (!has(key) || isNull(key)) return emptyList()
        val arr = getJSONArray(key)
        return List(arr.length()) { arr.getString(it) }
    }

    private fun jsonToTrack(obj: JSONObject): TrackInfo =
        TrackInfo(
            id = obj.optString("id", ""),
            title = obj.optString("title", ""),
            artist = obj.optString("artist", ""),
            album = obj.optNonEmptyString("album"),
            duration = obj.optSignedLong("duration"),
            thumbnail = obj.optNonEmptyString("thumbnail"),
            suggestedBy = obj.optNonEmptyString("suggested_by"),
            isrc = obj.optNonEmptyString("isrc"),
            explicit = obj.optInt("explicit", 0),
            addedBy = obj.optNonEmptyString("added_by"),
        )

    private fun jsonToSettings(obj: JSONObject): RoomSettings =
        RoomSettings(
            guestsControl = obj.optBoolean("guests_control", false),
            openDoor = obj.optBoolean("open_door", false),
        )

    private fun jsonToSounds(obj: JSONObject): List<SharedSound> {
        val sounds = obj.optJSONArray("sounds") ?: return emptyList()
        return List(sounds.length()) { i ->
            val s = sounds.getJSONObject(i)
            SharedSound(s.optString("track_id", ""), s.optString("sound_id", ""), s.optSignedLong("size"), s.optString("mime", ""))
        }
    }

    private fun jsonToRoomState(obj: JSONObject): RoomState {
        val usersArr = obj.optJSONArray("users")
        val users = if (usersArr != null) {
            List(usersArr.length()) { i ->
                val u = usersArr.getJSONObject(i)
                UserInfo(
                    userId = u.optString("user_id", ""),
                    username = u.optString("username", ""),
                    isHost = u.optBoolean("is_host", false),
                    isConnected = u.optBoolean("is_connected", false),
                    picture = u.optNonEmptyString("picture"),
                )
            }
        } else {
            emptyList()
        }
        val queueArr = obj.optJSONArray("queue")
        val queue = if (queueArr != null) {
            List(queueArr.length()) { jsonToTrack(queueArr.getJSONObject(it)) }
        } else {
            emptyList()
        }
        return RoomState(
            roomCode = obj.optString("room_code", ""),
            hostId = obj.optString("host_id", ""),
            users = users,
            currentTrack = obj.optJSONObject("current_track")?.let(::jsonToTrack),
            isPlaying = obj.optBoolean("is_playing", false),
            position = obj.optSignedLong("position"),
            lastUpdate = obj.optSignedLong("last_update"),
            volume = obj.optDouble("volume", 0.0).toFloat(),
            queue = queue,
            revision = obj.optUnsignedLong("revision"),
            queueTitle = obj.optNonEmptyString("queue_title"),
            settings = obj.optJSONObject("settings")?.let(::jsonToSettings),
            ownerId = obj.optNonEmptyString("owner_id"),
            sounds = jsonToSounds(obj),
        )
    }

    private fun jsonToPayload(type: String, j: JSONObject): Any? =
        when (type) {
            MessageTypes.ACK, MessageTypes.REQUEST_SYNC -> null
            MessageTypes.CREATE_ROOM -> CreateRoomPayload(j.optString("username", ""), j.optNonEmptyString("picture"))
            MessageTypes.JOIN_ROOM -> JoinRoomPayload(j.optString("room_code", ""), j.optString("username", ""), j.optNonEmptyString("picture"))
            MessageTypes.PREVIEW_ROOM -> PreviewRoomPayload(j.optString("room_code", ""))
            MessageTypes.ROOM_PREVIEW -> RoomPreviewPayload(
                roomCode = j.optString("room_code", ""),
                hostName = j.optString("host_name", ""),
                hostPicture = j.optNonEmptyString("host_picture"),
                people = j.optInt("people", 0),
            )
            MessageTypes.OFFER_SOUND -> OfferSoundPayload(j.optString("track_id", ""), j.optSignedLong("size"), j.optString("mime", ""))
            MessageTypes.SOUND_OFFERED -> SoundOfferedPayload(j.optString("track_id", ""), j.optString("sound_id", ""), j.optString("key", ""))
            MessageTypes.SOUNDS -> SoundsPayload(jsonToSounds(j))
            MessageTypes.LEAVE_ROOM -> LeaveRoomPayload(j.optBoolean("end_for_all", false))
            MessageTypes.APPROVE_JOIN -> ApproveJoinPayload(j.optString("user_id", ""))
            MessageTypes.REJECT_JOIN -> RejectJoinPayload(j.optString("user_id", ""), j.optNonEmptyString("reason"))
            MessageTypes.PLAYBACK_ACTION, MessageTypes.SYNC_PLAYBACK -> {
                val q = j.optJSONArray("queue")
                PlaybackActionPayload(
                    action = j.optString("action", ""),
                    trackId = j.optNonEmptyString("track_id"),
                    position = j.optSignedLong("position"),
                    trackInfo = j.optJSONObject("track_info")?.let(::jsonToTrack),
                    insertNext = if (j.optBoolean("insert_next", false)) true else null,
                    queue = if (q != null) List(q.length()) { jsonToTrack(q.getJSONObject(it)) } else emptyList(),
                    queueTitle = j.optNonEmptyString("queue_title"),
                    volume = j.optDouble("volume", 0.0).toFloat(),
                    serverTime = j.optSignedLong("server_time").takeIf { it > 0 },
                    revision = j.optUnsignedLong("revision"),
                    capturedAtServerTime = j.optSignedLong("captured_at_server_time").takeIf { it > 0 },
                    replaceQueue = j.optBoolean("replace_queue", false),
                    originUserId = j.optNonEmptyString("origin_user_id"),
                    hostSequence = j.optUnsignedLong("host_sequence"),
                )
            }
            MessageTypes.BUFFER_READY -> BufferReadyPayload(j.optString("track_id", ""), j.optUnsignedLong("track_revision"))
            MessageTypes.KICK_USER -> KickUserPayload(j.optString("user_id", ""), j.optNonEmptyString("reason"))
            MessageTypes.TRANSFER_HOST -> TransferHostPayload(j.optString("new_host_id", ""))
            MessageTypes.PING -> PingPayload(
                clientTime = j.optSignedLong("client_time"),
                sequence = j.optUnsignedLong("sequence"),
                hasPosition = j.optBoolean("has_position", false),
                trackId = j.optNonEmptyString("track_id"),
                position = j.optSignedLong("position"),
                positionCapturedAtServerTime = j.optSignedLong("position_captured_at_server_time"),
                hasStateHash = j.optBoolean("has_state_hash", false),
                stateHash = j.optUnsignedLong("state_hash") and 0xFFFF_FFFFL,
            )
            MessageTypes.RECONNECT -> ReconnectPayload(j.optString("session_token", ""))
            MessageTypes.SUGGEST_TRACK -> SuggestTrackPayload(jsonToTrack(j.getJSONObject("track_info")))
            MessageTypes.APPROVE_SUGGESTION -> ApproveSuggestionPayload(
                suggestionId = j.optString("suggestion_id", ""),
                placed = j.optBoolean("placed", false),
            )
            MessageTypes.REJECT_SUGGESTION -> RejectSuggestionPayload(j.optString("suggestion_id", ""), j.optNonEmptyString("reason"))
            MessageTypes.ROOM_SETTINGS -> RoomSettingsPayload(j.optJSONObject("settings")?.let(::jsonToSettings))
            MessageTypes.GUEST_ACTION -> GuestActionPayload(
                action = j.optString("action", ""),
                trackId = j.optNonEmptyString("track_id"),
                position = j.optSignedLong("position"),
                beforeId = j.optNonEmptyString("before_id"),
                userId = j.optNonEmptyString("user_id"),
                username = j.optNonEmptyString("username"),
            )
            MessageTypes.ROOM_CREATED -> RoomCreatedPayload(
                roomCode = j.optString("room_code", ""),
                userId = j.optString("user_id", ""),
                sessionToken = j.optString("session_token", ""),
            )
            MessageTypes.JOIN_REQUEST -> JoinRequestPayload(
                userId = j.optString("user_id", ""),
                username = j.optString("username", ""),
                removedBefore = j.optBoolean("removed_before", false),
                picture = j.optNonEmptyString("picture"),
            )
            MessageTypes.JOIN_APPROVED -> JoinApprovedPayload(
                roomCode = j.optString("room_code", ""),
                userId = j.optString("user_id", ""),
                sessionToken = j.optString("session_token", ""),
                state = jsonToRoomState(j.getJSONObject("state")),
            )
            MessageTypes.JOIN_REJECTED -> JoinRejectedPayload(j.optString("reason", ""), j.optNonEmptyString("code"))
            MessageTypes.USER_JOINED -> UserJoinedPayload(j.optString("user_id", ""), j.optString("username", ""), j.optNonEmptyString("picture"))
            MessageTypes.USER_LEFT -> UserLeftPayload(j.optString("user_id", ""), j.optString("username", ""))
            MessageTypes.BUFFER_WAIT -> BufferWaitPayload(j.optString("track_id", ""), j.optStringList("waiting_for"))
            MessageTypes.BUFFER_COMPLETE -> BufferCompletePayload(j.optString("track_id", ""))
            MessageTypes.ERROR -> ErrorPayload(j.optString("code", ""), j.optString("message", ""), j.optSignedLong("retry_after_ms"))
            MessageTypes.PONG -> PongPayload(
                clientTime = j.optSignedLong("client_time"),
                serverReceiveTime = j.optSignedLong("server_receive_time"),
                serverSendTime = j.optSignedLong("server_send_time"),
                sequence = j.optUnsignedLong("sequence"),
                driftValid = j.optBoolean("drift_valid", false),
                driftMs = j.optSignedLong("drift_ms"),
                stateMismatch = j.optBoolean("state_mismatch", false),
            )
            MessageTypes.HOST_CHANGED -> HostChangedPayload(
                newHostId = j.optString("new_host_id", ""),
                newHostName = j.optString("new_host_name", ""),
                temporary = j.optBoolean("temporary", false),
            )
            MessageTypes.KICKED -> KickedPayload(j.optString("reason", ""), j.optNonEmptyString("code"))
            MessageTypes.SYNC_STATE -> {
                val q = j.optJSONArray("queue")
                SyncStatePayload(
                    currentTrack = j.optJSONObject("current_track")?.let(::jsonToTrack),
                    isPlaying = j.optBoolean("is_playing", false),
                    position = j.optSignedLong("position"),
                    lastUpdate = j.optSignedLong("last_update"),
                    queue = if (q != null) List(q.length()) { jsonToTrack(q.getJSONObject(it)) } else emptyList(),
                    volume = j.optDouble("volume", 0.0).toFloat(),
                    revision = j.optUnsignedLong("revision"),
                    queueTitle = j.optNonEmptyString("queue_title"),
                )
            }
            MessageTypes.RECONNECTED -> ReconnectedPayload(
                roomCode = j.optString("room_code", ""),
                userId = j.optString("user_id", ""),
                state = jsonToRoomState(j.getJSONObject("state")),
                isHost = j.optBoolean("is_host", false),
            )
            MessageTypes.USER_RECONNECTED -> UserReconnectedPayload(j.optString("user_id", ""), j.optString("username", ""))
            MessageTypes.USER_DISCONNECTED -> UserDisconnectedPayload(j.optString("user_id", ""), j.optString("username", ""))
            MessageTypes.SUGGESTION_RECEIVED -> SuggestionReceivedPayload(
                suggestionId = j.optString("suggestion_id", ""),
                fromUserId = j.optString("from_user_id", ""),
                fromUsername = j.optString("from_username", ""),
                trackInfo = jsonToTrack(j.getJSONObject("track_info")),
            )
            MessageTypes.SUGGESTION_APPROVED -> SuggestionApprovedPayload(
                suggestionId = j.optString("suggestion_id", ""),
                trackInfo = jsonToTrack(j.getJSONObject("track_info")),
            )
            MessageTypes.SUGGESTION_REJECTED -> SuggestionRejectedPayload(j.optString("suggestion_id", ""), j.optNonEmptyString("reason"))
            MessageTypes.CLIENT_CAPABILITIES -> ClientCapabilities(
                supportsProtobuf = j.optBoolean("supports_protobuf", false),
                supportsCompression = j.optBoolean("supports_compression", false),
                clientVersion = j.optString("client_version", ""),
                features = j.optStringList("features"),
                protocol = j.optInt("protocol", 0),
                guestOnly = j.optBoolean("guest_only", false),
            )
            MessageTypes.SERVER_CAPABILITIES -> ServerCapabilities(
                supportsProtobuf = j.optBoolean("supports_protobuf", false),
                supportsCompression = j.optBoolean("supports_compression", false),
                serverVersion = j.optString("server_version", ""),
                features = j.optStringList("features"),
                canHost = j.optBoolean("can_host", false),
            )
            MessageTypes.SERVER_RESTARTING -> ServerRestartingPayload(j.optSignedLong("eta_ms"), j.optNonEmptyString("reason"))
            MessageTypes.SUGGESTION_SUBMITTED -> SuggestionSubmittedPayload(
                suggestionId = j.optString("suggestion_id", ""),
                trackInfo = jsonToTrack(j.getJSONObject("track_info")),
            )
            else -> error("Unhandled fixture type: $type")
        }

    private fun payloadToCanonicalJson(type: String, payload: Any?): String {
        val obj = JSONObject()
        fun putStr(k: String, v: String?) { if (!v.isNullOrEmpty()) obj.put(k, v) }
        fun putBool(k: String, v: Boolean) { if (v) obj.put(k, true) }
        fun putSigned(k: String, v: Long) {
            if (v == 0L) return
            if (v > MAX_SAFE_INT || v < -MAX_SAFE_INT) obj.put(k, v.toString()) else obj.put(k, v)
        }
        fun putUnsigned(k: String, v: Long) {
            if (v == 0L) return
            if (v < 0L || v > MAX_SAFE_INT) obj.put(k, java.lang.Long.toUnsignedString(v)) else obj.put(k, v)
        }
        fun putFloat(k: String, v: Float?) {
            if (v == null || v.toRawBits() == 0) return
            if (v == v.toInt().toFloat()) obj.put(k, v.toInt()) else obj.put(k, v.toDouble())
        }
        fun trackJson(t: TrackInfo): JSONObject = JSONObject().apply {
            if (t.id.isNotEmpty()) put("id", t.id)
            if (t.title.isNotEmpty()) put("title", t.title)
            if (t.artist.isNotEmpty()) put("artist", t.artist)
            if (!t.album.isNullOrEmpty()) put("album", t.album)
            if (t.duration != 0L) put("duration", t.duration)
            if (!t.thumbnail.isNullOrEmpty()) put("thumbnail", t.thumbnail)
            if (!t.suggestedBy.isNullOrEmpty()) put("suggested_by", t.suggestedBy)
            if (!t.isrc.isNullOrEmpty()) put("isrc", t.isrc)
            if (t.explicit != 0) put("explicit", t.explicit)
            if (!t.addedBy.isNullOrEmpty()) put("added_by", t.addedBy)
        }
        fun settingsJson(s: RoomSettings): JSONObject = JSONObject().apply {
            if (s.guestsControl) put("guests_control", true)
            if (s.openDoor) put("open_door", true)
        }
        fun soundsJson(sounds: List<SharedSound>): JSONArray = JSONArray().apply {
            for (s in sounds) {
                put(JSONObject().apply {
                    if (s.trackId.isNotEmpty()) put("track_id", s.trackId)
                    if (s.soundId.isNotEmpty()) put("sound_id", s.soundId)
                    if (s.size != 0L) put("size", s.size)
                    if (s.mime.isNotEmpty()) put("mime", s.mime)
                })
            }
        }
        fun roomJson(r: RoomState): JSONObject = JSONObject().apply {
            if (r.roomCode.isNotEmpty()) put("room_code", r.roomCode)
            if (r.hostId.isNotEmpty()) put("host_id", r.hostId)
            if (r.users.isNotEmpty()) {
                put("users", JSONArray().apply {
                    for (u in r.users) {
                        put(JSONObject().apply {
                            if (u.userId.isNotEmpty()) put("user_id", u.userId)
                            if (u.username.isNotEmpty()) put("username", u.username)
                            if (u.isHost) put("is_host", true)
                            if (u.isConnected) put("is_connected", true)
                            if (!u.picture.isNullOrEmpty()) put("picture", u.picture)
                        })
                    }
                })
            }
            r.currentTrack?.let { put("current_track", trackJson(it)) }
            if (r.isPlaying) put("is_playing", true)
            if (r.position != 0L) put("position", r.position)
            if (r.lastUpdate != 0L) put("last_update", r.lastUpdate)
            if (r.volume.toRawBits() != 0) {
                if (r.volume == r.volume.toInt().toFloat()) put("volume", r.volume.toInt()) else put("volume", r.volume.toDouble())
            }
            if (r.queue.isNotEmpty()) {
                put("queue", JSONArray().apply { r.queue.forEach { put(trackJson(it)) } })
            }
            if (r.revision != 0L) put("revision", r.revision)
            if (!r.queueTitle.isNullOrEmpty()) put("queue_title", r.queueTitle)
            r.settings?.let { put("settings", settingsJson(it)) }
            if (!r.ownerId.isNullOrEmpty()) put("owner_id", r.ownerId)
            if (r.sounds.isNotEmpty()) put("sounds", soundsJson(r.sounds))
        }

        when (payload) {
            null -> Unit
            is CreateRoomPayload -> { putStr("username", payload.username); putStr("picture", payload.picture) }
            is JoinRoomPayload -> { putStr("room_code", payload.roomCode); putStr("username", payload.username); putStr("picture", payload.picture) }
            is PreviewRoomPayload -> putStr("room_code", payload.roomCode)
            is RoomPreviewPayload -> {
                putStr("room_code", payload.roomCode)
                putStr("host_name", payload.hostName)
                putStr("host_picture", payload.hostPicture)
                if (payload.people != 0) obj.put("people", payload.people)
            }
            is OfferSoundPayload -> { putStr("track_id", payload.trackId); putSigned("size", payload.size); putStr("mime", payload.mime) }
            is SoundOfferedPayload -> { putStr("track_id", payload.trackId); putStr("sound_id", payload.soundId); putStr("key", payload.key) }
            is SoundsPayload -> if (payload.sounds.isNotEmpty()) obj.put("sounds", soundsJson(payload.sounds))
            is LeaveRoomPayload -> putBool("end_for_all", payload.endForAll)
            is ApproveJoinPayload -> putStr("user_id", payload.userId)
            is RejectJoinPayload -> { putStr("user_id", payload.userId); putStr("reason", payload.reason) }
            is PlaybackActionPayload -> {
                putStr("action", payload.action)
                putStr("track_id", payload.trackId)
                putSigned("position", payload.position ?: 0L)
                payload.trackInfo?.let { obj.put("track_info", trackJson(it)) }
                putBool("insert_next", payload.insertNext == true)
                if (!payload.queue.isNullOrEmpty()) {
                    obj.put("queue", JSONArray().apply { payload.queue.forEach { put(trackJson(it)) } })
                }
                putStr("queue_title", payload.queueTitle)
                putFloat("volume", payload.volume)
                putSigned("server_time", payload.serverTime ?: 0L)
                putUnsigned("revision", payload.revision)
                putSigned("captured_at_server_time", payload.capturedAtServerTime ?: 0L)
                putBool("replace_queue", payload.replaceQueue)
                putStr("origin_user_id", payload.originUserId)
                putUnsigned("host_sequence", payload.hostSequence)
            }
            is BufferReadyPayload -> { putStr("track_id", payload.trackId); putUnsigned("track_revision", payload.trackRevision) }
            is KickUserPayload -> { putStr("user_id", payload.userId); putStr("reason", payload.reason) }
            is TransferHostPayload -> putStr("new_host_id", payload.newHostId)
            is PingPayload -> {
                putSigned("client_time", payload.clientTime)
                putUnsigned("sequence", payload.sequence)
                putBool("has_position", payload.hasPosition)
                putStr("track_id", payload.trackId)
                putSigned("position", payload.position)
                putSigned("position_captured_at_server_time", payload.positionCapturedAtServerTime)
                putBool("has_state_hash", payload.hasStateHash)
                if (payload.stateHash != 0L) obj.put("state_hash", payload.stateHash)
            }
            is ReconnectPayload -> putStr("session_token", payload.sessionToken)
            is SuggestTrackPayload -> obj.put("track_info", trackJson(payload.trackInfo))
            is ApproveSuggestionPayload -> { putStr("suggestion_id", payload.suggestionId); putBool("placed", payload.placed) }
            is RejectSuggestionPayload -> { putStr("suggestion_id", payload.suggestionId); putStr("reason", payload.reason) }
            is RoomSettingsPayload -> payload.settings?.let { obj.put("settings", settingsJson(it)) }
            is GuestActionPayload -> {
                putStr("action", payload.action)
                putStr("track_id", payload.trackId)
                putSigned("position", payload.position)
                putStr("before_id", payload.beforeId)
                putStr("user_id", payload.userId)
                putStr("username", payload.username)
            }
            is RoomCreatedPayload -> {
                putStr("room_code", payload.roomCode)
                putStr("user_id", payload.userId)
                putStr("session_token", payload.sessionToken)
            }
            is JoinRequestPayload -> {
                putStr("user_id", payload.userId)
                putStr("username", payload.username)
                putBool("removed_before", payload.removedBefore)
                putStr("picture", payload.picture)
            }
            is JoinApprovedPayload -> {
                putStr("room_code", payload.roomCode)
                putStr("user_id", payload.userId)
                putStr("session_token", payload.sessionToken)
                obj.put("state", roomJson(payload.state))
            }
            is JoinRejectedPayload -> { putStr("reason", payload.reason); putStr("code", payload.code) }
            is UserJoinedPayload -> { putStr("user_id", payload.userId); putStr("username", payload.username); putStr("picture", payload.picture) }
            is UserLeftPayload -> { putStr("user_id", payload.userId); putStr("username", payload.username) }
            is BufferWaitPayload -> {
                putStr("track_id", payload.trackId)
                if (payload.waitingFor.isNotEmpty()) obj.put("waiting_for", JSONArray(payload.waitingFor))
            }
            is BufferCompletePayload -> putStr("track_id", payload.trackId)
            is ErrorPayload -> {
                putStr("code", payload.code)
                putStr("message", payload.message)
                putSigned("retry_after_ms", payload.retryAfterMs)
            }
            is PongPayload -> {
                putSigned("client_time", payload.clientTime)
                putSigned("server_receive_time", payload.serverReceiveTime)
                putSigned("server_send_time", payload.serverSendTime)
                putUnsigned("sequence", payload.sequence)
                putBool("drift_valid", payload.driftValid)
                putSigned("drift_ms", payload.driftMs)
                putBool("state_mismatch", payload.stateMismatch)
            }
            is HostChangedPayload -> {
                putStr("new_host_id", payload.newHostId)
                putStr("new_host_name", payload.newHostName)
                putBool("temporary", payload.temporary)
            }
            is KickedPayload -> { putStr("reason", payload.reason); putStr("code", payload.code) }
            is SyncStatePayload -> {
                payload.currentTrack?.let { obj.put("current_track", trackJson(it)) }
                putBool("is_playing", payload.isPlaying)
                putSigned("position", payload.position)
                putSigned("last_update", payload.lastUpdate)
                if (!payload.queue.isNullOrEmpty()) {
                    obj.put("queue", JSONArray().apply { payload.queue.forEach { put(trackJson(it)) } })
                }
                putFloat("volume", payload.volume)
                putUnsigned("revision", payload.revision)
                putStr("queue_title", payload.queueTitle)
            }
            is ReconnectedPayload -> {
                putStr("room_code", payload.roomCode)
                putStr("user_id", payload.userId)
                obj.put("state", roomJson(payload.state))
                putBool("is_host", payload.isHost)
            }
            is UserReconnectedPayload -> { putStr("user_id", payload.userId); putStr("username", payload.username) }
            is UserDisconnectedPayload -> { putStr("user_id", payload.userId); putStr("username", payload.username) }
            is SuggestionReceivedPayload -> {
                putStr("suggestion_id", payload.suggestionId)
                putStr("from_user_id", payload.fromUserId)
                putStr("from_username", payload.fromUsername)
                obj.put("track_info", trackJson(payload.trackInfo))
            }
            is SuggestionApprovedPayload -> {
                putStr("suggestion_id", payload.suggestionId)
                obj.put("track_info", trackJson(payload.trackInfo))
            }
            is SuggestionRejectedPayload -> { putStr("suggestion_id", payload.suggestionId); putStr("reason", payload.reason) }
            is ClientCapabilities -> {
                putBool("supports_protobuf", payload.supportsProtobuf)
                putBool("supports_compression", payload.supportsCompression)
                putStr("client_version", payload.clientVersion)
                if (payload.features.isNotEmpty()) obj.put("features", JSONArray(payload.features))
                if (payload.protocol != 0) obj.put("protocol", payload.protocol)
                putBool("guest_only", payload.guestOnly)
            }
            is ServerCapabilities -> {
                putBool("supports_protobuf", payload.supportsProtobuf)
                putBool("supports_compression", payload.supportsCompression)
                putStr("server_version", payload.serverVersion)
                if (payload.features.isNotEmpty()) obj.put("features", JSONArray(payload.features))
                putBool("can_host", payload.canHost)
            }
            is ServerRestartingPayload -> { putSigned("eta_ms", payload.etaMs); putStr("reason", payload.reason) }
            is SuggestionSubmittedPayload -> {
                putStr("suggestion_id", payload.suggestionId)
                obj.put("track_info", trackJson(payload.trackInfo))
            }
            else -> error("Unhandled payload for $type: $payload")
        }
        return obj.toString()
    }

    private companion object {
        const val MAX_SAFE_INT = 9_007_199_254_740_991L
    }
}
