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

package com.music.spotui.ui.podcast

import com.music.spotui.library.FindText
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.PodcastProgress

/** Which episodes of a show are listed. */
internal enum class EpisodeFilter(val label: String) {
    ALL("All episodes"),
    DOWNLOADED("Downloaded"),
    NOT_FINISHED("Not finished"),
    IN_PROGRESS("In progress"),
}

/** In which order the episodes of a show are listed. */
internal enum class EpisodeSort(val label: String) { NEWEST("Newest"), OLDEST("Oldest"), UNPLAYED_FIRST("Unplayed first") }

/**
 * The rows for [episodes], which come in the order of the catalog that [sort] asks for. Every word of [query]
 * has to be in the title or the description.
 */
internal fun episodeRows(
    episodes: List<EpisodeInfo>,
    progress: Map<String, PodcastProgress.Entry?>,
    downloaded: Set<String>,
    filter: EpisodeFilter,
    sort: EpisodeSort,
    query: String = "",
): List<EpisodeInfo> {
    val words = FindText(query)
    val left = episodes.filter { episode ->
        val entry = progress[episode.id]
        when (filter) {
            EpisodeFilter.ALL -> true
            EpisodeFilter.DOWNLOADED -> episode.song.url in downloaded
            EpisodeFilter.NOT_FINISHED -> entry?.played != true
            EpisodeFilter.IN_PROGRESS -> entry != null && !entry.played && entry.positionMs > 0
        } && (query.isBlank() || words.wordsIn("${episode.title} ${episode.description}"))
    }
    return PodcastExtras.order(left, sort == EpisodeSort.UNPLAYED_FIRST) { episode ->
        val entry = progress[episode.id]
        when {
            entry?.played == true -> 2
            entry != null && entry.positionMs > 0 -> 0
            else -> 1
        }
    }
}

/**
 * The index of the episode a show's play button starts: the one in progress, else the first
 * unplayed one, else the first. Episodes that cannot be played are passed over; 0 when all are.
 */
internal fun episodeToPlay(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>): Int {
    fun first(wanted: (PodcastProgress.Entry?) -> Boolean) =
        episodes.indexOfFirst { it.playable && wanted(progress[it.id]) }.takeIf { it >= 0 }
    return first { it != null && !it.played && it.positionMs > 0 }
        ?: first { it?.played != true }
        ?: first { true }
        ?: 0
}
