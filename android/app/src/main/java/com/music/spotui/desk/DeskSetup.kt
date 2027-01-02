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

package com.music.spotui.desk

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.currentStreamingQuality
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.dj.DeskDj
import com.music.spotui.drive.DriveCopies
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.lyrics.studio.StudioPrefs
import com.music.spotui.stream.DeskChoices
import com.music.spotui.stream.DeskTunes
import com.music.spotui.stream.ThemeStore
import com.music.spotui.vibes.savedColours
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a computer is given for its own settings when it connects, like a TV when it is paired: the icon,
 * the saved colours, the equalizer, the remembered effects, the lyrics settings and the timing of single
 * songs. It holds choices and counts only, nothing of the accounts, and no key or address of a service.
 */
internal object DeskSetup {
    private const val ICONS = "spotishit_app_icon"
    private const val SAVED_COLOURS = "saved"
    private const val SETTLE_MS = 100L

    /** Lyrics settings beside those that [StudioPrefs] lists, with what they are in a new install. */
    private val MORE_LYRICS: Map<String, Any> = mapOf(
        "style" to "studio", "dots" to true, "backing" to true, "smooth_scroll" to true, "romanized" to false, "offset" to 0,
        "auto_timing" to true, "translate" to false, "translate_online" to true, "translate_to" to "",
    )
    private val LYRICS_OPTIONS = StudioPrefs.LOOK_OPTIONS + StudioPrefs.PAGE_OPTIONS + StudioPrefs.BEHAVIOUR_OPTIONS + StudioPrefs.CLASSIC_OPTIONS
    private val LYRICS_KEYS = LYRICS_OPTIONS.map { it.key } + MORE_LYRICS.keys

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The songs whose timing changed since the computers were told last, and what they know already. */
    private val moved = LinkedHashSet<String>()
    private val known = HashMap<String, Int>()
    private val tellMoved = Runnable { tellMoved() }

    private val onIcon = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> DeskLink.setupChanged() }
    private val onColours = SharedPreferences.OnSharedPreferenceChangeListener { _, name -> if (name == SAVED_COLOURS) DeskLink.setupChanged() }
    private val onLyrics = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name != null && name.startsWith(StudioPrefs.PREFIX) && name.removePrefix(StudioPrefs.PREFIX) in LYRICS_KEYS) DeskLink.setupChanged()
    }
    private val onOffset = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        val id = LyricsTrackOffsets.catalogId(name) ?: return@OnSharedPreferenceChangeListener
        moved += id
        main.removeCallbacks(tellMoved)
        main.postDelayed(tellMoved, SETTLE_MS)
    }
    private var watched: List<Pair<SharedPreferences, SharedPreferences.OnSharedPreferenceChangeListener>> = emptyList()

    /** Answers the question `setup`. Not on the main thread. */
    fun answer(context: Context): JSONObject {
        val setup = JSONObject()
            .put("icon", DeskChoices.icon(context))
            .put("palettes", JSONArray(savedColours(context).map { (name, colours) -> JSONObject().put("name", name).put("palette", colours) }))
            .put("effects", DeskChoices.effects(context))
            .put("lyrics", lyrics(context))
            .put("offsets", JSONObject(LyricsTrackOffsets.all(context)))
            .put("quality", JSONObject().put("stream", nameOf(currentStreamingQuality(context))).put("download", nameOf(getDownloadQuality(context))))
            .put("djTalks", DeskDj.talks(context))
            .put("counts", counts(context))
        DeskChoices.putEqualizer(context, setup)
        return JSONObject().put("setup", setup)
    }

    /** The lyrics settings that differ from those of a new install, as they are stored. */
    private fun lyrics(context: Context): JSONObject {
        val store = StudioPrefs.prefs(context)
        val lyrics = JSONObject()
        for (option in LYRICS_OPTIONS) {
            val value: Any = if (option.default is Boolean) StudioPrefs.getBool(store, option.key) else StudioPrefs.getInt(store, option.key)
            if (value != option.default) lyrics.put(option.key, value)
        }
        // A font file that the listener added stays on this phone.
        for (font in listOf("font", "page_font")) if (lyrics.optInt(font) == StudioPrefs.FONT_ADDED) lyrics.remove(font)
        val stored = store.all
        for ((key, usual) in MORE_LYRICS) {
            val value = stored[StudioPrefs.PREFIX + key] ?: continue
            if (value::class == usual::class && value != usual) lyrics.put(key, value)
        }
        return lyrics
    }

    private fun counts(context: Context): JSONObject = JSONObject()
        .put("songs", DeskFiles.savedCount(context))
        .put("drive", DriveCopies.all(context).distinctBy { it.name.trackId }.size)
        .put("extensions", runCatching { DeskExtensions.store(context).state.value.run { (installed + advanced).count { it.enabled } } }.getOrDefault(0))
        .put("artists", DeskTunes.neverCount(context))

    /** The quality that a computer names as [nameOf] does, or null. */
    fun qualityNamed(name: String): StreamQuality? = listOf(StreamQuality.LOW, StreamQuality.HIGH, StreamQuality.LOSSLESS).firstOrNull { nameOf(it) == name }

    private fun nameOf(quality: StreamQuality): String = when (quality) {
        StreamQuality.LOW, StreamQuality.NORMAL -> "Data saver"
        StreamQuality.HIGH -> "High"
        StreamQuality.LOSSLESS -> "Lossless"
    }

    /** Takes the timing that a computer set for the lyrics of one song. Main thread. Returns whether it could be read. */
    fun take(context: Context, body: JSONObject): Boolean {
        val id = body.optString("id")
        if (!LyricsTrackOffsets.isCatalogId(id)) return false
        known[id] = body.optInt("ms").coerceIn(-LyricsTrackOffsets.LIMIT_MS, LyricsTrackOffsets.LIMIT_MS)
        if (LyricsTrackOffsets.get(context, id) != LyricsTrackOffsets.set(context, id, body.optInt("ms"))) SpicyLyrics.timingChanged()
        return true
    }

    private fun tellMoved() {
        val context = DeskLink.app ?: return
        for (id in moved.toList().also { moved.clear() }) {
            val ms = LyricsTrackOffsets.get(context, id)
            if (known.put(id, ms) != ms) DeskLink.tellAll("offset", JSONObject().put("id", id).put("ms", ms))
        }
    }

    /** Listens while a computer is connected. */
    fun watch(context: Context, on: Boolean) {
        main.post {
            if (on == watched.isNotEmpty()) return@post
            watched.forEach { (store, listener) -> store.unregisterOnSharedPreferenceChangeListener(listener) }
            known.clear()
            moved.clear()
            watched = if (!on) emptyList() else listOf(
                context.getSharedPreferences(ICONS, Context.MODE_PRIVATE) to onIcon,
                ThemeStore.prefs(context) to onColours,
                // Opened this way, settings of an earlier version are converted before anyone listens.
                StudioPrefs.prefs(context) to onLyrics,
                LyricsTrackOffsets.store(context) to onOffset,
            )
            watched.forEach { (store, listener) -> store.registerOnSharedPreferenceChangeListener(listener) }
        }
    }
}
