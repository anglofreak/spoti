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
import android.os.SystemClock
import com.music.spotui.desk.DeskLink
import com.music.spotui.tvsync.TvCast
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.log2
import org.json.JSONArray
import org.json.JSONObject

/**
 * The effect that this phone and a linked computer share: Nightcore, 8D, a speed set by hand. What is
 * shared is what the current song plays with, together with what it is remembered for: all music, the
 * list that plays, or the song. The equalizer stays with each device, because it belongs to the
 * headphones or speakers there.
 */
object DeskSound {
    private const val ALL = "all"
    private const val LIST = "list"
    private const val SONG = "song"

    /** The numbers of the same in [SpeedsAndEffects]. */
    private const val FOR_ALL = 0
    private const val FOR_LIST = 1
    private const val FOR_SONG = 2

    /** A computer that plays while it connects tells its effect within this time, without knowing the one here. */
    private const val GREETING_MS = 2_000L

    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    private const val SETTLE_MS = 40L

    /** Differences below this are only rounding. */
    private const val SAME = 0.006f

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val told = ConcurrentHashMap<String, Shared>()
    private val check = Runnable(::tellChanges)
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changed() }

    @Volatile
    private var watched: SharedPreferences? = null

    /**
     * The effect [values], with which the song [track] is heard, what it is remembered for ([of]), and
     * the catalog id of the song when it is remembered for one. The other side knows it [from] then on.
     */
    private class Shared(val values: FloatArray, val of: String, val id: String, val track: String?, val from: Long = 0L) {
        fun same(other: Shared) = of == other.of && id == other.id && alike(values, other.values)

        /** Written through the text of each number, so 0.85 does not become 0.850000023841858. */
        fun json(): JSONObject = JSONObject().put("fx", JSONArray().apply { values.forEach { put(it.toString().toDouble()) } })
            .put("of", of).apply { if (id.isNotEmpty()) put("id", id) }
    }

    /** Begins to tell the computers about changes. Called whenever one connects. */
    fun watch(context: Context) {
        if (watched != null) return
        watched = SoundFx.prefs(context.applicationContext).also { it.registerOnSharedPreferenceChangeListener(onSetting) }
    }

    /** What the computer [pairId] is told when it connects. */
    fun first(context: Context, pairId: String): JSONObject {
        val now = current(context)
        told[pairId] = Shared(now.values, now.of, now.id, now.track, SystemClock.elapsedRealtime() + GREETING_MS)
        return now.json()
    }

    /** What the current song plays with now. */
    fun now(context: Context): JSONObject = current(context).json()

    /** The computer [pairId] is gone, so nothing is known about it any more. */
    fun forget(pairId: String) {
        told.remove(pairId)
        if (DeskLink.active) return
        watched?.unregisterOnSharedPreferenceChangeListener(onSetting)
        watched = null
        main.removeCallbacks(check)
    }

    /** The settings or the song changed. Any thread. */
    @JvmStatic
    fun changed() {
        if (!DeskLink.active) return
        main.removeCallbacks(check)
        main.postDelayed(check, SETTLE_MS)
    }

    private fun tellChanges() {
        val context = SoundFx.context() ?: return
        val now = current(context)
        for (session in DeskLink.all()) {
            val before = told.put(session.pairId, now)
            if (before?.same(now) == true) continue
            // While the computer plays, its next song has the effect that is saved there. Only a choice made here changes it.
            if (before != null && before.track != now.track && TvCast.activePairId.value == session.pairId) continue
            // Another song brings its own effect along, which is no choice for what the computer plays.
            session.post("sound", JSONObject().put("sound", now.json().put("chosen", before != null && before.track == now.track)))
        }
    }

    /** How fast a song plays with [sound], as a computer gives it. */
    fun speedOf(sound: JSONObject?): Float = read(sound)?.let { SoundEffect(it).speedAndPitch()[0] } ?: 1f

    private fun read(sound: JSONObject?): FloatArray? {
        val list = sound?.optJSONArray("fx") ?: return null
        return FloatArray(SoundEffect.SIZE) { list.optDouble(it, 0.0).toFloat().takeIf(Float::isFinite) ?: 0f }
    }

    /**
     * Takes [sound], the effect of the computer [pairId], for what it is remembered for there. One for a
     * song that does not play now is only kept. It is [chosen] when the listener has just set it there, and
     * not when it only comes along with the music. Main thread.
     */
    fun take(context: Context, pairId: String, sound: JSONObject?, chosen: Boolean = true) {
        val values = read(sound) ?: return
        val now = PlayingSong.now()
        val isSpoken = SongTag.isSpoken(now.track)
        val id = sound?.optString("id").orEmpty().takeIf { sound?.optString("of") == SONG && CATALOG_ID.matches(it) }.orEmpty()
        if (id.isNotEmpty() && id != now.track && !(isSpoken && now.track.endsWith(":$id"))) {
            SpeedsAndEffects.replaceAt(context, FOR_SONG, id, null, isOn(values), values)
            return
        }
        val of = when {
            isSpoken -> SONG
            sound?.optString("of") == SONG && now.track != null -> SONG
            sound?.optString("of") == LIST && now.context != null -> LIST
            else -> ALL
        }
        val before = current(context)
        val taken = Shared(values, of, idOf(now, of), now.track)
        if (taken.same(before)) {
            told[pairId] = before
            return
        }
        // Whether the computer knew what is heard here, so that its listener has chosen something else instead.
        val isKnown = chosen && told[pairId]?.let { it.track == now.track && it.same(before) && SystemClock.elapsedRealtime() >= it.from } == true
        if (isSpoken) {
            // An episode has a speed of its own or that of all podcasts, which music never takes.
            val (speed, pitch) = SoundEffect(values).speedAndPitch()
            SpeedsAndEffects.setSpeed(context, SpeedsAndEffects.speedScope(context, now.track, null), now.track, null, speed, pitch)
        } else {
            // The same effect for something else: the listener has moved it there, so it no longer stands where it was.
            if (isKnown && alike(before.values, values)) leave(context, before.of, of, now)
            keep(context, now, of, values)
            // The song or its list has a choice of its own, which hides this one. It is dropped when the computer
            // knew it. Otherwise it stays, and the computer is told about it.
            if (isKnown && of != SONG && !alike(values(context), values)) {
                leave(context, SONG, of, now)
                if (of == ALL) leave(context, LIST, of, now)
            }
        }
        // Set before the change is noticed, so it is not told back; what could not be taken as it is, is.
        val after = current(context)
        told[pairId] = if (alike(after.values, values)) after else taken
        changed()
    }

    private fun isOn(values: FloatArray) = SoundEffect(values).run { changesSound() || changesSpeed() }

    private fun keep(context: Context, now: PlayingSong, of: String, values: FloatArray) {
        val on = isOn(values)
        when (of) {
            SONG -> SpeedsAndEffects.replaceAt(context, FOR_SONG, now.track, null, on, values)
            LIST -> SpeedsAndEffects.replaceAt(context, FOR_LIST, null, now.context, on, values)
            // The values of an effect that is switched off stay for the listener to switch on again.
            else -> SpeedsAndEffects.replaceAt(context, FOR_ALL, null, null, on, if (on) values else SpeedsAndEffects.fxValues(context))
        }
    }

    /** What the song that plays [now] was heard with stood for [old] and stands for [new] from now on. */
    private fun leave(context: Context, old: String, new: String, now: PlayingSong) {
        when (old) {
            SONG -> if (now.track != null) SpeedsAndEffects.clearSpeed(context, FOR_SONG, now.track, null)
            LIST -> if (now.context != null) SpeedsAndEffects.clearSpeed(context, FOR_LIST, null, now.context)
            else -> SpeedsAndEffects.leaveAllSongs(context, if (new == LIST) FOR_LIST else FOR_SONG)
        }
    }

    /** What the current song plays with, and what that is remembered for. */
    private fun current(context: Context): Shared {
        val now = PlayingSong.now()
        val of = when {
            SongTag.isSpoken(now.track) -> SONG
            else -> when (SpeedsAndEffects.speedScope(context, now.track, now.context)) {
                FOR_SONG -> SONG
                FOR_LIST -> LIST
                // The effect for all music is not heard with this song, and that is not to look as if there were none.
                else -> if (now.track != null && SpeedsAndEffects.allSongsRest(context)) SONG else ALL
            }
        }
        return Shared(values(context), of, idOf(now, of), now.track)
    }

    private fun idOf(now: PlayingSong, of: String): String = now.track?.takeIf { of == SONG && CATALOG_ID.matches(it) }.orEmpty()

    /** The effect of the current song in its 17 values, with a speed that was set by hand in the place of the effect's. */
    private fun values(context: Context): FloatArray {
        val now = PlayingSong.now()
        val values = SpeedsAndEffects.fxFor(context, now.track, now.context).values.copyOf()
        val (speed, pitch) = SpeedsAndEffects.speedFor(context, now.track, now.context)
        return withSpeed(values, speed, pitch)
    }

    /** [values] with the speed and pitch at which the song really plays. */
    internal fun withSpeed(values: FloatArray, speed: Float, pitch: Float): FloatArray {
        val (ownSpeed, ownPitch) = SoundEffect(values).speedAndPitch()
        if (abs(ownSpeed - speed) < SAME && abs(ownPitch - pitch) < SAME) return values
        val linked = abs(speed - pitch) < SAME && abs(speed - 1f) >= SAME
        values[SoundEffect.SPEED] = if (abs(speed - 1f) < SAME) 0f else speed
        values[SoundEffect.LINKED] = if (linked) 1f else 0f
        values[SoundEffect.SEMITONES] = if (linked || abs(pitch - 1f) < SAME) 0f else 12f * log2(pitch)
        return values
    }

    internal fun alike(a: FloatArray, b: FloatArray): Boolean = a.indices.all { abs(a[it] - b[it]) < SAME }
}
