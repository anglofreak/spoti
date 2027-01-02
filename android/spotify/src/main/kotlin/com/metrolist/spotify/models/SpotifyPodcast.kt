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

package com.metrolist.spotify.models

import kotlinx.serialization.Serializable

/**
 * A podcast show as the web player's catalog queries describe it (`queryShowMetadataV2`, library
 * rows). [saved] is true when the show is in the listener's library. Audiobooks use the same
 * query: [audiobook] is true for them, with their [authors] and [narrators] when the answer
 * names them.
 */
@Serializable
data class SpotifyShowDetails(
    val id: String = "",
    val name: String = "",
    val publisher: String = "",
    val description: String = "",
    val images: List<SpotifyImage> = emptyList(),
    val saved: Boolean = false,
    val rating: Double? = null,
    val topics: List<String> = emptyList(),
    val uri: String = "",
    val audiobook: Boolean = false,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    /** How many listeners rated the show, 0 when unknown. */
    val ratings: Int = 0,
    /** The episode with which the show introduces itself, or null. */
    val trailer: SpotifyEpisodeDetails? = null,
)

/**
 * One podcast episode from the catalog queries (`queryPodcastEpisodes`, `getEpisodeOrChapter`).
 * [playedPositionMs] and [played] are the listening state the service stores for the account.
 */
@Serializable
data class SpotifyEpisodeDetails(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val durationMs: Long = 0,
    /** ISO 8601 release date, for example "2026-12-01T05:00:00Z", or "" when unknown. */
    val releaseDate: String = "",
    val images: List<SpotifyImage> = emptyList(),
    val showId: String = "",
    val showName: String = "",
    val showImages: List<SpotifyImage> = emptyList(),
    val playedPositionMs: Long = 0,
    val played: Boolean = false,
    val explicit: Boolean = false,
    val playable: Boolean = true,
    val uri: String = "",
    /** The description with its links, read only for a single episode; lists leave it empty. */
    val htmlDescription: String = "",
    /** Whether the episode can be watched as well as heard. */
    val video: Boolean = false,
    /** The picture of the episode in the shape of a video, empty when it has none. */
    val wideImages: List<SpotifyImage> = emptyList(),
    /** A short excerpt of the episode as an MP3 file, or "". */
    val previewUrl: String = "",
)

/** An [episode] of a playlist and when it was [addedAt] there, as an ISO 8601 time or "" when that is not known. */
@Serializable
data class SpotifySavedEpisode(val episode: SpotifyEpisodeDetails, val addedAt: String = "")

/** A subject of podcasts, such as "Comedy": the [uri] of its page and the [color] of its tile, as "#rrggbb". */
@Serializable
data class SpotifyPodcastTopic(val uri: String, val name: String, val color: String = "")

/**
 * A part of the [shows] about one subject. [section] is the list they are from, with which the ones after them are
 * asked for, [total] the length of that list and [read] how many of its entries this part took.
 */
data class SpotifyTopicShows(
    val shows: List<SpotifyHomeFeedItem.Show> = emptyList(),
    val section: String = "",
    val total: Int = 0,
    val read: Int = 0,
)

/** How an entry of the catalog stands: its [plays], its [place] in the [chart] of that name, and whether it is [verified]. What is not known is 0, "" or false. */
data class SpotifyReputation(val plays: Long = 0L, val chart: String = "", val place: Int = 0, val verified: Boolean = false)

/**
 * A page of the podcast charts: a chart, whose [rows] are shows with their place, or a list of charts, subjects or
 * countries. [region] names the country, [about] says what is listed, and [color] is that of its [picture], as "#rrggbb".
 */
data class SpotifyPodcastCharts(
    val uri: String,
    val title: String,
    val region: String = "",
    val about: String = "",
    val picture: String = "",
    val color: String = "",
    val rows: List<Row> = emptyList(),
) {
    /** Whether a show went up or down since the day before, or came into the chart. */
    enum class Move { UP, DOWN, NEW, NONE }

    /** [uri] is that of a show or of another page of the charts, and [place] 0 for anything but a show in a chart. */
    data class Row(val uri: String, val title: String, val about: String = "", val picture: String = "", val place: Int = 0, val move: Move = Move.NONE)
}

/** One page of a show's episodes, newest first, with the offset of the next page or null. */
@Serializable
data class SpotifyEpisodePage(
    val items: List<SpotifyEpisodeDetails> = emptyList(),
    val total: Int = 0,
    val nextOffset: Int? = null,
)

/**
 * Where an episode's audio can be fetched. [url] is the publisher's own unencrypted file, present
 * when the service reports that one may be used ([passthrough] is not "NONE"). [format] is the
 * service's format name for its own copy, for example "MP4_128".
 *
 * [copyUrls] are the addresses of the service's own copy of the episode, a Widevine-protected
 * MP4 file identified by [fileId]. That copy has the length the catalog lists for the episode,
 * which is also the timing of its transcript and chapters; the publisher's file can be longer
 * when the publisher's host adds advertisements to it on request.
 *
 * [videoId] names the description of the episode's video ([SpotifyEpisodeVideo]). It is empty for an
 * episode without one and for one whose video the service marks as protected.
 */
@Serializable
data class SpotifyEpisodeAudio(
    val url: String? = null,
    val passthrough: String = "NONE",
    val format: String = "",
    val copyUrls: List<String> = emptyList(),
    val fileId: String = "",
    val videoId: String = "",
)

/**
 * The video of an episode: pictures of several [sizes] and its [sounds], cut into parts of
 * [partSeconds]. The parts of each lie below [baseUrl] at the addresses that [opening] and [part]
 * describe, in which `{{profile_id}}`, `{{file_type}}` and `{{segment_timestamp}}` (the start of the part
 * in seconds) stand for its values and those of the part.
 */
data class SpotifyEpisodeVideo(
    val baseUrl: String,
    val opening: String,
    val part: String,
    val partSeconds: Int,
    val startMs: Long,
    val endMs: Long,
    val sizes: List<Size>,
    val sounds: List<Sound> = emptyList(),
) {
    data class Size(val id: Int, val codec: String, val type: String, val width: Int, val height: Int, val bitrate: Int, val frameRate: Double)

    data class Sound(val id: Int, val codec: String, val type: String, val bitrate: Int)
}
