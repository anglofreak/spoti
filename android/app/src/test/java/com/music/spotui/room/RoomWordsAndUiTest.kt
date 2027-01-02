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

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomWordsAndUiTest {

    @Before
    fun setUp() {
        RoomUi.clearInvite()
        RoomUi.clearLeave()
        RoomUi.close()
        RoomUi.sessionActive = false
    }

    @After
    fun tearDown() {
        RoomUi.clearInvite()
        RoomUi.clearLeave()
        RoomUi.close()
        RoomUi.sessionActive = false
    }

    @Test
    fun errorAndEndMappingsMatchDesktopAndFitNoticePill() {
        val errorCodes = listOf(
            "missing_room_code", "invalid_room_code", "room_not_found", "room_invalid",
            "room_full", "declined", "client_too_old",
            "too_many_codes", "rate_limited", "too_many_pending", "host_busy",
            "too_many_suggestions", "suggestions_full", "unknown_code",
        )
        for (code in errorCodes) {
            val text = RoomWords.whyNot(code)
            assertTrue("Empty whyNot for $code", text.isNotBlank())
            assertTrue("whyNot($code) exceeds 33 chars: $text", text.length <= 33)
        }
        assertEquals("Jam not found", RoomWords.whyNot("room_not_found"))
        assertEquals("This Jam is full", RoomWords.whyNot("room_full"))
        assertEquals("Your Jam request was declined", RoomWords.whyNot("declined"))
        assertEquals("Update Spoti to join", RoomWords.whyNot("client_too_old"))
        assertEquals("Try again later", RoomWords.whyNot("rate_limited"))
        assertEquals("Jam is not available right now", RoomWords.whyNot("unavailable"))

        assertEquals("You were removed from the Jam", RoomWords.whyOver("removed"))
        assertEquals("The host has ended the Jam", RoomWords.whyOver("ended"))
        assertEquals("The Jam has ended", RoomWords.whyOver("closed"))
    }

    @Test
    fun bidiIsolationShortNameAndCodeFormatting() {
        assertEquals("\u2068Anna\u2069", RoomWords.isolate("Anna"))
        assertEquals("K7QM 2XWP", RoomWords.formatCode("K7QM2XWP"))
        assertEquals("Short", RoomWords.shortName("Short"))
        assertEquals("123456789012345678…", RoomWords.shortName("12345678901234567890"))
    }

    @Test
    fun barStatusPriorityOrderMatchesDesktopSpec() {
        val host = UserInfo("h1", "Anna", isHost = true, isConnected = true)
        val guest = UserInfo("g1", "Bo", isHost = false, isConnected = true)
        val track = TrackInfo("spotify:track:1111111111111111111111", "Song", "Artist", duration = 180_000L)
        val playing = RoomState("ABCDEFGH", "h1", listOf(host, guest), currentTrack = track, isPlaying = true)
        val paused = playing.copy(isPlaying = false)

        // Idle -> null
        assertNull(RoomWords.barStatus(RoomStage.IDLE, null, false, 0L, 10_000L, false, false, GuestAside.FOLLOWING, 0L, 0L))

        // 1. Waiting for approval
        assertEquals(
            "Waiting for the host to accept your request",
            RoomWords.barStatus(RoomStage.ASKING, null, true, 0L, 10_000L, false, false, GuestAside.FOLLOWING, 0L, 0L),
        )

        // 2. Reconnecting only after 10 s
        assertEquals(
            "\u2068Anna\u2069's Jam",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 5_000L, 14_000L, false, false, GuestAside.FOLLOWING, 0L, 0L),
        )
        assertEquals(
            "Reconnecting…",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 5_000L, 15_000L, false, false, GuestAside.FOLLOWING, 0L, 0L),
        )

        // 3. Real host always sees owner's Jam even when paused
        assertEquals(
            "\u2068Anna\u2069's Jam",
            RoomWords.barStatus(RoomStage.IN_ROOM, paused, false, 0L, 20_000L, true, false, GuestAside.FOLLOWING, 5_000L, 0L),
        )

        // 4. Guest paused locally
        assertEquals(
            "Paused for you, play to rejoin…",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 0L, 20_000L, false, false, GuestAside.AWAY, 0L, 0L),
        )

        // 5. Waiting for host to reconnect (after 3 s or temporary host)
        assertEquals(
            "Waiting for host to reconnect",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 0L, 20_000L, true, true, GuestAside.FOLLOWING, 0L, 0L),
        )
        assertEquals(
            "Waiting for host to reconnect",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 0L, 20_000L, false, false, GuestAside.FOLLOWING, 0L, 3_000L),
        )

        // 6. Host paused (only after 1 s so track changes do not flash)
        assertEquals(
            "\u2068Anna\u2069's Jam",
            RoomWords.barStatus(RoomStage.IN_ROOM, paused, false, 0L, 20_000L, false, false, GuestAside.FOLLOWING, 500L, 0L),
        )
        assertEquals(
            "\u2068Anna\u2069 has paused the Jam…",
            RoomWords.barStatus(RoomStage.IN_ROOM, paused, false, 0L, 20_000L, false, false, GuestAside.FOLLOWING, 1_000L, 0L),
        )

        // 7. Missing song
        assertEquals(
            "Not available",
            RoomWords.barStatus(RoomStage.IN_ROOM, playing, false, 0L, 20_000L, false, false, GuestAside.MISSING, 0L, 0L),
        )
    }

    @Test
    fun inviteLinkOpensConfirmationOnlyAndNeverAutoJoins() {
        assertNull(RoomUi.pendingInviteCode)
        assertFalse(RoomUi.sessionActive)
        assertTrue(RoomUi.handleInviteUri("https://obeliskbots.us/spotishit/join#k7qm2xwp"))
        assertEquals("K7QM2XWP", RoomUi.pendingInviteCode)
        assertFalse("Link must never auto-join without user confirmation", RoomUi.sessionActive)
        assertNull(RoomSession.peek())

        RoomUi.clearInvite()
        assertTrue(RoomUi.handleInviteUri("spotishit://join#AB34CD56"))
        assertEquals("AB34CD56", RoomUi.pendingInviteCode)
        assertFalse(RoomUi.handleInviteUri("https://evil.example/spotishit/join#AB34CD56"))
    }
}
