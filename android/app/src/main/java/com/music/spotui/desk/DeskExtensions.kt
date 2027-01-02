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
import android.util.Base64
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionIcons
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.orpheon.OrpheonAuthHost
import com.music.spotui.orpheon.OrpheonEngine
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSettingsStore
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.QualityOrder
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's extensions that can deliver a song, for a linked computer: in the order in which they are
 * asked at the current quality, to be arranged and switched there as on the phone's own pages. An
 * extension that the listener did not approve on the phone stays off.
 */
internal object DeskExtensions {
    /**
     * Answers with the list, after a change of the order (`order`) or of one extension (`extension`, `on`).
     * The field `id` is the number of the message.
     */
    fun answer(context: Context, body: JSONObject): JSONObject {
        body.optJSONArray("order")?.let { ids -> arrange(context, List(ids.length()) { ids.optString(it) }) }
        val id = body.optString("extension")
        if (id.isNotEmpty() && body.has("on")) switch(context, id, body.optBoolean("on"))
        return JSONObject().put("extensions", JSONArray(rows(context)))
    }

    /**
     * The Orpheon package [id] as it is installed here, with its settings and what it stored, so that the
     * computer can run it by itself. Extensions of the other kind are Android code and stay on the phone.
     */
    fun copy(context: Context, id: String): JSONObject {
        val pkg = OrpheonRuntime.packageForId(id.removePrefix(OrpheonRuntime.PROVIDER_PREFIX)) ?: throw IllegalArgumentException("no such package")
        val manifest = pkg.manifest
        val settings = OrpheonSettingsStore(context)
        val icon = File(pkg.directory, manifest.icon ?: "icon.png").takeIf { it.isFile && it.length() <= ICON_BYTES }
        return JSONObject()
            .put("manifest", File(pkg.directory, "manifest.json").readText())
            .put("code", File(pkg.directory, manifest.main).readText())
            .put("icon", icon?.let { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }.orEmpty())
            .put("settings", JSONObject(manifest.settings.filter { it.type != "button" }.associate { it.key to settings.valueFor(manifest.id, it) }))
            .put("storage", runCatching { JSONObject(OrpheonEngine.storageFile(context, manifest.id).readText()) }.getOrElse { JSONObject() })
    }

    /**
     * Opens the sign-in or verification page that an Orpheon extension on the computer asks for, because
     * Spotify's window there cannot follow such a page to its end. [reply] gets the address it ended at,
     * or an error.
     */
    fun signIn(context: Context, body: JSONObject, reply: (Result<JSONObject>) -> Unit) {
        val (id, name, url) = listOf("extension", "name", "url").map { body.optString(it).trim() }
        val callback = body.optString("callback").trim()
        val hidden = body.optBoolean("hidden")
        OrpheonAuthHost.refusal(url, callback)?.let { throw IllegalArgumentException(it) }
        val request = OrpheonAuthHost.Request(
            extensionId = id.removePrefix(OrpheonRuntime.PROVIDER_PREFIX).take(100),
            extensionName = name.take(40),
            requestId = java.util.UUID.randomUUID().toString(),
            url = url,
            callback = callback,
            hidden = hidden,
            onResult = { reply(Result.success(JSONObject(it))) },
            askFirst = hidden,
            account = !hidden,
        )
        if (!OrpheonAuthHost.open(context, request)) reply(Result.success(JSONObject().put("error", "closed")))
    }

    /** Larger pictures are left out of [copy]. */
    private const val ICON_BYTES = 400_000L

    /** The application's store of extensions. */
    fun store(context: Context): ExtensionStore =
        EntryPointAccessors.fromApplication(context.applicationContext, ExtensionIcons.StoreAccess::class.java).extensionStore()

    /** Those that are asked, those that are asked at another quality only, then those that are left out or switched off. */
    private fun rows(context: Context): List<JSONObject> {
        val installed = installed(context).associateBy { it.id }
        val orders = tiers(context).map { QualityOrder.lineup(context, false, it) }
        val sources = orders.flatMap { it.rows + it.spare }.associateBy { it.providerId } - ProviderDefaults.DIRECT_ID
        val unused = orders.first().spare.map { it.providerId }
        val asked = orders.map { order -> order.rows.map { it.providerId }.filter { it in sources } }
            .reduce { all, more -> joined(all, more.filter { it !in unused }) }
        val left = sources.keys - asked.toSet()
        fun known(id: String, isAsked: Boolean): JSONObject =
            row(id, sources.getValue(id).name, installed[id], isAsked && installed[id]?.enabled != false)
        return asked.map { known(it, true) } + left.map { known(it, false) } +
            installed.values.filter { it.id !in sources }.map { row(it.id, it.name, it, it.enabled) }
    }

    private fun row(id: String, name: String, listing: ExtensionListing?, on: Boolean): JSONObject =
        JSONObject().put("id", id).put("name", name).put("version", listing?.version.orEmpty()).put("on", on)

    private fun installed(context: Context): List<ExtensionListing> =
        store(context).state.value.let { it.installed + it.advanced }.filter { ExtensionFeature.Play in it.features }

    /** Every quality has an order of its own. Another one than the current changes only for sources that this one does not have. */
    private fun arrange(context: Context, wanted: List<String>) {
        var left = wanted.filter { it != ProviderDefaults.DIRECT_ID }
        for (tier in tiers(context)) {
            val rows = QualityOrder.rows(context, false, tier).map { it.providerId }
            QualityOrder.reorder(context, false, tier, placed(rows, wanted.filter { it != ProviderDefaults.DIRECT_ID }), here = false)
            left = left.filter { it !in rows }
            if (left.isEmpty()) return
        }
    }

    /** [order] with what only [other] has, each in front of what follows it there. */
    internal fun joined(order: List<String>, other: List<String>): List<String> {
        val all = order.toMutableList()
        for (at in other.indices.reversed()) {
            if (other[at] in all) continue
            val next = other.drop(at + 1).firstOrNull()
            all.add(if (next == null) all.size else all.indexOf(next), other[at])
        }
        return all
    }

    /** [rows] with those named in [wanted] in that sequence. Every other one keeps its place. */
    internal fun placed(rows: List<String>, wanted: List<String>): List<String> {
        val moved = wanted.distinct().filter { it in rows }
        val next = moved.iterator()
        return rows.map { if (it in moved) next.next() else it }
    }

    private fun switch(context: Context, id: String, on: Boolean) {
        if (id == ProviderDefaults.DIRECT_ID) return
        runBlocking { store(context).setEnabled(id, on) }
        // One that was taken out of the order is asked again when it is switched on.
        if (on) tiers(context).any { QualityOrder.add(context, false, it, id) }
    }

    /** The quality that is used now, then the others that have an order. */
    private fun tiers(context: Context): List<String> = (listOf(tier(context)) + QualityOrder.tiers(downloads = false)).distinct()

    /** The quality whose order is used now. Data saver has that of High. */
    private fun tier(context: Context): String =
        PluginRoutes.playbackTier(context).let { if (QualityOrder.losslessTier(it)) it else PluginContract.Quality.HIGH }
}
