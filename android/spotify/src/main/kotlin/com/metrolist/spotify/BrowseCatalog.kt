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

import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyBrowseCard
import com.metrolist.spotify.models.SpotifyBrowsePage
import com.metrolist.spotify.models.SpotifyBrowseSection
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The pages of the web player's "Browse". */
internal object BrowseCatalog {
    private const val PLAYER = "INTEGRATION_WEB_PLAYER"

    suspend fun page(uri: String, entries: Int): SpotifyBrowsePage = pageIn(ask(uri, entries))

    /** The entries of the [section] from [offset] on. */
    suspend fun more(section: String, offset: Int, limit: Int): SpotifyBrowseSection = sectionIn(askMore(section, offset, limit), section)

    /** The page [uri] as it is answered, with up to [entries] entries in each of its sections. */
    suspend fun ask(uri: String, entries: Int): JsonObject {
        val variables = buildJsonObject {
            putJsonObject("pagePagination") { part(0, 20) }
            putJsonObject("sectionPagination") { part(0, entries) }
            put("uri", uri)
            put("browseEndUserIntegration", PLAYER)
            put("includeEpisodeContentRatingsV2", false)
        }
        return queryData("browsePage", variables, allowPublicToken = true)?.obj("browse")?.takeIf { it.obj("sections") != null } ?: throw invalidAnswer("browsePage")
    }

    suspend fun askMore(section: String, offset: Int, limit: Int): JsonObject {
        val variables = buildJsonObject {
            putJsonObject("pagination") { part(offset, limit) }
            put("uri", section)
            put("browseEndUserIntegration", PLAYER)
            put("includeEpisodeContentRatingsV2", false)
        }
        return queryData("browseSection", variables, allowPublicToken = true)?.obj("browseSection") ?: throw invalidAnswer("browseSection")
    }

    private fun JsonObjectBuilder.part(offset: Int, limit: Int) {
        put("offset", offset)
        put("limit", limit)
    }

    internal fun pageIn(page: JsonObject): SpotifyBrowsePage {
        val head = page.obj("header")
        return SpotifyBrowsePage(
            title = head?.obj("title")?.str("transformedLabel").orEmpty(),
            color = head?.obj("color")?.str("hex").orEmpty(),
            picture = head?.obj("backgroundImage")?.objects("sources")?.maxByOrNull { it.int("width") ?: 0 }?.str("url").orEmpty(),
            sections = page.obj("sections")?.objects("items").orEmpty().map { sectionIn(it, it.str("uri").orEmpty()) }.filter { it.items.isNotEmpty() || it.pages.isNotEmpty() },
        )
    }

    private fun sectionIn(section: JsonObject, uri: String): SpotifyBrowseSection {
        val data = section.obj("data")
        val rows = section.obj("sectionItems")?.objects("items").orEmpty()
        return SpotifyBrowseSection(
            uri = uri,
            title = data?.obj("title")?.str("transformedLabel").orEmpty(),
            items = rows.mapNotNull(HomeCatalog::parseHomeItem),
            pages = rows.mapNotNull(::cardIn),
            total = section.obj("sectionItems")?.int("totalCount") ?: 0,
            read = rows.size,
            link = data?.str("__typename") == "BrowseRelatedSectionData",
        )
    }

    /** The tile in an entry of a section, or null for an entry of another kind. */
    internal fun cardIn(entry: JsonObject): SpotifyBrowseCard? {
        val card = entry.obj("content")?.obj("data")?.obj("data")?.obj("cardRepresentation") ?: return null
        return SpotifyBrowseCard(
            uri = entry.str("uri") ?: return null,
            name = card.obj("title")?.str("transformedLabel")?.takeIf { it.isNotBlank() } ?: return null,
            color = card.obj("backgroundColor")?.str("hex").orEmpty(),
            picture = card.obj("artwork")?.objects("sources")?.firstOrNull()?.str("url").orEmpty(),
        )
    }
}
