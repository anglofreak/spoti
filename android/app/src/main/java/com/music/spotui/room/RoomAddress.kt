/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * URL and invitation policy adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/network/ListenTogetherServerUrlPolicy.kt
 * and ListenTogetherInvitation.kt), Copyright (C) 2026 Metrolist Project,
 * GNU General Public License version 3 (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Server address policy, invite link handling, and remote config reader for Listen together. */
object RoomAddress {
    /** Default Listen together server address; empty disables the feature everywhere. */
    const val DEFAULT_SERVER = "wss://together.obeliskbots.us/ws"

    /** Source repository link for the running server (AGPL-3.0 section 13). */
    const val SERVER_SOURCE_URL = "https://github.com/obeliskbots/spotishit/tree/main/server"

    const val HOME_HOST = "obeliskbots.us"
    const val INVITE_BASE_URL = "https://obeliskbots.us/spotishit/join"
    const val CONFIG_URL = "https://obeliskbots.us/spotishit/together.json"

    private const val MAX_CONFIG_BYTES = 2_000
    const val CONFIG_REFRESH_INTERVAL_MS = 3_600_000L
    private val SCHEME_PREFIX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    /**
     * Test-only server override (never exposed in the UI). Must satisfy [isAllowedServerUrl].
     */
    @Volatile
    var testServerOverride: String? = null

    /**
     * Runtime config override returned by [fetchRoomConfig], when wired in. Null means no remote
     * override has been loaded (a missing together.json leaves the built-in default untouched).
     */
    @Volatile
    var remoteConfig: RoomConfig? = null

    @Volatile
    private var lastConfigFetchAtMs: Long = Long.MIN_VALUE

    /** Resets the hourly config refresh clock (used by tests). */
    internal fun resetConfigRefreshForTest() {
        lastConfigFetchAtMs = Long.MIN_VALUE
        remoteConfig = null
    }

    /**
     * Reads together.json at most once an hour when the listener opens Listen together.
     * A missing, damaged, timed-out, or off-host file changes nothing.
     */
    fun refreshConfigIfDue(
        nowMs: Long,
        timeoutMs: Long = 4_000L,
        client: OkHttpClient? = null,
        url: String = CONFIG_URL,
    ): RoomConfig? {
        if (testServerOverride != null) return remoteConfig
        val last = lastConfigFetchAtMs
        if (last != Long.MIN_VALUE && (nowMs - last) in 0L until CONFIG_REFRESH_INTERVAL_MS) {
            return remoteConfig
        }
        lastConfigFetchAtMs = nowMs
        val fetched = fetchRoomConfig(timeoutMs = timeoutMs, client = client, url = url)
        if (fetched != null) {
            remoteConfig = fetched
        }
        return remoteConfig
    }

    /** Current server URL to connect to, or empty string if the feature is disabled. */
    fun serverUrl(): String {
        val override = testServerOverride?.trim()
        if (!override.isNullOrEmpty()) {
            return if (isAllowedServerUrl(override)) override else ""
        }
        val remote = remoteConfig
        if (remote != null) {
            return if (remote.on && isAllowedServerUrl(remote.server)) remote.server else ""
        }
        return if (DEFAULT_SERVER.isNotEmpty() && isAllowedServerUrl(DEFAULT_SERVER)) DEFAULT_SERVER else ""
    }

    /** True when a valid server address is configured and the feature is switched on. */
    fun isEnabled(): Boolean = serverUrl().isNotEmpty()

    /**
     * Checks whether [url] is an allowed WebSocket endpoint: only wss:// anywhere, or ws:// to
     * 127.0.0.1 / 10.0.2.2 for local testing, with no credentials, query string, or fragment.
     */
    fun isAllowedServerUrl(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        if (trimmed.isEmpty()) return false
        val uri = parseUri(trimmed) ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
        if (uri.port != -1 && uri.port !in 1..65535) return false
        return when (scheme) {
            "wss" -> true
            "ws" -> host == "127.0.0.1" || host == "10.0.2.2"
            else -> false
        }
    }

    /** Builds the shareable invite URL whose fragment keeps the code out of HTTP server logs. */
    fun inviteLink(code: String): String = "$INVITE_BASE_URL#$code"

    /**
     * Extracts a normalized 8-character room code from an invite link
     * (`https://obeliskbots.us/spotishit/join#CODE`, `spotishit://join#CODE`) or bare code.
     * Returns null for anything else.
     */
    fun parseInvitation(text: String?): String? {
        val plain = text?.trim()?.take(300) ?: return null
        if (plain.isEmpty()) return null
        if (!SCHEME_PREFIX.containsMatchIn(plain)) {
            return RoomRules.normalizeRoomCode(plain)
        }
        val uri = parseUri(plain) ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()
        val path = (uri.path ?: "").trimEnd('/')
        val isSiteLink = scheme == "https" && host == HOME_HOST && uri.port == -1 && path == "/spotishit/join"
        val isAppLink = scheme == "spotishit" && (
            (host == "join" && path.isEmpty()) ||
                (host.isNullOrEmpty() && (path == "/join" || path == "join"))
            )
        if (!isSiteLink && !isAppLink) return null
        return RoomRules.normalizeRoomCode(uri.fragment)
    }

    /** Configuration read from together.json on the project site. */
    data class RoomConfig(
        val server: String,
        val on: Boolean,
    )

    /**
     * Validates a parsed together.json payload. Only accepts encrypted wss:// endpoints hosted on
     * obeliskbots.us or its subdomains.
     */
    fun parseRoomConfig(jsonText: String?): RoomConfig? {
        if (jsonText.isNullOrBlank() || jsonText.length >= MAX_CONFIG_BYTES) return null
        return try {
            val obj = JSONObject(jsonText)
            val server = obj.optString("server", "").trim()
            if (!isAllowedServerUrl(server)) return null
            val uri = parseUri(server) ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.scheme?.lowercase() != "wss") return null
            if (host != HOME_HOST && !host.endsWith(".$HOME_HOST")) return null
            val on = if (obj.has("on") && !obj.isNull("on")) obj.optBoolean("on", true) else true
            RoomConfig(server = server, on = on)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads together.json from the site with a short timeout and no redirects or cookies.
     * A missing file (HTTP 404) or network error returns null and changes nothing.
     */
    fun fetchRoomConfig(
        timeoutMs: Long = 4_000L,
        client: OkHttpClient? = null,
        url: String = CONFIG_URL,
    ): RoomConfig? {
        return try {
            val http = (client ?: OkHttpClient()).newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Cache-Control", "no-cache")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val text = response.body.string()
                parseRoomConfig(text)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseUri(text: String): URI? =
        try {
            URI(text)
        } catch (_: Exception) {
            null
        }
}
