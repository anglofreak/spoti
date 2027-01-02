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
 * Codec and clock tests adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonTest/kotlin/com/metrolist/shared/listentogether/network/PortableMessageCodecTest.kt
 * and desktopTest/kotlin/com/metrolist/listentogether/codec/MessageCodecTest.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Unit tests for RoomCodec, RoomClock, RoomRules, and RoomAddress. */
class RoomCodecAndClockTest {
    private val codec = RoomCodec()

    @After
    fun restoreAddressOverrides() {
        RoomAddress.testServerOverride = null
        RoomAddress.remoteConfig = null
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i ->
        s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    private inline fun <reified T : Throwable> assertThrows(label: String = "", block: () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.simpleName} ${if (label.isNotEmpty()) "for $label" else ""}")
        } catch (t: Throwable) {
            if (t !is T) throw t
        }
    }

    // ---- Metrolist PortableMessageCodecTest + MessageCodecTest cases ----

    @Test
    fun `default restart and empty state are valid proto messages`() {
        assertEquals(ServerRestartingPayload(0, null), codec.decodePayload(MessageTypes.SERVER_RESTARTING, byteArrayOf()))
        val state = codec.decodePayload(MessageTypes.SYNC_STATE, byteArrayOf()) as SyncStatePayload
        assertNull(state.currentTrack)
        assertEquals(emptyList<TrackInfo>(), state.queue)
        assertEquals(0f, state.volume)
    }

    @Test
    fun `excessive field repetition is rejected before allocating the whole payload`() {
        val repetitions = ByteArray(100_000 * 2) { if (it % 2 == 0) 8 else 1 }
        assertThrows<IllegalArgumentException> { codec.decodePayload(MessageTypes.PING, repetitions) }
        assertEquals(PingPayload(2, 0), codec.decodePayload(MessageTypes.PING, byteArrayOf(8, 1, 8, 2)))
    }

    @Test
    fun `reads known wire and ignores future fields`() {
        val ping = hex("0a0470696e671204087b1007")
        assertArrayEquals(ping, codec.encode(MessageTypes.PING, PingPayload(123, 7)))
        val (type, payload) = codec.decode(ping + hex("980601"))
        assertEquals(PingPayload(123, 7), codec.decodePayload(type, payload + hex("a1060100000000000000")))
    }

    @Test
    fun `preserves proto3 defaults and signed int64`() {
        val play = codec.decodePayload(MessageTypes.PLAYBACK_ACTION, hex("0a04706c6179")) as PlaybackActionPayload
        assertNull(play.trackInfo)
        assertEquals(0L, play.position)
        assertEquals(0f, play.volume)
        assertEquals(emptyList<TrackInfo>(), play.queue)
        assertNull(play.insertNext)
        val (type, bytes) = codec.decode(codec.encode(MessageTypes.PING, PingPayload(Long.MIN_VALUE, -1)))
        assertEquals(PingPayload(Long.MIN_VALUE, -1), codec.decodePayload(type, bytes))
    }

    @Test
    fun `compressed queue round trips with size limits and rejects bombs`() {
        val compressed = RoomCodec(compressionEnabled = true)
        val track = TrackInfo("song", "Song", "Artist", duration = 180_000)
        val state = SyncStatePayload(track, true, 100, 200, List(300) { track }, 0f, 5)
        val (type, bytes) = codec.decode(compressed.encode(MessageTypes.SYNC_STATE, state))
        assertEquals(state, codec.decodePayload(type, bytes))
        assertThrows<IllegalArgumentException> { codec.decode(ByteArray(256 * 1024 + 1)) }
        assertThrows<IllegalArgumentException> { codec.decodePayload(type, ByteArray(2 * 1024 * 1024 + 1)) }
        val bomb = compressRoomPayload(ByteArray(2 * 1024 * 1024 + 1))
        assertThrows<IllegalArgumentException> { decompressRoomPayload(bomb, 2 * 1024 * 1024) }
        assertThrows<IllegalArgumentException> { decompressRoomPayload(bomb.copyOf(bomb.size - 4), 3 * 1024 * 1024) }

        val gzipBomb = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { it.write(ByteArray(2 * 1024 * 1024 + 1)) }
            out.toByteArray()
        }
        assertThrows<IllegalArgumentException> { decompressRoomPayload(gzipBomb, 2 * 1024 * 1024) }
    }

    @Test
    fun `negotiated feature fields and spotishit extensions round trip`() {
        val track = TrackInfo(
            id = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            title = "Song",
            artist = "Artist",
            album = "Album",
            duration = 180_000L,
            thumbnail = "https://i.scdn.co/image/ab67616d0000b273000000000000000000000001",
            suggestedBy = "Bo",
            isrc = "GBARL9300135",
            explicit = 1,
            addedBy = "u2",
        )
        val room = RoomState(
            roomCode = "K7QM2XWP",
            hostId = "u1",
            users = listOf(UserInfo("u1", "Anna", isHost = true, isConnected = true)),
            currentTrack = track,
            isPlaying = true,
            position = 12_345L,
            lastUpdate = 67_890L,
            volume = 1f,
            queue = listOf(track),
            revision = 4L,
            queueTitle = "Mix",
            settings = RoomSettings(guestsControl = true, openDoor = true),
            ownerId = "u0",
        )
        val cases = listOf(
            MessageTypes.PING to PingPayload(1, 2, true, "song", 3_000, 4_000, true, 0xFFFF_FFFFL),
            MessageTypes.PONG to PongPayload(1, 2, 3, 4, true, -250, true),
            MessageTypes.BUFFER_READY to BufferReadyPayload("song", 9),
            MessageTypes.SYNC_PLAYBACK to PlaybackActionPayload(
                action = PlaybackActions.CHANGE_TRACK,
                trackId = "song",
                position = 0,
                queue = emptyList(),
                volume = 1f,
                revision = 3,
                replaceQueue = true,
                originUserId = "host",
                hostSequence = 8,
            ),
            MessageTypes.CLIENT_CAPABILITIES to ClientCapabilities(true, true, "spotishit 2.4.0", ProtocolFeatures.supported, protocol = 1, guestOnly = true),
            MessageTypes.SERVER_CAPABILITIES to ServerCapabilities(true, true, "2", listOf("request_id"), canHost = true),
            MessageTypes.SERVER_RESTARTING to ServerRestartingPayload(5_000, "Server restarting"),
            MessageTypes.SUGGESTION_SUBMITTED to SuggestionSubmittedPayload("sug_1", track),
            MessageTypes.SYNC_STATE to SyncStatePayload(track, true, 1, 2, emptyList(), 0f, 3, "Mix"),
            MessageTypes.LEAVE_ROOM to LeaveRoomPayload(endForAll = true),
            MessageTypes.APPROVE_SUGGESTION to ApproveSuggestionPayload("sug_1", placed = true),
            MessageTypes.JOIN_REQUEST to JoinRequestPayload("u2", "Bo", removedBefore = true),
            MessageTypes.JOIN_APPROVED to JoinApprovedPayload("K7QM2XWP", "u2", "tok", room),
            MessageTypes.JOIN_REJECTED to JoinRejectedPayload("declined by host", code = "declined"),
            MessageTypes.ERROR to ErrorPayload("rate_limited", "slow down", retryAfterMs = 2_000L),
            MessageTypes.HOST_CHANGED to HostChangedPayload("u2", "Bo", temporary = true),
            MessageTypes.KICKED to KickedPayload("ended", code = "ended"),
            MessageTypes.RECONNECTED to ReconnectedPayload("K7QM2XWP", "u2", room, isHost = false),
            MessageTypes.ROOM_SETTINGS to RoomSettingsPayload(RoomSettings(guestsControl = true, openDoor = false)),
            MessageTypes.GUEST_ACTION to GuestActionPayload(GuestActions.MOVE, "t1", 0L, "t2", "u2", "Bo"),
        )
        for ((type, payload) in cases) {
            val env = codec.decodeEnvelope(codec.encode(type, payload, requestId = 42))
            assertEquals(42L, env.requestId)
            assertEquals(payload, codec.decodePayload(env.type, env.payload))
        }
        val ack = codec.decodeEnvelope(codec.encode(MessageTypes.ACK, null, requestId = 7))
        assertEquals(7L, ack.requestId)
        assertNull(codec.decodePayload(ack.type, ack.payload))
    }

    @Test
    fun `rejects malformed fields invalid playback numbers and wrong payloads`() {
        listOf("00", "0a80", "0880808080808080808002", "0affffffffffffffffff01", "0d01", "0b").forEach { h ->
            assertThrows<IllegalArgumentException>(h) { codec.decodePayload(MessageTypes.PING, hex(h)) }
        }
        assertThrows<IllegalArgumentException> { codec.encode(MessageTypes.CREATE_ROOM, PingPayload(1, 2)) }
        assertThrows<IllegalArgumentException> { codec.encode("unknown", null) }
        // Unknown message type on decode is skipped safely per PROTOCOL.md section 2.
        val unknownEnv = codec.decodeEnvelope(hex("0a07666f726569676e"))
        assertEquals("foreign", unknownEnv.type)
        assertNull(codec.decodePayload(unknownEnv.type, unknownEnv.payload))

        // Missing state or mismatched room code rejected.
        assertThrows<IllegalArgumentException> { codec.decodePayload(MessageTypes.JOIN_APPROVED, byteArrayOf()) }
        assertThrows<IllegalArgumentException> { codec.decodePayload(MessageTypes.RECONNECTED, byteArrayOf()) }

        // Negative position, NaN volume, negative revision rejected.
        val badPos = codec.encode(MessageTypes.PLAYBACK_ACTION, PlaybackActionPayload(PlaybackActions.PLAY, position = -1L))
        assertThrows<IllegalArgumentException> {
            val e = codec.decodeEnvelope(badPos)
            codec.decodePayload(e.type, e.payload)
        }
        val badVol = codec.encode(MessageTypes.SYNC_STATE, SyncStatePayload(volume = Float.NaN))
        assertThrows<IllegalArgumentException> {
            val e = codec.decodeEnvelope(badVol)
            codec.decodePayload(e.type, e.payload)
        }
        val badRev = codec.encode(MessageTypes.SYNC_STATE, SyncStatePayload(revision = -1L))
        assertThrows<IllegalArgumentException> {
            val e = codec.decodeEnvelope(badRev)
            codec.decodePayload(e.type, e.payload)
        }
    }

    // ---- RoomClock tests ----

    @Test
    fun `server clock rejects impossible samples picks shortest rtt of last eight and clamps positions`() {
        var now = 200L
        val clock = RoomClock { now }
        assertFalse(clock.recordSample(100L, 1_000L, 1_101L))
        assertNull(clock.serverTimeNow())
        assertTrue(clock.recordSample(100L, 1_000L, 1_020L))
        assertEquals(1_060L, clock.serverTimeNow())
        assertEquals(80L, clock.bestRoundTripMs)
        assertEquals(560L, clock.positionAt(500L, 1_000L, true))
        assertEquals(Long.MAX_VALUE, clock.positionAt(Long.MAX_VALUE - 5L, 1_000L, true))
        assertEquals(10_000L, clock.positionAt(Long.MAX_VALUE - 5L, 1_000L, true, duration = 10_000L))

        // Shorter RTT wins over slower ones within the window of 8.
        now = 1_040L
        assertFalse(clock.recordSample(1_000L, 1_880L, 1_880L)) // rtt = 40, offset = 860
        assertEquals(40L, clock.bestRoundTripMs)

        // Renew marks clock stale until fresh sample arrives, then replaces window.
        clock.renew()
        assertTrue(clock.isReady)
        assertFalse(clock.isFresh)
        now = 2_020L
        clock.recordSample(2_000L, 3_010L, 3_010L) // rtt = 20, offset = 1000
        assertTrue(clock.isFresh)
        assertEquals(3_020L, clock.serverTimeNow())
        assertEquals(20L, clock.bestRoundTripMs)
    }

    // ---- RoomRules tests ----

    @Test
    fun `drift correction respects normal hysteresis and fixed speed bit perfect rules`() {
        // Under 12 ms without active nudge -> None.
        assertEquals(DriftCorrection.None, driftCorrection(1_000L, 1_011L, true, true, fixedSpeed = false, currentlyAdjusting = false))
        // Still above 5 ms while already nudging -> Soft.
        val active = driftCorrection(1_000L, 1_011L, true, true, fixedSpeed = false, currentlyAdjusting = true)
        assertTrue(active is DriftCorrection.Soft)
        assertTrue((active as DriftCorrection.Soft).speed in 1.001f..1.015f)
        // Below 5 ms while nudging -> None.
        assertEquals(DriftCorrection.None, driftCorrection(1_000L, 1_004L, true, true, fixedSpeed = false, currentlyAdjusting = true))
        // Above 750 ms -> Seek.
        assertEquals(DriftCorrection.Seek(2_000L), driftCorrection(1_000L, 2_000L, true, true))

        // Bit-perfect / USB DAC / offload: never alters speed; only jumps above 250 ms.
        assertEquals(DriftCorrection.None, driftCorrection(1_000L, 1_240L, true, true, fixedSpeed = true))
        assertEquals(DriftCorrection.Seek(1_300L), driftCorrection(1_000L, 1_300L, true, true, fixedSpeed = true))
    }

    @Test
    fun `queue sizing track ids room codes avatars and reconnect backoff follow shared rules`() {
        // Hash ID for non-Spotify track.
        val id = RoomRules.madeTrackId("Song", "Artist", "Album", 180_000L)
        assertTrue(id.startsWith("x:") && id.length == 34)
        assertEquals(id, RoomRules.madeTrackId("Song", "Artist", "Album", 180_000L))

        // Free ID numbering for duplicate copies.
        val used = mutableSetOf<String>()
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT", RoomRules.freeTrackId("spotify:track:4cOdK2wGLETKBW3PvgPWqT", used))
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT#2", RoomRules.freeTrackId("spotify:track:4cOdK2wGLETKBW3PvgPWqT", used))
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT#3", RoomRules.freeTrackId("spotify:track:4cOdK2wGLETKBW3PvgPWqT#2", used))
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT", RoomRules.bareId("spotify:track:4cOdK2wGLETKBW3PvgPWqT#3"))
        assertEquals("spotify:track:4cOdK2wGLETKBW3PvgPWqT", RoomRules.spotifyAddressOf("spotify:track:4cOdK2wGLETKBW3PvgPWqT#2"))
        assertNull(RoomRules.spotifyAddressOf(id))

        // Publishable queue stops at 200 tracks or 100 KiB.
        val many = List(250) { i -> TrackInfo("t$i", "Title $i", "Artist", duration = 200_000L) }
        assertEquals(200, RoomRules.publishableQueue(many).size)
        val huge = List(1_000) { i -> TrackInfo("t$i", "A".repeat(180), "B".repeat(180), "C".repeat(180), duration = 1000L) }
        val bounded = RoomRules.publishableQueue(huge, maxTracks = 1_000)
        assertTrue(bounded.sumOf { RoomRules.songCost(it) } <= RoomRules.MAX_QUEUE_BYTES)
        assertTrue(bounded.size < huge.size)

        // Room code normalization maps O->0 and I->1 and strips spaces/hyphens.
        assertEquals("K7QM2X01", RoomRules.normalizeRoomCode("k7qm-2x oi"))
        assertNull(RoomRules.normalizeRoomCode("short"))

        // Avatar initials and deterministic colors.
        assertEquals("AB", RoomRules.avatarInitials("Anna Maria Berg"))
        assertEquals("B", RoomRules.avatarInitials("bo"))
        assertTrue(RoomRules.avatarColorIndex("user_0123") in 0..7)

        // Reconnect backoff stays <= 8s for first 2 minutes, grows up to 60s afterwards.
        assertEquals(1_000L, RoomRules.reconnectDelayMs(1, 0L, 0.0))
        assertEquals(8_000L, RoomRules.reconnectDelayMs(6, 60_000L, 0.0))
        assertEquals(60_000L, RoomRules.reconnectDelayMs(7, 130_000L, 0.0))
    }

    @Test
    fun `reducer ignores volume updates track metadata and filters stale revisions`() {
        val filter = PlaybackRevisionFilter(5L)
        assertFalse(filter.accept(4L))
        assertTrue(filter.accept(5L))
        assertTrue(filter.accept(6L))

        val t1 = TrackInfo("spotify:track:4cOdK2wGLETKBW3PvgPWqT", "Old", "Artist", duration = 180_000L)
        val initial = RoomState("K7QM2XWP", "u1", currentTrack = t1, volume = 0.8f, revision = 1L)
        val afterVol = RoomProtocolReducer.reduce(initial, PlaybackActionPayload(PlaybackActions.SET_VOLUME, volume = 0.1f, revision = 2L))
        assertEquals(0.8f, afterVol.volume)
        assertEquals(2L, afterVol.revision)

        val updatedTrack = t1.copy(duration = 182_000L)
        val afterUpdate = RoomProtocolReducer.reduce(afterVol, PlaybackActionPayload(PlaybackActions.UPDATE_TRACK, trackInfo = updatedTrack, revision = 3L))
        assertEquals(182_000L, afterUpdate.currentTrack?.duration)
    }

    // ---- RoomAddress tests ----

    @Test
    fun `server url policy invitations and together json parsing`() {
        assertTrue(RoomAddress.isAllowedServerUrl("wss://together.obeliskbots.us/ws"))
        assertTrue(RoomAddress.isAllowedServerUrl("ws://127.0.0.1:18250/ws"))
        assertTrue(RoomAddress.isAllowedServerUrl("ws://10.0.2.2:18250/ws"))
        assertFalse(RoomAddress.isAllowedServerUrl("ws://together.obeliskbots.us/ws"))
        assertFalse(RoomAddress.isAllowedServerUrl("ws://192.168.1.5:8080/ws"))
        assertFalse(RoomAddress.isAllowedServerUrl("wss://user:pass@together.obeliskbots.us/ws"))
        assertFalse(RoomAddress.isAllowedServerUrl("wss://together.obeliskbots.us/ws?token=1"))
        assertFalse(RoomAddress.isAllowedServerUrl("https://together.obeliskbots.us/ws"))

        assertEquals("https://obeliskbots.us/spotishit/join#K7QM2XWP", RoomAddress.inviteLink("K7QM2XWP"))
        assertEquals("K7QM2XWP", RoomAddress.parseInvitation("https://obeliskbots.us/spotishit/join#k7qm2xwp"))
        assertEquals("K7QM2XWP", RoomAddress.parseInvitation("spotishit://join#K7QM-2XWP"))
        assertEquals("K7QM2X01", RoomAddress.parseInvitation("k7qm 2xoi"))
        assertNull(RoomAddress.parseInvitation("https://evil.example/spotishit/join#K7QM2XWP"))
        assertNull(RoomAddress.parseInvitation("https://obeliskbots.us/other#K7QM2XWP"))

        val cfg = RoomAddress.parseRoomConfig("""{"server":"wss://together.obeliskbots.us/ws","on":true}""")
        assertEquals(RoomAddress.RoomConfig("wss://together.obeliskbots.us/ws", true), cfg)
        val off = RoomAddress.parseRoomConfig("""{"server":"wss://together.obeliskbots.us/ws","on":false}""")
        assertEquals(RoomAddress.RoomConfig("wss://together.obeliskbots.us/ws", false), off)
        // Reject non-obeliskbots.us or unencrypted ws:// in together.json.
        assertNull(RoomAddress.parseRoomConfig("""{"server":"wss://other.example/ws","on":true}"""))
        assertNull(RoomAddress.parseRoomConfig("""{"server":"ws://127.0.0.1:8080/ws","on":true}"""))

        // Remote config can turn off the feature cleanly; test override takes precedence.
        RoomAddress.remoteConfig = off
        assertFalse(RoomAddress.isEnabled())
        RoomAddress.testServerOverride = "ws://127.0.0.1:18250/ws"
        assertEquals("ws://127.0.0.1:18250/ws", RoomAddress.serverUrl())
    }
}
