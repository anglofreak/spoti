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
 * Derived from Metrolist (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/ListenTogetherPolicies.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt). Text cleaning and validation rules match
 * server/PROTOCOL.md and server/simulator/rules.mjs.
 */

package com.music.spotui.room

import java.security.MessageDigest
import kotlin.math.abs

/** Shared timing, validation, text cleaning, queue and drift rules for Listen together. */
object RoomRules {
    const val PROTOCOL_VERSION = 1

    const val MAX_NAME_CODE_POINTS = 30
    const val MAX_NAME_BYTES = 120
    const val MAX_TEXT_BYTES = 200
    const val MAX_ID_BYTES = 200
    const val MAX_COMBINING_MARKS = 3

    const val MAX_DURATION_MS = 86_400_000L
    const val MAX_RETRY_AFTER_MS = 600_000L

    const val MAX_SENT_QUEUE_TRACKS = 200
    const val REFILL_QUEUE_THRESHOLD = 100
    const val MAX_QUEUE_TRACKS = 1_000
    const val MAX_QUEUE_BYTES = 100 * 1024
    const val MAX_PARTICIPANTS = 200

    /** The sizes that the server counts with, see "Shared sound" in server/PROTOCOL.md. */
    const val SOUND_PIECE_BYTES = 256 * 1024
    const val MAX_SOUND_BYTES = 80L * 1024 * 1024
    private const val MAX_SHARED_SOUNDS = 16

    const val HOST_HEARTBEAT_MS = 30_000L
    const val HOST_DRIFT_REPORT_MS = 15L
    const val HOST_PLAY_WAIT_MS = 400L
    const val HOST_STALL_MS = 3_000L
    const val DURATION_UPDATE_THRESHOLD_MS = 400L
    const val SAME_EDITION_LENGTH_TOLERANCE_MS = 2_000L
    const val GUEST_END_WAIT_MARGIN_MS = 400L

    /** The clock keeps the best of eight answers: eight at once, then often enough that two slightly different clocks stay together. */
    const val PING_FAST_INTERVAL_MS = 250L
    const val PING_FAST_COUNT = 8
    const val PING_NORMAL_INTERVAL_MS = 15_000L
    const val STATE_HASH_SETTLE_MS = 2_000L

    const val RECONNECT_FAST_WINDOW_MS = 120_000L
    const val RECONNECT_FAST_MAX_DELAY_MS = 8_000L
    const val RECONNECT_MAX_DELAY_MS = 60_000L
    const val ROOM_KEEP_ALIVE_MS = 15 * 60 * 1000L

    const val RECONNECT_BANNER_DELAY_MS = 10_000L
    const val HOST_AWAY_BANNER_DELAY_MS = 3_000L
    const val HOST_PAUSED_BANNER_DELAY_MS = 1_000L
    const val WAITING_ACCEPT_BANNER_DELAY_MS = 1_000L
    const val AUTO_APPROVE_PACE_MS = 50L
    const val GAPLESS_PLAY_WAIT_MS = 500L

    const val DRIFT_START_NUDGE_MS = 12L
    const val DRIFT_STOP_NUDGE_MS = 5L
    const val DRIFT_MAX_NUDGE_MS = 750L
    const val DRIFT_FIXED_SPEED_JUMP_MS = 250L
    const val DRIFT_MAX_SPEED_DELTA = 0.015f
    const val DRIFT_NUDGE_HORIZON_MS = 1_500f
    const val START_JUMP_THRESHOLD_MS = 60L
    const val SECOND_JUMP_THRESHOLD_MS = 150L
    const val MAX_FIXED_SPEED_JUMPS_PER_ACTION = 2

    /** Eight participant avatar background colors shared with the desktop client. */
    val AVATAR_COLORS: IntArray = intArrayOf(
        0xFFC2410C.toInt(),
        0xFF7358FF.toInt(),
        0xFF0D73EC.toInt(),
        0xFFD1135A.toInt(),
        0xFF148A08.toInt(),
        0xFFA16207.toInt(),
        0xFF8D3FB0.toInt(),
        0xFF0F766E.toInt(),
    )

