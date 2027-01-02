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

import com.music.spotui.stream.Lang

/**
 * Localized UI wording for Listen together ("Jam" inside the feature, "Listen together" on outside
 * entries), aligned with desktop/src/room/words.ts across all 21 language tables.
 */
object RoomWords {
    private const val FSI = "\u2068"
    private const val PDI = "\u2069"

    /** Wraps a user-chosen name with Unicode bidi isolation so RTL/LTR sentences stay readable. */
    fun isolate(name: String): String = "$FSI$name$PDI"

    /** Shortens long names to 18 characters for single-line notification prompts. */
    fun shortName(name: String): String {
        val clean = name.trim()
        return if (clean.codePointCount(0, clean.length) <= 18) {
            clean
        } else {
            val end = clean.offsetByCodePoints(0, 18)
            clean.substring(0, end) + "…"
        }
    }

    /** Formats an 8-character room code as two readable groups of four. */
    fun formatCode(code: String): String =
        if (code.length == 8) "${code.substring(0, 4)} ${code.substring(4)}" else code

    fun title(): String = Lang.t("Listen together")
    fun anywhere(): String = Lang.t("Listen together from anywhere")
    fun start(): String = Lang.t("Start a Jam")
    fun code(): String = Lang.t("Link or code")
    fun join(): String = Lang.t("Join")
    fun joinThis(): String = Lang.t("Join this Jam?")
    fun joinNamed(name: String): String = if (name.isNotBlank()) Lang.format("Join {}'s Jam?", isolate(name)) else joinThis()
    fun leaveAndJoin(): String = Lang.t("Leave and join")
    fun endAndJoin(): String = Lang.t("End and join")
    fun seen(): String = Lang.t("People in the Jam will see your username and profile picture.")
    fun privacy(): String = Lang.t(
        "The server sees your name, your picture, the songs and the sound of the Jam and your internet address, only while the Jam exists. It never gets your account.",
    )
    fun source(): String = Lang.t("Source code")
    fun waiting(): String = Lang.t("Waiting for the host to accept your request")
    fun room(name: String): String = if (name.isNotBlank()) Lang.format("{}'s Jam", isolate(name)) else title()

    fun shareLink(): String = Lang.t("Share link")
    fun inviteOthers(): String = Lang.t("Invite others")
    fun picture(): String = Lang.t("Your Jam QR code")
    fun wants(name: String, removedBefore: Boolean): String = Lang.format(
        "{} wants to join your Jam!",
        if (removedBefore) Lang.format("{} (removed before)", isolate(name)) else isolate(name),
    )
    fun accept(): String = Lang.t("Accept")
    fun decline(): String = Lang.t("Decline")
    fun people(count: Int): String = Lang.format("Participants ({})", count)
    fun host(): String = Lang.t("Host")
    fun guest(): String = Lang.t("Participant")
    fun you(): String = Lang.t("You")
    fun remove(name: String): String = Lang.format("Remove {}", isolate(name))
    fun settings(): String = Lang.t("Guest settings")
    fun control(): String = Lang.t("Play, pause, and skip tracks")
    fun open(): String = Lang.t("Accept everyone with the link")
    fun anyone(): String = Lang.t("Anyone in the Jam can add songs")
    fun end(): String = Lang.t("End Jam")
    fun sure(): String = Lang.t("Are you sure you want to end the Jam for everyone?")
    fun leave(): String = Lang.t("Leave Jam")
    fun leaves(name: String): String = Lang.format("Leave {}'s Jam?", isolate(name))
    fun leaveNow(): String = Lang.t("Leave")

    fun paused(name: String): String = Lang.format("{} has paused the Jam…", isolate(name))
    fun away(): String = Lang.t("Paused for you, play to rejoin…")
    fun missing(): String = Lang.t("Not available")
    fun hostAway(): String = Lang.t("Waiting for host to reconnect")
    fun reconnecting(): String = Lang.t("Reconnecting…")
    fun by(name: String): String = Lang.format("Added by {}", isolate(name))
    fun transitions(): String = Lang.t("Heads up, transitions won't play while in a Jam.")
    fun refused(): String = Lang.t("The host can't play this song")
    fun full(): String = Lang.t("Your Jam is full")

    /** Maps a server or client error code to the user-facing message (all <= 30 chars). */
    fun whyNot(code: String): String = when (code) {
        "missing_room_code", "invalid_room_code", "room_not_found", "room_invalid" -> Lang.t("Jam not found")
        "room_full" -> Lang.t("This Jam is full")
        "declined" -> Lang.t("Your Jam request was declined")
        "client_too_old" -> Lang.t("Update Spoti to join")
        "too_many_codes", "rate_limited", "too_many_pending", "host_busy", "too_many_suggestions", "suggestions_full" ->
            Lang.t("Try again later")
        else -> Lang.t("Jam is not available right now")
    }

    /** Maps a room-end code when the listener did not initiate leaving. */
    fun whyOver(code: String): String = when (code) {
        "removed" -> Lang.t("You were removed from the Jam")
        "ended" -> Lang.t("The host has ended the Jam")
        else -> Lang.t("The Jam has ended")
    }

    /**
     * Computes the status line for the Now Playing bar and mini player in the exact priority order
     * agreed with Spotishit Desktop.
     */
    fun barStatus(
        stage: RoomStage,
        state: RoomState?,
        waitingForApproval: Boolean,
        lostAtMs: Long,
        nowMs: Long,
        isHost: Boolean,
        isTemporaryHost: Boolean,
        aside: GuestAside,
        hostPausedForMs: Long,
        hostDisconnectedForMs: Long,
    ): String? {
        if (stage == RoomStage.IDLE) return null
        if (waitingForApproval) return waiting()
        if (stage != RoomStage.IN_ROOM || state == null) return null
        if (lostAtMs > 0L && nowMs - lostAtMs >= RECONNECT_SHOW_MS) return reconnecting()
        val ownerName = state.owner?.username.orEmpty()
        if (isHost && !isTemporaryHost) return room(ownerName)
        if (aside == GuestAside.AWAY) return away()
        if (isTemporaryHost || hostDisconnectedForMs >= HOST_AWAY_SHOW_MS) return hostAway()
        if (!state.isPlaying && state.currentTrack != null && hostPausedForMs >= PAUSE_SHOW_MS) {
            return paused(ownerName.ifBlank { host() })
        }
        if (aside == GuestAside.MISSING) return missing()
        return room(ownerName)
    }

    private const val RECONNECT_SHOW_MS = 10_000L
    private const val HOST_AWAY_SHOW_MS = 3_000L
    private const val PAUSE_SHOW_MS = 1_000L
}
