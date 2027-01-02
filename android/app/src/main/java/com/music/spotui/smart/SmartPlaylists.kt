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
import com.music.spotui.desk.DeskSession
import com.music.spotui.desk.DeskSmart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.UUID

/** A playlist whose songs follow from rules. */
data class SmartPlaylist(
    val id: String,
    val name: String,
    /** The rules in the form of [CriteriaJson]. They are read when they are needed. */
    val rules: String,
    val createdAt: Long,
    /** The folder of Your Library that it lies in, or empty. */
    val folder: String = "",
    /** The picture of its first songs when they were last found out. It is empty for every account but [coverOwner]. */
    val cover: String = "",
    /** The account ([HomeCache.accountOwner]) whose songs [cover] shows. */
    val coverOwner: String = "",
    /** Counts the times that the listener asked for a new random order. */
    val shuffles: Int = 0,
) {
    /** The rules, or null for a text that this version of the app cannot read. */
    fun criteria(): Criteria? = try {
        CriteriaJson.read(rules)
    } catch (_: CriteriaException) {
        null
    }
}

/**
 * The listener's smart playlists. One small file holds their names and rules; it is read when somebody
 * asks and nothing of it stays in memory. Without a smart playlist there is no file. All functions are
 * blocking.
 */
object SmartPlaylists {
    private const val LOG = "SpotishitSmart"
    private const val FILE = "smart-playlists.json"

    /** The beginning of the ids, which tells them from those of the catalog. */
    private const val PREFIX = "smart-"

    /** An id as [create] makes it. A backup can hold any text, and the id becomes a part of file names and addresses. */
    private val ID = Regex("$PREFIX[0-9A-Za-z]{1,40}")

    private val lock = Any()
    private val changes = MutableStateFlow(0)

    /** Grows with every change, for pages that show smart playlists. */
    val revision: StateFlow<Int> = changes.asStateFlow()

    @JvmStatic
    fun isSmart(id: String?): Boolean = id != null && id.startsWith(PREFIX)

    /** Whether there is any smart playlist. Looks for the file only. */
    fun exist(context: Context): Boolean = file(context).exists()

    /** Every smart playlist, the newest first. One whose picture shows the songs of another account has none. */
    fun all(context: Context): List<SmartPlaylist> {
        if (!exist(context)) return emptyList()
        val lists = synchronized(lock) { read(context) }.sortedByDescending { it.createdAt }
        if (lists.all { it.cover.isEmpty() }) return lists
        val account = HomeCache.accountOwner(context)
        return lists.map { if (it.coverOwner == account) it else it.withoutCover() }
    }

    private fun SmartPlaylist.withoutCover() = if (cover.isEmpty() && coverOwner.isEmpty()) this else copy(cover = "", coverOwner = "")

    fun find(context: Context, id: String): SmartPlaylist? = all(context).firstOrNull { it.id == id }

    /** Makes a smart playlist with a new id. Null when it could not be stored. */
    fun create(context: Context, name: String, criteria: Criteria, folder: String = ""): SmartPlaylist? {
        val made = SmartPlaylist(
            PREFIX + UUID.randomUUID().toString().replace("-", "").take(12), name.trim(), CriteriaJson.write(criteria), System.currentTimeMillis(), folder,
        )
        return made.takeIf { change(context) { it += made } }
    }

    /**
     * The smart playlist that still has the rules [criteria], the newest when there are several, or a
     * new one. For the ready-made ones: choosing one again opens it instead of making a twin. The
     * listener may have renamed it or put it into another folder.
     */
    fun findOrCreate(context: Context, name: String, criteria: Criteria, folder: String = ""): SmartPlaylist? = synchronized(lock) {
        all(context).firstOrNull { it.criteria() == criteria } ?: create(context, name, criteria, folder)
    }

    /** Changes the smart playlist [id] as [edit] says. Nothing happens when it is gone. */
    fun update(context: Context, id: String, edit: (SmartPlaylist) -> SmartPlaylist): Boolean = change(context) { lists ->
        val at = lists.indexOfFirst { it.id == id }
        if (at >= 0) lists[at] = edit(lists[at])
    }

    /** Deletes the smart playlist [id] and returns what it was, for [restore]. Null when it is gone already or could not be deleted. */
    fun delete(context: Context, id: String): SmartPlaylist? = delete(context, id, from = null)

    /** The same, asked for by the computer [from]. */
    internal fun delete(context: Context, id: String, from: DeskSession?): SmartPlaylist? {
        var gone: SmartPlaylist? = null
        val stored = change(context, from) { lists ->
            gone = lists.firstOrNull { it.id == id }
            lists.removeAll { it.id == id }
        }
        return gone?.takeIf { stored }?.also {
            SmartResults.forget(context, id)
            SmartFromPhone.noteDeleted(context, it)
        }
    }

    /** Puts a deleted smart playlist back. */
    fun restore(context: Context, list: SmartPlaylist): Boolean {
        SmartFromPhone.forgetDeleted(context, list.id)
        return change(context) { lists -> if (lists.none { it.id == list.id }) lists += list }
    }

    /** Whether [id] has the form of those that [create] makes. */
    internal fun isId(id: String): Boolean = ID.matches(id)

    /**
     * Makes these smart playlists those of the phone that this TV belongs to: only the ones in [ids]
     * stay, and nothing is kept of the others. [covers] has new pictures, which show songs of the
     * account [owner].
     */
    internal fun follow(context: Context, ids: Set<String>, covers: Map<String, String>, owner: String) {
        if (!exist(context)) return
        change(context) { lists ->
            for (list in lists) if (list.id !in ids) SmartResults.forget(context, list.id)
            lists.removeAll { it.id !in ids }
            lists.replaceAll { list -> covers[list.id]?.let { list.copy(cover = it, coverOwner = owner) } ?: list }
        }
    }