    private val PICTURE_REGEX = Regex("^https://i\\.scdn\\.co/image/[0-9a-f]{32,64}$")
    private val ISRC_REGEX = Regex("^[A-Z0-9]{12}$")
    private val ROOM_CODE_REGEX = Regex("^[1234567890QWERTYUPASDFGHJKLZXCVBNM]{8}$")
    private val SPOTIFY_ADDRESS_REGEX = Regex("^spotify:(?:track|episode):[0-9A-Za-z]{22}(?=$|#\\d+$)")
    private val SOUND_ID_REGEX = Regex("^[0-9a-f]{32,128}$")
    private val COPY_SUFFIX_REGEX = Regex("#\\d+$")
    private val CODE_STRIP_REGEX = Regex("[\\s\\p{Pd}\\u2212_.]")

    /** Cleans text according to server/PROTOCOL.md section 7. */
    fun clean(
        text: String?,
        maxBytes: Int = MAX_TEXT_BYTES,
        maxCharacters: Int = Int.MAX_VALUE,
    ): String {
        if (text.isNullOrEmpty()) return ""
        val out = IntArray(text.length)
        var size = 0
        var joiner = 0
        var marks = 0
        var index = 0
        while (index < text.length) {
            var cp = text.codePointAt(index)
            index += Character.charCount(cp)
            if (isSpace(cp)) cp = 0x20
            val last = if (size > 0) out[size - 1] else 0x20
            if (cp == 0x20) {
                joiner = 0
                marks = 0
                if (last != 0x20) out[size++] = cp
            } else if (joiner == 0 && isFinalLetter(last, cp)) {
                out[size++] = cp
            } else if (isJoiner(cp)) {
                if (last >= 0x600 && !isJoiner(last) && joiner == 0) joiner = cp
            } else if (cp == 0xFE0F) {
                if (last >= 0x2000 && !isJoiner(last) && last != 0xFE0F && joiner == 0) {
                    out[size++] = cp
                }
            } else if (!isHidden(cp) && (cp and 0xFFFE) != 0xFFFE && (cp < 0xD800 || cp > 0xDFFF)) {
                marks = if (isMark(cp)) marks + 1 else 0
                if (marks > MAX_COMBINING_MARKS) continue
                if (joiner != 0 && cp >= 0x600) out[size++] = joiner
                joiner = 0
                out[size++] = cp
            }
        }
        var bytes = 0
        var end = 0
        while (end < size && end < maxCharacters) {
            val cp = out[end]
            bytes += utf8Length(cp)
            if (bytes > maxBytes) break
            end++
        }
        while (end > 0) {
            val tail = out[end - 1]
            val prev = if (end >= 2) out[end - 2] else 0
            if (tail == 0x20 || (isJoiner(tail) && !isFinalLetter(prev, tail))) {
                end--
            } else {
                break
            }
        }
        if (end == 0) return ""
        val sb = StringBuilder(end)
        for (i in 0 until end) {
            sb.appendCodePoint(out[i])
        }
        return sb.toString()
    }

    /** Cleans a participant display name to at most 30 code points / 120 UTF-8 bytes. */
    fun cleanName(name: String?): String = clean(name, MAX_NAME_BYTES, MAX_NAME_CODE_POINTS)

    /** Cleans a track title, artist, album or other text field to at most 200 UTF-8 bytes. */
    fun cleanText(text: String?): String = clean(text, MAX_TEXT_BYTES)

    /** Isolates a user-chosen name so RTL/LTR marks cannot reorder the surrounding sentence. */
    fun isolateName(name: String): String = "\u2068$name\u2069"

    /** Cuts a long participant name for single-line notifications without breaking surrogate pairs. */
    fun shortName(name: String, maxCodePoints: Int = 18): String {
        val cleaned = cleanName(name)
        val count = cleaned.codePointCount(0, cleaned.length)
        if (count <= maxCodePoints) return cleaned
        val cut = cleaned.offsetByCodePoints(0, maxCodePoints)
        return cleaned.substring(0, cut) + "…"
    }

    /** True only for Spotify CDN cover URLs with a 32-to-64-char lowercase hex digest. */
    fun pictureAllowed(address: String?): Boolean =
        address != null && !address.endsWith('\n') && PICTURE_REGEX.matches(address)

