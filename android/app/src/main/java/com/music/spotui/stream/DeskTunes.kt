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

package com.music.spotui.stream

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.desk.DeskLink
import com.music.spotui.library.BlockedArtists
import com.music.spotui.tvsync.TvCast
import org.json.JSONObject

/**
 * What the listener decided about single songs and artists (volume, start, end, never play), shared with
 * the linked computers. Songs go by their catalog id; those without one stay on this phone, and so does
 * the choice of a source.
 *
 * A computer keeps artists by their catalog id, this phone by name and, when it is known, the id (see
 * [BlockedArtists]). Until then an artist is called `name=` and the name in lower case.
 */
internal object DeskTunes {
    private const val SONGS = "songs"
    private const val ARTISTS = "artists"
    private const val BY_NAME = "name="
    private const val LONGEST_MS = 24 * 3_600_000L
    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** What the computers know already, by the name of the message and of its subject. */
    private val known = HashMap<String, String?>()

    /** The settings that changed since the computers were told last. */
    private val changed = LinkedHashSet<String>()
    private var watched: SharedPreferences? = null
    private val tell = Runnable { tellChanges() }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name != null && subject(name) != null) {
            changed += name
            main.removeCallbacks(tell)
            main.post(tell)
        }
    }

    /** Everything that is set, for the question `tunes`. */
    fun answer(context: Context): JSONObject {
        val songs = JSONObject()
        val never = mapOf(SONGS to JSONObject(), ARTISTS to JSONObject())
        for ((name, value) in Tune.prefs(context).all) {
            val (kind, id) = subject(name) ?: continue
            if (kind == null) {
                if (!songs.has(id)) tune(context, id)?.let { songs.put(id, it) }
            } else {
                never.getValue(kind).put(if (kind == ARTISTS) idOf(context, id) else id, value.toString())
            }
        }
        return JSONObject().put("songs", songs).put("never", JSONObject().put(SONGS, never[SONGS]).put(ARTISTS, never[ARTISTS]))
    }

    /** How many songs and artists are never played. */
    fun neverCount(context: Context): Int = Tune.prefs(context).all.keys.count { name -> subject(name)?.first != null }

    /** Takes the change [event] of a computer. Main thread. Returns whether it could be read. */
    fun take(context: Context, event: String, body: JSONObject): Boolean {
        val id = body.optString("id").trim()
        if (event == "tune") {
            if (!CATALOG_ID.matches(id)) return false
            val tune = body.optJSONObject("tune")
            Tune.setGain(context, id, tune?.optDouble("db", 0.0)?.takeIf { it.isFinite() }?.toFloat() ?: 0f)
            Tune.setTrim(context, id, tune.moment("start"), tune.moment("end"))
            known["tune:$id"] = tune(context, id)?.toString()
            return true
        }
        val name = if (body.isNull("name")) null else body.optString("name").trim().take(200)
        when (body.optString("kind")) {
            SONGS -> {
                if (!CATALOG_ID.matches(id)) return false
                Tune.blockTrack(context, id, name, name != null)
                known["$SONGS:$id"] = name
                if (name != null) leave { it.track == id }
            }
            ARTISTS -> {
                val key = if (name.isNullOrEmpty()) keyOf(context, id) else Tune.artistKey(name)
                if (key.isNullOrEmpty()) return false
                val shown = name?.ifEmpty { key }
                BlockedArtists.set(context, id.takeIf(CATALOG_ID::matches).orEmpty(), shown ?: key, shown != null)
                known["$ARTISTS:$key"] = shown
                if (name != null) leave { Tune.artistKey(SongTag.lead(it.artist)) == key }
            }
            else -> return false
        }
        return true
    }

    /** Listens while a computer is connected. */
    fun watch(context: Context, on: Boolean) {
        main.post {
            if (on == (watched != null)) return@post
            known.clear()
            changed.clear()
            watched?.unregisterOnSharedPreferenceChangeListener(listener)
            watched = if (on) Tune.prefs(context).also { it.registerOnSharedPreferenceChangeListener(listener) } else null
        }
    }

    /** Tells what changed here. What a computer has just said itself is not sent back. */
    private fun tellChanges() {
        val context = DeskLink.app ?: return
        val names = changed.toList().also { changed.clear() }
        for ((kind, id) in names.mapNotNull(::subject).distinct()) {
            val value = if (kind == null) tune(context, id)?.toString() else Tune.prefs(context).getString(setting(kind, id), null)
            val about = "${kind ?: "tune"}:$id"
            if (about in known && known[about] == value) continue
            known[about] = value
            if (kind == null) {
                DeskLink.tellAll("tune", JSONObject().put("id", id).put("tune", tune(context, id) ?: JSONObject.NULL))
            } else {
                val subject = if (kind == ARTISTS) idOf(context, id) else id
                DeskLink.tellAll("never", JSONObject().put("kind", kind).put("id", subject).put("name", value ?: JSONObject.NULL))
            }
        }
    }

    /** What the setting [name] is about: null, "songs" or "artists", and the song's id or the artist's key. */
    private fun subject(name: String): Pair<String?, String>? {
        val id = name.substringAfter(':', "")
        return when (name.substringBefore(':') + ":") {
            Tune.GAIN, Tune.TRIM -> if (CATALOG_ID.matches(id)) null to id else null
            Tune.BLOCKED_SONG -> if (CATALOG_ID.matches(id)) SONGS to id else null
            Tune.BLOCKED_ARTIST -> if (id.isNotEmpty()) ARTISTS to id else null
            else -> null
        }
    }

    private fun setting(kind: String, id: String): String = (if (kind == SONGS) Tune.BLOCKED_SONG else Tune.BLOCKED_ARTIST) + id

    /** The volume, start and end of the song [id], or null when none is set. */
    private fun tune(context: Context, id: String): JSONObject? {
        val out = JSONObject()
        val gain = Tune.gain(context, id)
        val (start, end) = Tune.trim(context, id)
        if (gain != 0f) out.put("db", gain.toString().toDouble())
        if (start > 0L) out.put("start", start)
        if (end > 0L) out.put("end", end)
        return out.takeIf { it.length() > 0 }
    }

    private fun JSONObject?.moment(name: String): Long = (this?.optLong(name) ?: 0L).coerceIn(0L, LONGEST_MS)

    /** The song that plays here ends when it is one that shall never play, as after the same choice on this phone. */
    private fun leave(isIt: (PlayingSong) -> Boolean) {
        if (TvCast.active || SpeakerCast.active || RemoteFollow.live || !Tune.playing()) return
        if (isIt(PlayingSong.now())) Tune.step(true)
    }

    // ---- The ids of artists ----

    private fun idOf(context: Context, key: String): String = BlockedArtists.idOf(context, key) ?: (BY_NAME + key)

    private fun keyOf(context: Context, id: String): String? =
        if (id.startsWith(BY_NAME)) id.removePrefix(BY_NAME) else BlockedArtists.keyOf(context, id)
}
