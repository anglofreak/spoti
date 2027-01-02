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

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.PrivateSession
import com.music.spotui.queue.SavedQueues
import java.io.File
import kotlinx.serialization.json.Json

/**
 * Private on-device storage for Listen together (open-door default, resumable seat,
 * and the held-own-queue flag). Stored in `spotishit_room_private.xml`, which is excluded from
 * cloud backups and device transfers, and uses synchronous `commit()` for seat and own-queue
 * markers so a force-kill right after joining never loses them.
 */
class AndroidRoomStorage(context: Context) : RoomStorage {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** "Accept everyone with the link" is ON by default per owner decision (2026-12-30). */
    override var openDoorDefault: Boolean
        get() = prefs.getBoolean(KEY_OPEN_DOOR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OPEN_DOOR, value).apply()
        }

    override var savedSeat: SavedRoomSeat?
        get() {
            val code = prefs.getString(KEY_SEAT_CODE, null) ?: return null
            val uid = prefs.getString(KEY_SEAT_UID, null) ?: return null
            val token = prefs.getString(KEY_SEAT_TOKEN, null) ?: return null
            val isHost = prefs.getBoolean(KEY_SEAT_HOST, false)
            val hostName = prefs.getString(KEY_SEAT_HOST_NAME, "") ?: ""
            val savedAt = prefs.getLong(KEY_SEAT_AT, 0L)
            if (code.isBlank() || uid.isBlank() || token.isBlank() || savedAt <= 0L) return null
            return SavedRoomSeat(code, uid, token, isHost, hostName, savedAt)
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove(KEY_SEAT_CODE)
                    .remove(KEY_SEAT_UID)
                    .remove(KEY_SEAT_TOKEN)
                    .remove(KEY_SEAT_HOST)
                    .remove(KEY_SEAT_HOST_NAME)
                    .remove(KEY_SEAT_AT)
            } else {
                editor.putString(KEY_SEAT_CODE, value.roomCode)
                    .putString(KEY_SEAT_UID, value.userId)
                    .putString(KEY_SEAT_TOKEN, value.sessionToken)
                    .putBoolean(KEY_SEAT_HOST, value.isHost)
                    .putString(KEY_SEAT_HOST_NAME, value.hostName)
                    .putLong(KEY_SEAT_AT, value.savedAtMs)
            }
            editor.commit()
        }

    override var savedOwnQueueActive: Boolean
        get() = prefs.getBoolean(KEY_OWN_HELD, false)
        set(value) {
            prefs.edit().putBoolean(KEY_OWN_HELD, value).commit()
        }

    companion object {
        const val PREFS_NAME = "spotishit_room_private"
        private const val KEY_OPEN_DOOR = "open_door"
        private const val KEY_SEAT_CODE = "seat_code"
        private const val KEY_SEAT_UID = "seat_uid"
        private const val KEY_SEAT_TOKEN = "seat_token"
        private const val KEY_SEAT_HOST = "seat_host"
        private const val KEY_SEAT_HOST_NAME = "seat_host_name"
        private const val KEY_SEAT_AT = "seat_at"
        private const val KEY_OWN_HELD = "own_queue_held"
    }
}

/**
 * What a guest listened to before the room: the queue with its song and second, and what belongs to
 * it. It is written down before the first song of the room, so it also comes back when the app was
 * ended meanwhile. The host's queue is their own and is never held.
 *
 * Audio settings that rest in a room (crossfade, Automix, skip silence, speed, nightcore, A-B loop,
 * offload; see [RoomGate]) are never changed in the preferences, so they come back by themselves.
 */
object RoomOwnState {
    const val FILE_NAME = "room-own-state.json"

    private val json = Json { ignoreUnknownKeys = true }

    /** Whether a queue is held. Looks for the file only. */
    fun isHeld(context: Context): Boolean = stateFile(context).isFile

    /** Writes the queue of [state] down. Without one there is nothing to bring back. Main thread. */
    fun hold(
        context: Context,
        state: CurrentSongState,
        storage: RoomStorage,
        positionMs: Long = SongPlayer.getCurrentPosition().coerceAtLeast(0L),
    ): Boolean {
        val own = SavedQueues.snapshot(state, positionMs) ?: return false
        if (!write(context, own)) return false
        storage.savedOwnQueueActive = true
        return true
    }

    /** The held queue, or null when there is none or it cannot be read. */
    fun read(context: Context): SavedQueues.Snapshot? {
        val file = stateFile(context)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString(SavedQueues.Snapshot.serializer(), file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /**
     * Gives the held queue back. A song of the room that is [heard] plays to its end, and the own
     * queue goes on after it; otherwise its song waits, paused, at the second it was left at.
     * Returns false when nothing was held. Main thread.
     */
    fun giveBack(context: Context, state: CurrentSongState, storage: RoomStorage, heard: SongsModel? = null): Boolean {
        val own = read(context)
        clear(context, storage)
        if (own == null) return false
        RoomGate.asInternal {
            SavedQueues.put(state, own, plays = heard != null, heard = heard)
            if (heard == null) {
                // The player still holds a song of the room, which Play would go on with.
                if (SongPlayer.currentRequest.isNotBlank()) SongPlayer.cueAfterListEnd(own.song.url)
                SongPlayer.handOverStart(own.song.url, own.positionMs)
            }
        }
        return true
    }

    /** Another list plays by now: the held queue goes to the saved ones, as when that list had replaced it. */
    fun setAside(context: Context, state: CurrentSongState?, storage: RoomStorage) {
        val own = read(context)
        clear(context, storage)
        if (own == null) return
        state?.setTrackRepeat(own.trackRepeat)
        if (!PrivateSession.active()) SavedQueues.keep(own)
    }

    private fun clear(context: Context, storage: RoomStorage) {
        storage.savedOwnQueueActive = false
        runCatching { stateFile(context).delete() }
    }

    internal fun write(context: Context, own: SavedQueues.Snapshot): Boolean =
        runCatching {
            val encoded = json.encodeToString(SavedQueues.Snapshot.serializer(), own).encodeToByteArray()
            AtomicFiles.write(stateFile(context)) { out -> out.write(encoded) }
            true
        }.getOrDefault(false)

    internal fun stateFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
}