    fun pictureOf(address: String?): String? = if (pictureAllowed(address)) address else null

    fun isValidId(id: String?): Boolean = !id.isNullOrEmpty() && clean(id, MAX_ID_BYTES) == id

    fun bareId(id: String): String = id.replace(COPY_SUFFIX_REGEX, "")

    /** Extracts the canonical spotify:track:... or spotify:episode:... URI without copy suffix. */
    fun spotifyAddressOf(id: String): String? =
        SPOTIFY_ADDRESS_REGEX.find(id)?.value

    /** Computes the protocol-defined hash ID for tracks without a Spotify catalog URI. */
    fun madeTrackId(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): String {
        val input = "$title\n$artist\n$album\n${durationMs.coerceAtLeast(0L)}\n"
        val digest = MessageDigest.getInstance("SHA-256").digest(input.encodeToByteArray())
        val hex = StringBuilder(34)
        hex.append("x:")
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            hex.append(HEX_CHARS[b ushr 4])
            hex.append(HEX_CHARS[b and 0x0F])
        }
        return hex.toString()
    }

    /** Assigns an unused queue ID (`id`, `id#2`, `id#3`, ...) and records it in [used]. */
    fun freeTrackId(id: String, used: MutableSet<String>): String {
        val plain = bareId(id)
        var candidate = plain
        var copy = 2
        while (!used.add(candidate)) {
            candidate = "$plain#$copy"
            copy++
        }
        return candidate
    }

    /** Computes a song's queue wire cost (32 + UTF-8 bytes of its 8 string fields). */
    fun songCost(track: TrackInfo): Int =
        32 +
            utf8Bytes(track.id) +
            utf8Bytes(track.title) +
            utf8Bytes(track.artist) +
            utf8Bytes(track.album) +
            utf8Bytes(track.thumbnail) +
            utf8Bytes(track.suggestedBy) +
            utf8Bytes(track.isrc) +
            utf8Bytes(track.addedBy)

    /**
     * Keeps the host's upcoming queue within the server's 100 KiB limit and the app's 200-track
     * window (or custom [maxTracks]).
     */
    fun publishableQueue(
        queue: List<TrackInfo>,
        maxTracks: Int = MAX_SENT_QUEUE_TRACKS,
    ): List<TrackInfo> {
        var bytes = 0
        var count = 0
        val limit = minOf(queue.size, maxTracks.coerceAtMost(MAX_QUEUE_TRACKS))
        while (count < limit) {
            val cost = songCost(queue[count])
            if (bytes + cost > MAX_QUEUE_BYTES) break
            bytes += cost
            count++
        }
        return if (count == queue.size) queue else queue.take(count)
    }

    /** Sanitizes an incoming track from the server, returning null if its ID is invalid. */
    fun sanitizeTrack(track: TrackInfo?): TrackInfo? {
        if (track == null || !isValidId(track.id)) return null
        val cleanIsrc = track.isrc?.takeIf { ISRC_REGEX.matches(it) }
        val cleanExplicit = if (track.explicit == 1 || track.explicit == 2) track.explicit else 0
        return TrackInfo(
            id = track.id,
            title = cleanText(track.title),
            artist = cleanText(track.artist),
            album = cleanText(track.album).takeIf { it.isNotEmpty() },
            duration = track.duration.coerceIn(0L, MAX_DURATION_MS),
            thumbnail = pictureOf(track.thumbnail),
            suggestedBy = cleanName(track.suggestedBy).takeIf { it.isNotEmpty() },
            isrc = cleanIsrc,
            explicit = cleanExplicit,
            addedBy = cleanText(track.addedBy).takeIf { it.isNotEmpty() },
        )
    }

    /** Sanitizes an incoming queue, dropping invalid or duplicate IDs and the current track ID. */
    fun sanitizeQueue(
        queue: List<TrackInfo>?,
        currentTrackId: String? = null,
    ): List<TrackInfo> {
        if (queue.isNullOrEmpty()) return emptyList()
        val seen = HashSet<String>()
        if (!currentTrackId.isNullOrEmpty()) seen.add(currentTrackId)
        val out = ArrayList<TrackInfo>(minOf(queue.size, MAX_QUEUE_TRACKS))
        for (raw in queue) {
            if (out.size >= MAX_QUEUE_TRACKS) break
            val clean = sanitizeTrack(raw) ?: continue
            if (seen.add(clean.id)) out.add(clean)
        }
        return out
    }

    /** Sanitizes an incoming user entry, returning null if userId is invalid. */
    fun sanitizeUser(user: UserInfo): UserInfo? {
        if (!isValidId(user.userId)) return null
        return UserInfo(
            userId = user.userId,
            username = cleanName(user.username),
            isHost = user.isHost,
            isConnected = user.isConnected,
            picture = pictureOf(user.picture),
        )
    }

    /** Keeps what this app can use of the shared songs. The id of a sound goes into an address, so it holds nothing else. */
    fun sanitizeSounds(sounds: List<SharedSound>): List<SharedSound> = sounds.take(MAX_SHARED_SOUNDS).mapNotNull { sound ->
        when {
            !isValidId(sound.trackId) -> null
            SOUND_ID_REGEX.matches(sound.soundId) && sound.size in 1..MAX_SOUND_BYTES -> sound
            else -> SharedSound(sound.trackId)
        }
    }

    /** Sanitizes a complete RoomState from the server, returning null if required IDs are invalid. */
    fun sanitizeRoomState(state: RoomState): RoomState? {
        val code = cleanText(state.roomCode)
        if (code.isEmpty() || !isValidId(state.hostId)) return null
        val track = sanitizeTrack(state.currentTrack)
        val usersById = LinkedHashMap<String, UserInfo>()
        for (raw in state.users.take(MAX_PARTICIPANTS)) {
            val clean = sanitizeUser(raw) ?: continue
            usersById[clean.userId] = clean
        }
        return RoomState(
            roomCode = code,
            hostId = state.hostId,
            users = usersById.values.toList(),
            currentTrack = track,
            isPlaying = track != null && state.isPlaying,
            position = state.position.coerceIn(0L, MAX_DURATION_MS),
            lastUpdate = state.lastUpdate.coerceAtLeast(0L),
            volume = state.volume.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
            queue = sanitizeQueue(state.queue, track?.id),
            revision = state.revision.coerceAtLeast(0L),
            queueTitle = cleanText(state.queueTitle).takeIf { it.isNotEmpty() },
            settings = state.settings ?: RoomSettings(),
            ownerId = cleanText(state.ownerId).takeIf { it.isNotEmpty() },
            sounds = sanitizeSounds(state.sounds),
        )
    }

    /** Normalizes a room code (ignoring spaces/hyphens, mapping O->0 and I->1), or returns null. */
    fun normalizeRoomCode(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val normalized = text.uppercase()
            .replace(CODE_STRIP_REGEX, "")
            .replace('O', '0')
            .replace('I', '1')
        return normalized.takeIf { ROOM_CODE_REGEX.matches(it) }
    }

    /** The place in [AVATAR_COLORS] of somebody called [name], the same on every page and in the desktop client. */
    fun avatarColorIndex(name: String): Int {
        var sum = 0
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            sum = (sum + cp) and 0x7FFF_FFFF
            i += Character.charCount(cp)
        }
        return sum % AVATAR_COLORS.size
    }

    fun avatarColor(name: String): Int = AVATAR_COLORS[avatarColorIndex(name)]

    /** Initials for participant avatar circles: first letter of first and last word. */
    fun avatarInitials(name: String): String {
        val words = cleanName(name).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return "?"
        val first = firstLetter(words.first())
        if (words.size == 1) return first.uppercase()
        val last = firstLetter(words.last())
        return (first + last).uppercase()
    }

    /** Computes reconnect delay with fast recovery during the first two minutes. */
    fun reconnectDelayMs(
        attempt: Int,
        disconnectedForMs: Long,
        jitterFraction: Double = 0.0,
    ): Long {
        val shift = (attempt - 1).coerceIn(0, 6)
        val raw = 1_000L shl shift
        val cap = if (disconnectedForMs < RECONNECT_FAST_WINDOW_MS) {
            RECONNECT_FAST_MAX_DELAY_MS
        } else {
            RECONNECT_MAX_DELAY_MS
        }
        val base = minOf(raw, cap)
        val extra = (base * 0.5 * jitterFraction.coerceIn(0.0, 1.0)).toLong()
        return base + extra
    }

    private fun firstLetter(word: String): String {
        val cp = word.codePointAt(0)
        return String(Character.toChars(cp))
    }

    private fun utf8Bytes(s: String?): Int = if (s.isNullOrEmpty()) 0 else s.encodeToByteArray().size

    private fun utf8Length(cp: Int): Int =
        when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }

    private fun isJoiner(c: Int): Boolean = c == 0x200C || c == 0x200D

    // In the older spelling of Malayalam this pair makes one letter that often ends a name.
    private fun isFinalLetter(before: Int, c: Int): Boolean = before == 0x0D4D && c == 0x200D

    private fun isSpace(c: Int): Boolean =
        c in 0x09..0x0D || c == 0x20 || c == 0x85 || c == 0xA0 || c == 0x1680 ||
            c in 0x2000..0x200A || c == 0x2028 || c == 0x2029 || c == 0x202F ||
            c == 0x205F || c == 0x3000

    private fun isHidden(c: Int): Boolean =
        c in 0x00..0x1F || c in 0x7F..0x9F || c == 0xAD || c == 0x034F || c == 0x061C ||
            c in 0x115F..0x1160 || c in 0x17B4..0x17B5 || c in 0x180B..0x180F ||
            c == 0x200B || c in 0x200E..0x200F || c in 0x202A..0x202E || c in 0x2060..0x206F ||
            c == 0x2800 || c == 0x3164 || c in 0xFDD0..0xFDEF || c in 0xFE00..0xFE0E ||
            c == 0xFEFF || c == 0xFFA0 || c in 0xFFF0..0xFFFC ||
            c in 0x1BCA0..0x1BCA3 || c in 0x1D173..0x1D17A || c in 0xE0000..0xE0FFF

    private fun isMark(c: Int): Boolean =
        c in 0x0300..0x036F || c in 0x0483..0x0489 || c in 0x0591..0x05BD || c == 0x05BF ||
            c in 0x05C1..0x05C2 || c in 0x05C4..0x05C5 || c == 0x05C7 || c in 0x0610..0x061A ||
            c in 0x064B..0x065F || c == 0x0670 || c in 0x06D6..0x06DC || c in 0x06DF..0x06E4 ||
            c in 0x06E7..0x06E8 || c in 0x06EA..0x06ED || c == 0x0E31 || c in 0x0E34..0x0E3A ||
            c in 0x0E47..0x0E4E || c == 0x0EB1 || c in 0x0EB4..0x0EBC || c in 0x0EC8..0x0ECE ||
            c in 0x1AB0..0x1AFF || c in 0x1DC0..0x1DFF || c in 0x20D0..0x20FF ||
            c in 0x302A..0x302F || c in 0x3099..0x309A || c in 0xFE20..0xFE2F

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}

