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

import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.models.SpotifyPodcastCharts
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The podcast charts of each country, which the service renews once a day. */
internal object PodcastCharts {
    private const val PATH = "podcast-charts-service/v2/charts/hubs?page_uri="

    suspend fun page(uri: String): SpotifyPodcastCharts {
        val answer = SpotifyRequests.spclientJson(PATH + URLEncoder.encode(uri, "UTF-8"), accountToken(), "podcast charts", uri, translated = true)
        return read(uri, Json.parseToJsonElement(answer) as? JsonObject ?: throw invalidAnswer("podcast charts"))
    }

    internal fun read(uri: String, page: JsonObject): SpotifyPodcastCharts {
        val header = page.obj("header")
        val text = header?.obj("text")
        return SpotifyPodcastCharts(
            uri = uri,
            title = text?.str("title") ?: page.str("title").orEmpty(),
            region = text?.str("subtitle").orEmpty(),
            about = text?.str("description").orEmpty(),
            picture = header?.picture().orEmpty(),
            color = header?.obj("custom")?.str("color").orEmpty(),
            rows = page.objects("body").mapNotNull(::row),
        )
    }

    private fun row(row: JsonObject): SpotifyPodcastCharts.Row? {
        val text = row.obj("text")
        return SpotifyPodcastCharts.Row(
            uri = row.obj("events")?.obj("click")?.obj("data")?.str("uri") ?: return null,
            title = text?.str("title") ?: return null,
            about = text.str("subtitle").orEmpty(),
            picture = row.picture(),
            place = row.obj("custom")?.int("rowIndex") ?: 0,
            move = when (row.obj("custom")?.str("rankIcon")) {
                "up" -> SpotifyPodcastCharts.Move.UP
                "down" -> SpotifyPodcastCharts.Move.DOWN
                "new" -> SpotifyPodcastCharts.Move.NEW
                else -> SpotifyPodcastCharts.Move.NONE
            },
        )
    }

    private fun JsonObject.picture(): String = obj("images")?.obj("main")?.str("uri").orEmpty()
}
