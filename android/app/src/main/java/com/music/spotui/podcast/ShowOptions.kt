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

package com.music.spotui.podcast

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * What the listener chose for a single podcast: whether new episodes are announced ([tells]) and
 * downloaded ([downloads]), and whether episodes that were heard to the end are passed over when
 * the podcast plays on ([replays]). Stored on this device in `spotishit_show_options`.
 */
internal object ShowOptions {
    private const val PREFS = "spotishit_show_options"
    private const val TELL = "tell:"
    private const val DOWNLOAD = "download:"
    private const val PASS = "pass:"
    private const val LOADED = "loaded:"
    private const val LIMIT = "limit"

    /** The numbers of episodes that the official app offers, 0 for all, and the one it begins with. */
    val LIMITS = listOf(1, 2, 3, 5, 10, 0)
    private const val DEFAULT_LIMIT = 3

    private val _revision = MutableStateFlow(0)

    /** Changes with every choice, so pages can redraw. */
    val revision: StateFlow<Int> = _revision

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Since when new episodes of [showId] are announced, or 0. */
    fun tellsSince(context: Context, showId: String): Long = prefs(context).getLong(TELL + showId, 0L)

    /** Since when new episodes of [showId] are downloaded, or 0. */
    fun downloadsSince(context: Context, showId: String): Long = prefs(context).getLong(DOWNLOAD + showId, 0L)

    fun tells(context: Context, showId: String): Boolean = tellsSince(context, showId) > 0L

    fun downloads(context: Context, showId: String): Boolean = downloadsSince(context, showId) > 0L

    /** Whether episodes that were heard to the end play again when they come up in the podcast. On by default. */
    fun replays(context: Context, showId: String): Boolean = !prefs(context).getBoolean(PASS + showId, false)

    fun setTells(context: Context, showId: String, on: Boolean) = since(context, TELL + showId, on)

    fun setDownloads(context: Context, showId: String, on: Boolean) = since(context, DOWNLOAD + showId, on)

    fun setReplays(context: Context, showId: String, on: Boolean) = change(context) {
        if (on) remove(PASS + showId) else putBoolean(PASS + showId, true)
    }

    /** Ends what depends on following [showId]. */
    fun unfollowed(context: Context, showId: String) {
        if (!tells(context, showId) && !downloads(context, showId)) return
        change(context) { remove(TELL + showId).remove(DOWNLOAD + showId) }
    }

    /** The podcasts whose new episodes are downloaded. */
    fun downloading(context: Context): Set<String> =
        prefs(context).all.filter { (key, since) -> key.startsWith(DOWNLOAD) && (since as? Long ?: 0L) > 0L }.keys.mapTo(HashSet()) { it.removePrefix(DOWNLOAD) }

    /** How many of a podcast's episodes that were downloaded by themselves are kept, or 0 for all. */
    fun limit(context: Context): Int = prefs(context).getInt(LIMIT, DEFAULT_LIMIT)

    fun setLimit(context: Context, episodes: Int) = change(context) { putInt(LIMIT, episodes) }

    /** The episodes of [showId] that were downloaded by themselves, the last one at the end. */
    fun loaded(context: Context, showId: String): List<String> = prefs(context).getString(LOADED + showId, null)?.split(' ')?.filter { it.isNotBlank() }.orEmpty()

    fun setLoaded(context: Context, showId: String, episodes: List<String>) =
        prefs(context).edit().apply { if (episodes.isEmpty()) remove(LOADED + showId) else putString(LOADED + showId, episodes.joinToString(" ")) }.apply()

    /** Whether any podcast is watched for new episodes. */
    fun watchesAny(context: Context): Boolean = prefs(context).all.keys.any { it.startsWith(TELL) || it.startsWith(DOWNLOAD) }

    private fun since(context: Context, key: String, on: Boolean) = change(context) {
        if (on) putLong(key, System.currentTimeMillis()) else remove(key)
    }

    private inline fun change(context: Context, edit: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs(context).edit().apply(edit).apply()
        _revision.update { it + 1 }
    }
}