/** Server-compatible CRC-32 IEEE over the current and upcoming track IDs, each followed by '\n'. */
fun roomStateHash(
    currentTrackId: String?,
    queueIds: List<String>,
): Long {
    var crc = 0xFFFFFFFFL

    fun update(bytes: ByteArray) {
        for (byte in bytes) {
            crc = crc xor (byte.toLong() and 0xFFL)
            repeat(8) { crc = if (crc and 1L != 0L) (crc ushr 1) xor 0xEDB88320L else crc ushr 1 }
        }
    }

    val newline = byteArrayOf('\n'.code.toByte())
    if (currentTrackId != null) update(currentTrackId.encodeToByteArray())
    update(newline)
    for (id in queueIds) {
        update(id.encodeToByteArray())
        update(newline)
    }
    return crc xor 0xFFFFFFFFL
}

fun roomStateHashTracks(
    currentTrackId: String?,
    queue: List<TrackInfo>,
): Long = roomStateHash(currentTrackId, queue.map { it.id })

/** Tracks the highest applied playback revision and filters stale broadcasts. */
class PlaybackRevisionFilter(
    initialRevision: Long = 0L,
) {
    var revision: Long = initialRevision
        private set

    fun accept(candidate: Long): Boolean {
        if (candidate <= 0L) return true
        if (candidate < revision) return false
        revision = maxOf(revision, candidate)
        return true
    }

    fun reset(value: Long = 0L) {
        revision = value
    }
}

