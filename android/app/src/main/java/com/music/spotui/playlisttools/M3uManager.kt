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
 * Adapted from
 * PixelPlayer (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/playlist/M3uManager.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt).
 */
package com.music.spotui.playlisttools

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.create.PlaylistCsv
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Writes playlists as extended M3U files. [PlaylistCsv] reads them. */
object M3uManager {
    /** The [songs] of the playlist called [playlistName], each with its address where that means something elsewhere. */
    fun exportPlaylist(playlistName: String, songs: List<SongsModel>): String {
        val sb = StringBuilder("#EXTM3U\n#PLAYLIST:").append(singleLine(playlistName)).append('\n')
        for (song in songs) {
            val name = "${singleLine(song.singer)} - ${singleLine(song.title)}"
            sb.append("#EXTINF:").append(song.durationMs.coerceAtLeast(0) / 1000).append(',').append(name).append('\n')
                .append(address(song) ?: name).append('\n')
        }
        return sb.toString()
    }

    /** Null for a song of the phone, a server or an extension, whose address only this app on this phone knows. */
    private fun address(song: SongsModel): String? {
        val uri = PlaylistCsv.spotifyUri(song)
        return when {
            uri.startsWith("spotify:local:") -> uri
            uri.isNotEmpty() -> uri.replace(':', '/').replaceFirst("spotify", "https://open.spotify.com")
            else -> song.url.takeIf { it.startsWith("https://") }
        }
    }

    private fun singleLine(value: String): String = value.replace(LINE_BREAKS, " ").trim()

    private val LINE_BREAKS = Regex("[\\r\\n]+")
}

/** Strips a `file://` URI prefix and percent-decodes valid UTF-8 `%XX` bytes without altering `+`. */
internal fun decodeFilePath(value: String): String {
    val stripped = when {
        value.startsWith("file://localhost/", ignoreCase = true) -> value.substring("file://localhost".length)
        value.startsWith("file:///", ignoreCase = true) -> value.substring("file://".length)
        value.startsWith("file://", ignoreCase = true) -> value.substring("file://".length)
        else -> value
    }
    if ('%' !in stripped) return stripped
    val out = ByteArrayOutputStream(stripped.length)
    var i = 0
    while (i < stripped.length) {
        val ch = stripped[i]
        if (ch == '%' && i + 2 < stripped.length) {
            val hi = Character.digit(stripped[i + 1], 16)
            val lo = Character.digit(stripped[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        // A sign outside the basic plane, such as an emoji, takes two places in the text.
        val sign = stripped.codePointAt(i)
        out.write(String(Character.toChars(sign)).toByteArray(Charsets.UTF_8))
        i += Character.charCount(sign)
    }
    return runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(out.toByteArray()))
            .toString()
    }.getOrElse { stripped }
}
