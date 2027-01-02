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
package com.music.spotui.smart

import android.content.Context
import android.util.Log
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistEditLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The songs of smart playlists. They are found out when somebody opens or plays one ([find]); the last
 * result lies in a file of the cache folder, so that the page has its songs at once ([kept]).
 */
internal object SmartResults {
    private const val TAG = "SpotishitSmart"
    private const val FOLDER = "smart-playlists"

    private val json = Json { ignoreUnknownKeys = true }

    /** A result with the account and the rules that it belongs to. */
    @Serializable
    private class Kept(val account: String, val rules: String, val songs: List<SongsModel>)

    /** The last result of [list], or null when there is none for its rules and the signed-in account. Blocking. */
    fun kept(context: Context, list: SmartPlaylist): List<SongsModel>? {
        SmartFromPhone.songs(context, list)?.let { return it }
        val file = file(context, list.id)
        if (!file.isFile) return null
        return runCatching {
            val text = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }
            json.decodeFromString(Kept.serializer(), text)
        }.onFailure {
            Log.w(TAG, "a kept result could not be read: ${it.message}")
            file.delete()
        }.getOrNull()?.takeIf { it.rules == list.rules && it.account == HomeCache.accountOwner(context) }?.songs
    }

    /** Finds out the songs of [list] and keeps them; on a TV they are those that its phone found. Ends early when the calling coroutine is cancelled. */
    suspend fun find(context: Context, list: SmartPlaylist): List<SongsModel> {
        val criteria = list.criteria() ?: return emptyList()
        val app = context.applicationContext
        withContext(Dispatchers.IO) { SmartFromPhone.songs(app, list)?.also { note(app, list, HomeCache.accountOwner(app), it) } }?.let { return it }
        val account = HomeCache.accountOwner(app)
        val library = SmartLibrary.read(app, SmartNeeds.of(criteria))
        return withContext(Dispatchers.Default) {
            library.find(criteria, seedOf(list)) { ensureActive() }.songs
        }.also { songs -> withContext(Dispatchers.IO) { keep(app, list, account, songs) } }
    }

    private fun keep(app: Context, list: SmartPlaylist, account: String, songs: List<SongsModel>) {
        // Another account was signed in while the songs were read.
        if (account != HomeCache.accountOwner(app)) return
        if (kept(app, list) != songs) {
            runCatching {
                AtomicFiles.write(file(app, list.id)) { out ->
                    val packed = GZIPOutputStream(out)
                    packed.write(json.encodeToString(Kept.serializer(), Kept(account, list.rules, songs)).toByteArray())
                    // The file is closed by its writer.
                    packed.finish()
                }
            }.onFailure { Log.w(TAG, "a result was not kept: ${it.message}") }
        }
        note(app, list, account, songs)
    }

    /** Keeps the picture that [list] has with [songs] of [account]. */
    private fun note(app: Context, list: SmartPlaylist, account: String, songs: List<SongsModel>) {
        val cover = coverOf(songs)
        // [list] may be older than what is stored. A picture that is the same is not written again.
        SmartPlaylists.update(app, list.id) { if (it.rules == list.rules) it.copy(cover = cover, coverOwner = account) else it }
    }

    /** The picture of a list with [songs]: made of the first four albums, as for playlists without a picture of their own. */
    internal fun coverOf(songs: List<SongsModel>): String {
        val covers = songs.map { it.coverUri }
        return PlaylistEditLogic.followingCover("", covers) ?: covers.firstOrNull { it.isNotBlank() }.orEmpty()
    }

    fun forget(context: Context, id: String) {
        file(context, id).delete()
    }

    private fun file(context: Context, id: String) = File(File(context.cacheDir, FOLDER), id)
}
