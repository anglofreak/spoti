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
package com.music.spotui.tags

import android.content.Context
import android.util.Log
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.queue.QueueTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.NoSuchFileException

/**
 * The listener's own tags on songs. One file lists the songs of each tag, so "which songs have this
 * tag" is one look into it ([songsWith]). The file is read when somebody asks and nothing of it stays
 * in memory; without a tag there is no file. All functions that read or write are blocking.
 */
object SongTags {
    private const val LOG = "SpotishitTags"
    private const val FILE = "song-tags.json"

    /** The longest name of a tag. */
    const val MAX_NAME = 30

    private val lock = Any()
    private val changes = MutableStateFlow(0)

    /** Grows with every change, for pages that show tags. */
    val revision: StateFlow<Int> = changes.asStateFlow()

    /** Makes the changes one at a time, in their order, also after the sheet they came from has closed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** What a tag knows [song] by: its id in the catalog, or its address when it has none. */
    fun keyOf(song: SongsModel): String = QueueTools.trackIdOf(song) ?: song.url

    /** Whether there is any tag. Looks for the file only. */
    fun exist(context: Context): Boolean = file(context).exists()

    /** Every tag with the keys of its songs, by name. */
    fun all(context: Context): Map<String, Set<String>> = synchronized(lock) { read(context) }
        .toSortedMap(String.CASE_INSENSITIVE_ORDER)

    /** The keys ([keyOf]) of the songs with [tag]. */
    fun songsWith(context: Context, tag: String): Set<String> = synchronized(lock) { read(context)[tag].orEmpty() }

    /** Gives the song [key] the tag called [tag], or takes it away. A tag without songs is gone. */
    fun set(context: Context, key: String, tag: String, on: Boolean) = change(context) { tags ->
        val name = nameOf(tags, tag)
        if (key.isEmpty() || name.isEmpty()) return@change
        if (on) {
            tags.getOrPut(name) { LinkedHashSet() } += key
        } else {
            tags[name]?.remove(key)
            if (tags[name].isNullOrEmpty()) tags.remove(name)
        }
    }

    /** The same as [set], without waiting for it. */
    fun setLater(context: Context, key: String, tag: String, on: Boolean) {
        val app = context.applicationContext
        writes.launch { set(app, key, tag, on) }
    }

    /** How [typed] is written as a tag: the one of [tags] that differs in capitals only, or without needless spaces. */
    fun nameOf(tags: Map<String, *>, typed: String): String {
        // An emoji takes two places and is not cut in half.
        val name = typed.trim().replace(SPACES, " ").take(MAX_NAME).trimEnd { it.isWhitespace() || it.isHighSurrogate() }
        return tags.keys.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
    }

    /** Everything for a backup, or null without tags. */
    @JvmStatic
    fun collect(context: Context): JSONObject? =
        if (exist(context)) synchronized(lock) { read(context) }.takeIf { it.isNotEmpty() }?.let(::write) else null

    /** Adds the tags of a backup made by [collect] to those on this phone. */
    @JvmStatic
    fun apply(context: Context, saved: JSONObject) = change(context) { tags ->
        for ((tag, keys) in parse(saved)) {
            val name = nameOf(tags, tag)
            if (name.isNotEmpty()) tags.getOrPut(name) { LinkedHashSet() } += keys
        }
    }

    private fun change(context: Context, edit: (MutableMap<String, MutableSet<String>>) -> Unit) {
        synchronized(lock) {
            val tags = try {
                load(context)
            } catch (error: IOException) {
                // The file is there but cannot be read now. Writing would lose what it holds.
                Log.w(LOG, "reading failed: ${error.message}")
                return
            }
            val before = tags.values.sumOf { it.size }
            edit(tags)
            // One change adds songs or takes one away, so an equal number means that nothing changed.
            if (tags.values.sumOf { it.size } == before) return
            store(context, tags)
        }
        changes.value++
    }

    private fun read(context: Context): MutableMap<String, MutableSet<String>> = try {
        load(context)
    } catch (error: IOException) {
        Log.w(LOG, "reading failed: ${error.message}")
        LinkedHashMap()
    }

    /** What the file holds: nothing when there is none, or when its text is not one that [write] makes. */
    private fun load(context: Context): MutableMap<String, MutableSet<String>> = try {
        parse(JSONObject(AtomicFiles.readBytes(file(context)).toString(Charsets.UTF_8)))
    } catch (_: NoSuchFileException) {
        LinkedHashMap()
    } catch (error: JSONException) {
        Log.w(LOG, "the file is damaged: ${error.message}")
        LinkedHashMap()
    }

    private fun store(context: Context, tags: Map<String, Set<String>>) {
        val file = file(context)
        runCatching {
            if (tags.isEmpty()) file.delete() else AtomicFiles.writeText(file, write(tags).toString())
        }.onFailure { Log.w(LOG, "storing failed: ${it.message}") }
    }

    private fun write(tags: Map<String, Set<String>>): JSONObject =
        JSONObject().put("tags", JSONObject().apply { for ((tag, keys) in tags) put(tag, JSONArray(keys)) })

    private fun parse(json: JSONObject): MutableMap<String, MutableSet<String>> {
        val tags = LinkedHashMap<String, MutableSet<String>>()
        val stored = json.optJSONObject("tags") ?: return tags
        for (tag in stored.keys()) {
            val keys = stored.optJSONArray(tag) ?: continue
            val songs = (0 until keys.length()).mapNotNullTo(LinkedHashSet(keys.length() * 2)) { keys.optString(it).ifEmpty { null } }
            if (songs.isNotEmpty()) tags[tag] = songs
        }
        return tags
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private val SPACES = Regex("\\s+")
}
