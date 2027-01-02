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

package com.music.spotui.podcast.watch

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import java.util.Locale

/**
 * Describes the video of an episode as one source for the player, which then chooses the size of the picture by
 * what the connection carries. The parts of every size are equally long, so the address of each part follows from
 * its time.
 */
@OptIn(UnstableApi::class)
internal object EpisodeManifest {
    /**
     * The sizes of [video] up to a height of [atMost], tallest first, or its smallest one when all are taller. H.264
     * pictures are preferred, because every phone decodes them in hardware.
     */
    fun sizes(video: SpotifyEpisodeVideo, atMost: Int = Int.MAX_VALUE): List<SpotifyEpisodeVideo.Size> {
        val usable = video.sizes.filter { it.type == "mp4" && it.codec.startsWith("avc1") }.ifEmpty { video.sizes.filter { it.type == "webm" } }
        return usable.filter { it.height <= atMost }.ifEmpty { listOfNotNull(usable.minByOrNull { it.height }) }.sortedByDescending { it.height }
    }

    /** The manifest of the [sizes] of [video] with its sound, or null when it cannot be made. */
    fun of(video: SpotifyEpisodeVideo, sizes: List<SpotifyEpisodeVideo.Size>, sound: Boolean = false): DashManifest? = runCatching {
        DashManifestParser().parse(Uri.EMPTY, text(video, sizes, sound).byteInputStream())
    }.getOrNull()

    /** The text of the manifest. */
    fun text(video: SpotifyEpisodeVideo, sizes: List<SpotifyEpisodeVideo.Size>, sound: Boolean = false): String = buildString {
        append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" mediaPresentationDuration=\"PT")
        append(String.format(Locale.ROOT, "%.3f", (video.endMs - video.startMs) / 1000.0)).append("S\"><Period>")
        for ((type, same) in sizes.groupBy { it.type }) {
            append("<AdaptationSet contentType=\"video\" mimeType=\"video/").append(type).append("\">")
            template(video, type)
            for (size in same) {
                append("<Representation id=\"").append(size.id).append("\" codecs=\"").append(size.codec)
                append("\" bandwidth=\"").append(size.bitrate.coerceAtLeast(1))
                append("\" width=\"").append(size.width).append("\" height=\"").append(size.height).append("\"/>")
            }
            append("</AdaptationSet>")
        }
        val best = video.sounds.filter { it.type == "mp4" }.ifEmpty { video.sounds }.maxByOrNull { it.bitrate }
        if (sound && best != null) {
            append("<AdaptationSet contentType=\"audio\" mimeType=\"audio/").append(best.type).append("\">")
            template(video, best.type)
            append("<Representation id=\"").append(best.id).append("\" codecs=\"").append(best.codec)
            append("\" bandwidth=\"").append(best.bitrate.coerceAtLeast(1)).append("\"/></AdaptationSet>")
        }
        append("</Period></MPD>")
    }

    private fun StringBuilder.template(video: SpotifyEpisodeVideo, type: String) {
        append("<SegmentTemplate timescale=\"1\" duration=\"").append(video.partSeconds)
        append("\" startNumber=\"0\" initialization=\"").append(address(video, video.opening, type))
        append("\" media=\"").append(address(video, video.part, type)).append("\"/>")
    }

    /** An address of the service in the words of the manifest. A dollar sign of the address itself is doubled there. */
    private fun address(video: SpotifyEpisodeVideo, template: String, type: String): String =
        (if (template.startsWith("https://")) template else video.baseUrl.trimEnd('/') + "/" + template.trimStart('/'))
            .replace("$", "$$")
            .replace("{{profile_id}}", "\$RepresentationID\$")
            .replace("{{file_type}}", type)
            .replace("{{segment_timestamp}}", "\$Time\$")
            .replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
}
