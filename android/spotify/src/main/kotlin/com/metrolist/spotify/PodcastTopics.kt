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

import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPodcastTopic
import com.metrolist.spotify.models.SpotifyTopicShows
import kotlinx.serialization.json.JsonObject

/** The subjects of podcasts, such as "Comedy", and the shows of each, from the pages of the web player's "Browse". */
internal object PodcastTopics {
    /** The page "All podcast categories". */
    private const val ALL = "spotify:page:0JQ5DArNBzkmxXHCqFLx2U"

    suspend fun topics(): List<SpotifyPodcastTopic> = topicsIn(BrowseCatalog.ask(ALL, entries = 50))

    /** The first shows of a [topic]. */
    suspend fun shows(topic: String): SpotifyTopicShows = showsIn(BrowseCatalog.ask(topic, entries = 8))

    /** The shows of the list [section] from [offset] on. */
    suspend fun more(section: String, offset: Int, limit: Int): SpotifyTopicShows = listOf(section, BrowseCatalog.askMore(section, offset, limit))

    /**
     * The subjects of the page, each once. The page puts related ones together, headed by the general one; here
     * the general ones come first, so that the beginning of the list is not all about one of them.
     */
    internal fun topicsIn(page: JsonObject): List<SpotifyPodcastTopic> {
        val groups = page.obj("sections")?.objects("items").orEmpty().map { group ->
            group.obj("sectionItems")?.objects("items").orEmpty().mapNotNull { entry ->
                BrowseCatalog.cardIn(entry)?.let { SpotifyPodcastTopic(it.uri, it.name, it.color) }
            }
        }
        val longest = groups.maxOfOrNull { it.size } ?: 0
        return (0 until longest).flatMap { place -> groups.mapNotNull { it.getOrNull(place) } }.distinctBy { it.name.lowercase() }
    }

    /** The longest list of shows on the page of a subject, which holds its popular ones; the others are short selections. */
    internal fun showsIn(page: JsonObject): SpotifyTopicShows = page.obj("sections")?.objects("items").orEmpty()
        .map { listOf(it.str("uri").orEmpty(), it) }
        .filter { it.shows.isNotEmpty() }
        .maxByOrNull { it.total } ?: SpotifyTopicShows()

    private fun listOf(uri: String, section: JsonObject): SpotifyTopicShows {
        val list = section.obj("sectionItems")
        val rows = list?.objects("items").orEmpty()
        val shows = rows.filter { it.str("uri")?.startsWith("spotify:show:") == true }
            .mapNotNull { row -> row.obj("content")?.obj("data")?.let(::parseHomeShow) }
        return SpotifyTopicShows(shows.filterNot(SpotifyHomeFeedItem.Show::audiobook), uri, list?.int("totalCount") ?: 0, rows.size)
    }
}