/** Reduces a sanitized sync_playback broadcast onto the current RoomState. */
object RoomProtocolReducer {
    fun reduce(
        state: RoomState,
        action: PlaybackActionPayload,
    ): RoomState {
        val updateTime = action.serverTime ?: state.lastUpdate
        val revision = maxOf(state.revision, action.revision)
        return when (action.action) {
            PlaybackActions.PLAY -> state.copy(
                isPlaying = true,
                position = (action.position ?: state.position).coerceIn(0L, RoomRules.MAX_DURATION_MS),
                lastUpdate = updateTime,
                revision = revision,
            )

            PlaybackActions.PAUSE -> state.copy(
                isPlaying = false,
                position = (action.position ?: state.position).coerceIn(0L, RoomRules.MAX_DURATION_MS),
                lastUpdate = updateTime,
                revision = revision,
            )

            PlaybackActions.SEEK -> state.copy(
                position = (action.position ?: state.position).coerceIn(0L, RoomRules.MAX_DURATION_MS),
                lastUpdate = updateTime,
                revision = revision,
            )

            PlaybackActions.CHANGE_TRACK -> {
                val track = RoomRules.sanitizeTrack(action.trackInfo)
                val nextQueue = if (action.replaceQueue || action.revision > 0L) {
                    RoomRules.sanitizeQueue(action.queue, track?.id)
                } else {
                    state.queue
                }
                state.copy(
                    currentTrack = track,
                    position = (action.position ?: 0L).coerceIn(0L, RoomRules.MAX_DURATION_MS),
                    isPlaying = false,
                    lastUpdate = updateTime,
                    queue = nextQueue,
                    queueTitle = RoomRules.cleanText(action.queueTitle).takeIf { it.isNotEmpty() },
                    revision = revision,
                )
            }

            PlaybackActions.UPDATE_TRACK -> {
                val updated = RoomRules.sanitizeTrack(action.trackInfo)
                if (updated != null && (state.currentTrack == null || state.currentTrack.id == updated.id)) {
                    state.copy(currentTrack = updated, revision = revision)
                } else {
                    state.copy(revision = revision)
                }
            }

            PlaybackActions.SYNC_QUEUE -> state.copy(
                queue = RoomRules.sanitizeQueue(action.queue, state.currentTrack?.id),
                queueTitle = RoomRules.cleanText(action.queueTitle).takeIf { it.isNotEmpty() },
                revision = revision,
            )

            PlaybackActions.QUEUE_ADD -> state.copy(
                queue = canonicalQueueAfterAdd(state.queue, state.currentTrack?.id, action),
                revision = revision,
            )

            PlaybackActions.QUEUE_REMOVE -> state.copy(
                queue = if (action.revision > 0L) {
                    RoomRules.sanitizeQueue(action.queue, state.currentTrack?.id)
                } else {
                    state.queue.filterNot { it.id == action.trackId }
                },
                revision = revision,
            )

            PlaybackActions.QUEUE_CLEAR -> state.copy(queue = emptyList(), revision = revision)

            // Spotishit keeps volume strictly local to each listener.
            PlaybackActions.SET_VOLUME -> state.copy(revision = revision)

            else -> state.copy(revision = revision)
        }
    }

