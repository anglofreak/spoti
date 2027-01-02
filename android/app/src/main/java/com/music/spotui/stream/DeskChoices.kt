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
import org.json.JSONArray
import org.json.JSONObject

/**
 * The listener's choices of this package that a linked computer is given for its own settings: the icon,
 * the equalizer, and every effect that is remembered.
 */
internal object DeskChoices {
    private const val MOST_SONGS = 500
    private const val SPEED_LIST = "speed_c:"
    private const val SPEED_SONG = "speed_t:"
    private const val FX_LIST = "fx_c:"
    private const val FX_SONG = "fx_t:"
    private const val PLAYLIST = "playlist:"
    private const val LIKED = "collection:tracks"
    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    /** The id of the app icon in use. */
    fun icon(context: Context): String = AppIcons.current(context)

    /** Adds the equalizer that is heard now, and mono and balance beside it. */
    fun putEqualizer(context: Context, setup: JSONObject) {
        val profile = SavedEqualizers.profile(context)
        setup.put(
            "equalizer",
            JSONObject().put("on", profile.on).put("bands", numbers(profile.bands))
                .put("preamp", number(profile.preamp)).put("bass", number(profile.bass)).put("preset", profile.preset),
        )
        val sound = SoundFx.prefs(context)
        setup.put("mono", sound.getBoolean("mono", false)).put("balance", number(sound.getFloat("balance", 0f).coerceIn(-1f, 1f)))
    }

    /**
     * The effects with their speeds, in the form of the message `sound`: that for all music, those of songs
     * by their catalog ids and those of lists by their addresses. What is saved but not heard, because the
     * setting for all music applies everywhere, is left out. The phone does not know when a choice was made,
     * so beyond [MOST_SONGS] songs any of them stay away.
     */
    fun effects(context: Context): JSONObject {
        val effects = JSONObject()
        heard(context, null, null).takeIf { values -> values.any { it != 0f } }?.let { effects.put("all", numbers(it)) }
        val names = SoundFx.prefs(context).all.keys
        fun owners(vararg kinds: String) = names.mapNotNullTo(LinkedHashSet()) { name -> kinds.firstOrNull(name::startsWith)?.let(name::removePrefix) }
        val songs = JSONObject()
        owners(FX_SONG, SPEED_SONG).filter { CATALOG_ID.matches(it) && SpeedsAndEffects.speedScope(context, it, null) == 2 }
            .take(MOST_SONGS).forEach { songs.put(it, numbers(heard(context, it, null))) }
        val lists = JSONObject()
        for (list in owners(FX_LIST, SPEED_LIST)) {
            val address = address(list) ?: continue
            if (SpeedsAndEffects.speedScope(context, null, list) == 1) lists.put(address, numbers(heard(context, null, list)))
        }
        return effects.put("songs", songs).put("lists", lists)
    }

    private fun heard(context: Context, track: String?, list: String?): FloatArray {
        val (speed, pitch) = SpeedsAndEffects.speedFor(context, track, list)
        return DeskSound.withSpeed(SpeedsAndEffects.fxFor(context, track, list).values.copyOf(), speed, pitch)
    }

    /** The address of a list by the name it has in this phone's settings, or null for a list that only the phone has. */
    private fun address(list: String): String? = when {
        list == LIKED -> "spotify:$LIKED"
        list.startsWith(PLAYLIST) && CATALOG_ID.matches(list.removePrefix(PLAYLIST)) -> "spotify:$list"
        else -> null
    }

    private fun numbers(values: FloatArray) = JSONArray().apply { values.forEach { put(number(it)) } }

    /** Written through its text, so 0.85 does not become 0.850000023841858. */
    private fun number(value: Float): Double = value.toString().toDouble()
}