    /** Everything for a backup, or null without a smart playlist. The pictures stay here: they show the songs of an account. */
    @JvmStatic
    fun collect(context: Context): JSONObject? = all(context).takeIf { it.isNotEmpty() }?.let { lists -> write(lists.map { it.withoutCover() }) }

    /**
     * Hands [use] the same, with no lists when there are none. No list changes until [use] returns, so
     * what changes afterwards is told afterwards. Throws when the lists cannot be read now. After the
     * file was found damaged, "damaged" says which time it was, so that a computer does not take what
     * is missing for deleted.
     */
    internal fun share(context: Context, use: (JSONObject) -> Unit) = synchronized(lock) {
        val lists = write(load(context).map { it.withoutCover() })
        damaged(context).lastModified().takeIf { it > 0 }?.let { lists.put("damaged", it) }
        use(lists)
    }

    /**
     * Whether smart playlists are missing here that nobody deleted: their file cannot be read now, or it
     * was damaged and nothing was stored since.
     */
    internal fun areLost(context: Context): Boolean = synchronized(lock) {
        try {
            load(context).isEmpty() && !exist(context) && damaged(context).exists()
        } catch (_: IOException) {
            true
        }
    }

    /** One smart playlist as it stands in a backup. */
    internal fun shared(list: SmartPlaylist): JSONObject = write(list.withoutCover())

    /** Adds the smart playlists of a backup made by [collect] to those on this phone. One that is on both is as in the backup. */
    @JvmStatic
    fun apply(context: Context, saved: JSONObject) {
        apply(context, saved, from = null)
    }

    /** The same for what the computer [from] sent. */
    internal fun apply(context: Context, saved: JSONObject, from: DeskSession?): Boolean = change(context, from) { lists ->
        for (list in parse(saved)) {
            val here = lists.firstOrNull { it.id == list.id }
            lists.removeAll { it.id == list.id }
            // A picture never comes from elsewhere.
            lists += if (here?.rules == list.rules) list.copy(cover = here.cover, coverOwner = here.coverOwner) else list.withoutCover()
        }
    }

    /** How many there are, for the debug report. */
    @JvmStatic
    fun count(context: Context): Int = all(context).size

    /** Stores what [edit] makes of the lists, and tells it to the linked computers other than [from], which asked for it. */
    private fun change(context: Context, from: DeskSession? = null, edit: (MutableList<SmartPlaylist>) -> Unit): Boolean {
        synchronized(lock) {
            val before = try {
                load(context)
            } catch (error: IOException) {
                // The file is there but cannot be read now. Writing would lose what it holds.
                Log.w(LOG, "reading failed: ${error.message}")
                return false
            }
            val lists = before.toMutableList()
            edit(lists)
            if (lists == before) return true
            val stored = runCatching {
                // After a damage an empty file stays: it tells lists that were deleted since from those that were lost.
                if (lists.isEmpty() && !damaged(context).exists()) Files.deleteIfExists(file(context).toPath())
                else AtomicFiles.writeText(file(context), write(lists).toString())
            }.onFailure { Log.w(LOG, "storing failed: ${it.message}") }
            if (stored.isFailure) return false
            DeskSmart.tell(before, lists, from)
        }
        changes.value++
        return true
    }

    private fun read(context: Context): List<SmartPlaylist> = try {
        load(context)
    } catch (error: IOException) {
        Log.w(LOG, "reading failed: ${error.message}")
        emptyList()
    }

    /** What the file holds: nothing when there is none. A text that [write] did not make is set aside. */
    private fun load(context: Context): List<SmartPlaylist> = try {
        parse(JSONObject(AtomicFiles.readBytes(file(context)).toString(Charsets.UTF_8)))
    } catch (_: NoSuchFileException) {
        emptyList()
    } catch (error: JSONException) {
        Log.w(LOG, "the file is damaged: ${error.message}")
        file(context).renameTo(damaged(context))
        emptyList()
    }

    private fun write(lists: List<SmartPlaylist>): JSONObject = JSONObject().put(
        "lists",
        JSONArray(lists.map(::write)),
    )

    private fun write(list: SmartPlaylist): JSONObject =
        JSONObject().put("id", list.id).put("name", list.name).put("rules", list.rules).put("created", list.createdAt)
            .putOpt("folder", list.folder.ifEmpty { null })
            .putOpt("cover", list.cover.ifEmpty { null })
            .putOpt("coverOwner", list.coverOwner.ifEmpty { null })
            .putOpt("shuffles", list.shuffles.takeIf { it > 0 })

    private fun parse(json: JSONObject): List<SmartPlaylist> {
        val stored = json.optJSONArray("lists") ?: return emptyList()
        return (0 until stored.length()).mapNotNull { index ->
            val list = stored.optJSONObject(index) ?: return@mapNotNull null
            val id = list.optString("id")
            val name = list.optString("name")
            if (!ID.matches(id) || name.isBlank()) return@mapNotNull null
            SmartPlaylist(
                id, name, list.optString("rules"), list.optLong("created"), list.optString("folder"),
                list.optString("cover"), list.optString("coverOwner"), list.optInt("shuffles"),
            )
        }.distinctBy { it.id }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    /** The file that was damaged the last time, if there was one. */
    private fun damaged(context: Context) = File(context.applicationContext.filesDir, "$FILE.damaged")
}
