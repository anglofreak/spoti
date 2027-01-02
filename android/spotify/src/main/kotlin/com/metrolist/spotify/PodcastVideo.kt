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

package com.metrolist.spotify

import com.metrolist.spotify.models.SpotifyEpisodeVideo
import kotlinx.serialization.json.JsonObject

/**
 * Reads the description of a video. Null when there is nothing to play in it: no size with a picture, no
 * addresses, or parts that are encrypted, which the application does not play.
 */
internal fun parseEpisodeVideo(root: JsonObject): SpotifyEpisodeVideo? {
    val content = root.objects("contents").firstOrNull() ?: return null
    if (root.arr("encryption_infos")?.isNotEmpty() == true || content.arr("encryption_infos")?.isNotEmpty() == true) return null
    val sizes = content.objects("profiles").mapNotNull { profile ->
        val codec = profile.str("video_codec")?.ifBlank { null } ?: return@mapNotNull null
        if (!profile.str("audio_codec").isNullOrBlank() || !profile.str("encryption_index").isNullOrBlank()) return@mapNotNull null
        val type = profile.str("file_type")?.lowercase()?.takeIf { it == "webm" || it == "mp4" } ?: return@mapNotNull null
        SpotifyEpisodeVideo.Size(
            id = profile.int("id") ?: return@mapNotNull null,
            codec = codec,
            type = type,
            width = profile.int("video_width") ?: 0,
            height = profile.int("video_height") ?: 0,
            bitrate = profile.int("video_bitrate") ?: profile.int("max_bitrate") ?: 0,
            frameRate = profile.str("video_frame_rate")?.toDoubleOrNull() ?: 0.0,
        ).takeIf { it.width > 0 && it.height > 0 }
    }
    val sounds = content.objects("profiles").mapNotNull { profile ->
        val codec = profile.str("audio_codec")?.ifBlank { null } ?: return@mapNotNull null
        if (!profile.str("video_codec").isNullOrBlank() || !profile.str("encryption_index").isNullOrBlank()) return@mapNotNull null
        val type = profile.str("file_type")?.lowercase()?.takeIf { it == "webm" || it == "mp4" } ?: return@mapNotNull null
        SpotifyEpisodeVideo.Sound(profile.int("id") ?: return@mapNotNull null, codec, type, profile.int("audio_bitrate") ?: profile.int("max_bitrate") ?: 0)
    }
    fun text(name: String) = root.str(name) ?: content.str(name)
    val base = (root.strings("base_urls") + content.strings("base_urls")).firstOrNull { it.startsWith("https://") } ?: return null
    val seconds = content.int("segment_length") ?: root.int("segment_length") ?: return null
    val start = (content.str("start_time_millis") ?: root.str("start_time_millis"))?.toLongOrNull() ?: 0L
    val end = (content.str("end_time_millis") ?: root.str("end_time_millis"))?.toLongOrNull() ?: return null
    if (sizes.isEmpty() || seconds <= 0 || end <= start) return null
    return SpotifyEpisodeVideo(
        baseUrl = base,
        opening = text("initialization_template") ?: return null,
        part = text("segment_template") ?: return null,
        partSeconds = seconds,
        startMs = start,
        endMs = end,
        sizes = sizes,
        sounds = sounds,
    )
}
