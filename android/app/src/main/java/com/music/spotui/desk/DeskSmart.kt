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
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.ui.screens.LibraryPins
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps the smart playlists of this phone and of its linked computers the same. A computer that knows
 * them asks "smart" after it has connected and gets all of them in the form of a backup. From then on
 * each side tells the other every change: the event "smart" with an "id", and in "list" the smart
 * playlist or null for one that was deleted.
 *
 * What differs after a time apart is brought together by the computer, which remembers what both sides
 * had. Of one that was changed on both sides the computer's holds, and one that was changed on one side
 * and deleted on the other is kept. This phone takes what it is told then, and remembers nothing.
 */
internal object DeskSmart {
    /** Answers [session] with all smart playlists, and tells it their changes from now on. Fails when they cannot be read. */
    fun answer(context: Context, session: DeskSession, reply: (Result<JSONObject>) -> Unit) {
        runCatching {
            SmartPlaylists.share(context) { lists ->
                reply(Result.success(lists))
                session.knowsSmart = true
            }
        }.onFailure { reply(Result.failure(it)) }
    }

    /** Tells the computers what differs between [before] and [now], except the one that it came [from]. */
    fun tell(before: List<SmartPlaylist>, now: List<SmartPlaylist>, from: DeskSession?) {
        val others = DeskLink.all().filter { it !== from && it.knowsSmart }
        if (others.isEmpty()) return
        fun tellAll(id: String, list: JSONObject?) = others.forEach {
            it.post("smart", JSONObject().put("id", id).put("list", list ?: JSONObject.NULL))
        }
        for (list in now) {
            val told = SmartPlaylists.shared(list)
            val known = before.firstOrNull { it.id == list.id }
            // The picture shows the songs of an account and is not told.
            if (known == null || SmartPlaylists.shared(known).toString() != told.toString()) tellAll(list.id, told)
        }
        for (list in before) if (now.none { it.id == list.id }) tellAll(list.id, null)
    }

    /** Takes a change that the computer of [session] tells, with the checks of a backup. */
    fun take(context: Context, session: DeskSession, body: JSONObject) {
        val id = body.optString("id")
        if (!session.knowsSmart || !SmartPlaylists.isId(id) || !body.has("list")) return
        if (body.isNull("list")) {
            if (SmartPlaylists.delete(context, id, session) != null) PlaylistEdit.inBackground { LibraryPins.forget(context, "entry:$id") }
            return
        }
        val list = body.optJSONObject("list") ?: return
        SmartPlaylists.apply(context, JSONObject().put("lists", JSONArray().put(list.put("id", id))), session)
    }
}