    private fun canonicalQueueAfterAdd(
        current: List<TrackInfo>,
        currentTrackId: String?,
        action: PlaybackActionPayload,
    ): List<TrackInfo> {
        if (action.revision > 0L) return RoomRules.sanitizeQueue(action.queue, currentTrackId)
        val track = RoomRules.sanitizeTrack(action.trackInfo) ?: return current
        if (track.id == currentTrackId || current.any { it.id == track.id }) return current
        return if (action.insertNext == true) listOf(track) + current else current + track
    }
}

/** Reconciles the host's local queue with the canonical server queue, preserving unpublished tail items. */
fun reconcileHostQueue(
    published: List<TrackInfo>,
    local: List<TrackInfo>,
    canonical: List<TrackInfo>,
): List<TrackInfo> {
    fun keys(tracks: List<TrackInfo>): List<Pair<String, Int>> {
        val counts = mutableMapOf<String, Int>()
        return tracks.map { track ->
            val occurrence = counts[track.id] ?: 0
            counts[track.id] = occurrence + 1
            track.id to occurrence
        }
    }

    val publishedKeys = keys(published)
    val localKeys = keys(local)
    val publishedSet = publishedKeys.toSet()
    val localSet = localKeys.toSet()
    val canonicalEntries = keys(canonical).zip(canonical)
    val canonicalByKey = canonicalEntries.toMap()
    val retained = localKeys.zip(local).filter { (key, _) -> key !in publishedSet || key in canonicalByKey }.toMutableList()
    val localOrder = localKeys.filter { it in publishedSet }
    if (localOrder == publishedKeys.filter { it in localSet }) {
        val remoteOrder = ArrayDeque(canonicalEntries.filter { it.first in localSet && it.first in publishedSet })
        for (index in retained.indices) {
            if (retained[index].first in publishedSet) retained[index] = remoteOrder.removeFirst()
        }
    }
    val retainedKeys = retained.mapTo(mutableSetOf()) { it.first }
    for ((index, entry) in canonicalEntries.withIndex()) {
        if (entry.first in publishedSet) continue
        val next = canonicalEntries.asSequence().drop(index + 1).firstOrNull { it.first in retainedKeys }
        val insertion = next?.let { candidate -> retained.indexOfFirst { it.first == candidate.first } } ?: retained.size
        retained.add(if (index == 0) 0 else insertion, entry)
    }
    return retained.map { (key, track) -> if (key in publishedSet) canonicalByKey[key] ?: track else track }
}

