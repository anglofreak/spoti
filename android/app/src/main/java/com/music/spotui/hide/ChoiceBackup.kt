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

package com.music.spotui.hide

import android.content.Context
import com.metrolist.spotify.SpotifyCollection
import com.music.spotui.di.CurrentSongState
import org.json.JSONArray
import org.json.JSONObject

/** The part of a backup with the listener's choices about songs and playlists. */
object ChoiceBackup {
    private val SETS = listOf(SpotifyCollection.HIDDEN, SpotifyCollection.TASTE)

    /** The choices that only this phone knows, for a backup, or null without any. Those of the account come back with it. */
    @JvmStatic
    fun collect(context: Context): JSONObject? {
        val all = ChoiceStore.open(context)
        val own = JSONObject()
        for (name in SETS) {
            val choices = all[name].held.filter { it.place != Choice.Place.ACCOUNT }
            if (choices.isNotEmpty()) own.put(name, JSONArray().apply { choices.forEach { put(JSONObject().put("uri", it.uri).put("in", it.context)) } })
        }
        return own.takeIf { it.length() > 0 }
    }

    /** Adds the choices of a backup made by [collect] to those on this phone. They stay on the phone, as they were. */
    @JvmStatic
    fun apply(context: Context, saved: JSONObject) {
        ChoiceStore.change(context) { all ->
            SETS.fold(all) { next, name -> saved.optJSONArray(name)?.let { next.with(name, next[name].joinedBy(it)) } ?: next }
        }
        CurrentSongState.shared?.checkHidden()
    }

    private fun ChoiceSet.joinedBy(saved: JSONArray): ChoiceSet {
        val next = LinkedHashMap(choices)
        for (i in 0 until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val choice = Choice(item.optString("uri"), item.optString("in"), Choices.clock(), place = Choice.Place.PHONE)
            if (choice.uri.isNotEmpty() && next[choice.key]?.removed != false) next[choice.key] = choice
        }
        return copy(choices = next)
    }
}
