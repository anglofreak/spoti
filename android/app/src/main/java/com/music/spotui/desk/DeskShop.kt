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
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.ui.extensions.storeListings
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The extension store for a linked computer: what it offers, and what is installed on this phone. The
 * computer shows what an extension does and which servers it may reach before the listener installs it
 * there; the phone then loads and verifies it as when the button is pressed on its own page.
 */
internal object DeskShop {
    /**
     * Answers with the store, after the extension `install` was installed or updated, or `remove` was
     * removed. `done` tells whether that succeeded. Blocking; an installation loads the extension first.
     */
    fun answer(context: Context, body: JSONObject): JSONObject {
        val store = DeskExtensions.store(context)
        val (install, remove) = listOf("install", "remove").map { body.optString(it) }
        val done = runBlocking {
            when {
                install.isNotEmpty() -> {
                    val before = store.state.value.installed.firstOrNull { it.id == install }
                    if (before == null) store.install(install) else {
                        store.update(install)
                        store.state.value.installed.firstOrNull { it.id == install }?.phase is ExtensionPhase.Installed
                    }
                }
                remove.isNotEmpty() -> {
                    store.uninstall(remove)
                    true
                }
                // The list of the last time serves until the store answers.
                else -> withTimeoutOrNull(REFRESH_MS) { store.refreshCatalog() } != null
            }
        }
        return JSONObject().put("done", done).put("store", JSONArray(storeListings(store.state.value).map(::row)))
    }

    /** What the computer is told about one extension. Its words are those of its author. */
    internal fun row(one: ExtensionListing): JSONObject {
        val phase = one.phase
        return JSONObject()
            .put("id", one.id)
            .put("name", one.name)
            .put("tagline", one.tagline)
            .put("description", one.description)
            .put("author", one.author)
            .put("official", one.publisherKind == ExtensionPublisherKind.Official)
            .put("icon", one.iconUrl?.takeIf { it.startsWith("https://") }.orEmpty())
            .put("brandColor", one.brandColor?.let { String.format(Locale.ROOT, "#%06X", it and 0xFFFFFF) }.orEmpty())
            .put("version", one.latestVersion ?: one.version ?: "")
            .put("size", one.sizeBytes ?: 0L)
            .put("features", JSONArray(one.features.map { it.name.lowercase(Locale.ROOT) }))
            .put("sites", JSONArray(one.sites))
            .put("lossless", one.lossless)
            .put("installs", one.installs)
            .put("updatedAt", one.updatedAt.orEmpty())
            .put("origin", one.origin.orEmpty())
            .put("account", one.account != ExtensionAccount.NotNeeded)
            .put("has", if (phase is ExtensionPhase.NotInstalled || phase is ExtensionPhase.Installing) "" else one.version.orEmpty())
            .put("newer", phase is ExtensionPhase.UpdateAvailable)
            .put("soon", phase == ExtensionPhase.NotInstalled(available = false))
    }

    private const val REFRESH_MS = 15_000L
}