/** Drift correction decision for a guest player. */
sealed interface DriftCorrection {
    data object None : DriftCorrection

    data class Soft(
        val speed: Float,
        val durationMs: Long,
    ) : DriftCorrection

    data class Seek(
        val positionMs: Long,
    ) : DriftCorrection
}

/**
 * Decides how a guest player should close the gap to [targetPositionMs].
 *
 * When [fixedSpeed] is true (bit-perfect, USB DAC, or hardware offload), speed is never altered
 * and only jumps past 250 ms are issued. Otherwise, drift from 12 ms (hysteresis down to 5 ms)
 * up to 750 ms is closed smoothly with at most +/-1.5% pitch-preserved speed change over ~5 s,
 * matching the desktop client.
 */
fun driftCorrection(
    currentPositionMs: Long,
    targetPositionMs: Long,
    isPlaying: Boolean,
    clockSynchronized: Boolean,
    fixedSpeed: Boolean = false,
    currentlyAdjusting: Boolean = false,
): DriftCorrection {
    val drift = targetPositionMs - currentPositionMs
    val absDrift = abs(drift)
    if (fixedSpeed) {
        return if (absDrift > RoomRules.DRIFT_FIXED_SPEED_JUMP_MS) {
            DriftCorrection.Seek(targetPositionMs.coerceAtLeast(0L))
        } else {
            DriftCorrection.None
        }
    }
    val deadband = if (currentlyAdjusting) RoomRules.DRIFT_STOP_NUDGE_MS else RoomRules.DRIFT_START_NUDGE_MS
    if (absDrift < deadband) return DriftCorrection.None
    if (!isPlaying || !clockSynchronized || absDrift > RoomRules.DRIFT_MAX_NUDGE_MS) {
        return DriftCorrection.Seek(targetPositionMs.coerceAtLeast(0L))
    }
    val speedDelta = (drift / RoomRules.DRIFT_NUDGE_HORIZON_MS)
        .coerceIn(-RoomRules.DRIFT_MAX_SPEED_DELTA, RoomRules.DRIFT_MAX_SPEED_DELTA)
    val duration = (absDrift / abs(speedDelta).coerceAtLeast(0.001f)).toLong().coerceAtMost(60_000L)
    return DriftCorrection.Soft(1f + speedDelta, duration)
}
