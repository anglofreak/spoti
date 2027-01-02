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
package com.music.spotui.ui.smart

import com.music.spotui.smart.SmartPlaylist
import java.io.InputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Smart playlists as files (.nsp), in the form that Navidrome reads and writes: the rules with the name beside them. */
internal object SmartFiles {
    /** The largest file that is read as rules. */
    private const val MOST_BYTES = 256 * 1024

    private val pretty = Json { prettyPrint = true }

    /** The text of [input] when it begins as rules do, or null. Reads the first bytes only of any other file. */
    fun rules(input: InputStream): String? {
        val first = ByteArray(FIRST_BYTES)
        var read = 0
        while (read < first.size) {
            val more = input.read(first, read, first.size - read)
            if (more < 0) break
            read += more
        }
        val start = first.decodeToString(0, read).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!start.startsWith('{')) return null
        val rest = ByteArray(MOST_BYTES)
        var length = 0
        while (length < rest.size) {
            val more = input.read(rest, length, rest.size - length)
            if (more < 0) break
            length += more
        }
        if (length == rest.size) return null
        return (first.copyOf(read) + rest.copyOf(length)).decodeToString().trimStart('\uFEFF')
    }

    /** The name that the file gives the playlist. */
    fun nameIn(text: String): String? = runCatching {
        ((Json.parseToJsonElement(text) as JsonObject)["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_NAME)?.ifEmpty { null }
    }.getOrNull()

    /** The text of a file with the rules of [list], or null when they are no rules, as after a damaged backup. */
    fun write(list: SmartPlaylist): String? {
        val rules = runCatching { Json.parseToJsonElement(list.rules) }.getOrNull() as? JsonObject ?: return null
        return pretty.encodeToString(JsonElement.serializer(), JsonObject(mapOf<String, JsonElement>("name" to JsonPrimitive(list.name)) + rules))
    }

    private const val FIRST_BYTES = 64
}
