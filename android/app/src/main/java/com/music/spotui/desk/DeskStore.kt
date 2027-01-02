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
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvSyncStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A computer that runs the Spotishit extension for Spicetify and is linked with this phone. */
@Serializable
data class LinkedDesk(
    /** The name of the link, known to both sides. */
    val pairId: String,
    /** The computer's own id, which stays when it is linked again. */
    val deskId: String,
    val name: String,
    /** The pair key as Base64. */
    val key: String,
    /** The id under which the computer's Spotify app is listed among the account's Connect devices. */
    val connectId: String = "",
    val linkedAtMs: Long = 0L,
)

/** The computers linked with this phone. */
object DeskStore {
    private const val PREFS = "spotishit_desks"
    private const val LINKED = "linked"
    private const val BACKGROUND = "background"

    private val linked = MutableStateFlow<List<LinkedDesk>?>(null)
    private val reachable = MutableStateFlow(true)

    /** The linked computers, for pages; read with [all] first. */
    val flow: StateFlow<List<LinkedDesk>?> = linked

    /** Whether the phone stays reachable for its computers while the app is closed. */
    val background: StateFlow<Boolean> = reachable

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun all(context: Context): List<LinkedDesk> = linked.value ?: run {
        val prefs = prefs(context)
        reachable.value = prefs.getBoolean(BACKGROUND, true)
        val saved = prefs.getString(LINKED, null)
        val read = saved?.let { runCatching { TvSyncStore.json.decodeFromString<List<LinkedDesk>>(it) }.getOrNull() }.orEmpty()
        linked.value = read
        read
    }

    fun find(context: Context, pairId: String): LinkedDesk? = all(context).firstOrNull { it.pairId == pairId }

    /** Adds or changes [desk]. A computer that is linked again takes the place of its earlier link. */
    @Synchronized
    fun put(context: Context, desk: LinkedDesk) =
        save(context, all(context).filterNot { it.pairId == desk.pairId || it.deskId == desk.deskId } + desk)

    @Synchronized
    fun remove(context: Context, pairId: String) = save(context, all(context).filterNot { it.pairId == pairId })

    private fun save(context: Context, desks: List<LinkedDesk>) {
        if (desks == linked.value) return
        prefs(context).edit().putString(LINKED, TvSyncStore.json.encodeToString(desks)).apply()
        linked.value = desks
    }

    fun setBackground(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(BACKGROUND, on).apply()
        reachable.value = on
    }

    /** Whether a computer can reach this phone while the app is closed. */
    fun staysReachable(context: Context): Boolean =
        !TvMode.isTv(context) && all(context).isNotEmpty() && reachable.value
}
