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

import com.metrolist.http.HttpResponse
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Requests the genres and moods that Liked Songs can be filtered by, and the tags of single songs.
 *
 * The first comes from spclient's `content-filter` service: a list of titles in the listener's
 * language, each with a query such as `tags contains pop`. The second comes from its
 * `extended-metadata` service (see [ExtendedMetadata]).
 */
object SpotifyTags {
    private const val FILTERS = "https://spclient.wg.spotify.com/content-filter/v1/liked-songs?subjective=true&market=from_token"
    private const val QUERY = "tags contains "
    private const val TRACK = "spotify:track:"

    /** The most songs one request of [ofTracks] asks for. */
    const val BATCH = ExtendedMetadata.BATCH

    /** A genre or mood: the [title] shown to the listener and the [tag] its songs carry. */
    data class Filter(val title: String, val tag: String)

    /**
     * The genres and moods found in the listener's Liked Songs, the most fitting first, with titles
     * in [language] (an `Accept-Language` value). Empty when the listener has few Liked Songs.
     */
    suspend fun likedSongsFilters(language: String): Result<List<Filter>> = request("content-filter") { token ->
        SpotifyCanvas.client.get(FILTERS) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
            header("Accept-Language", language)
        }
    }.mapCatching { parseFilters(it.bodyAsText()) }

    /**
     * The tags of the songs [trackIds], at most [BATCH] of them. A song the service knows no tags
     * of has an empty list; one that is missing from the answer was not looked up.
     */
    suspend fun ofTracks(trackIds: List<String>): Result<Map<String, List<String>>> =
        ExtendedMetadata.ask("track-tags", trackIds.map { TRACK + it }, ExtendedMetadata.TRACK_DESCRIPTOR).mapCatching(::parseTags)

    internal suspend fun request(name: String, send: suspend (token: String) -> HttpResponse): Result<HttpResponse> = runCatching {
        val token = Spotify.accessToken?.takeIf { it.isNotBlank() } ?: throw Spotify.SpotifyException(401, "Not authenticated")
        val response = send(token)
        Spotify.hooks.recordNetworkRequest(name, "", response.status.value)
        if (response.status.value !in 200..299) throw Spotify.SpotifyException(response.status.value, "$name HTTP ${response.status.value}")
        response
    }.onFailure { if (it is CancellationException) throw it }

    internal fun parseFilters(answer: String): List<Filter> {
        // The service answers without content when there is nothing to filter by.
        if (answer.isBlank()) return emptyList()
        return Json.parseToJsonElement(answer).jsonObject["contentFilters"]?.jsonArray.orEmpty().mapNotNull { entry ->
            val title = entry.jsonObject["title"]?.jsonPrimitive?.content.orEmpty()
            val query = entry.jsonObject["query"]?.jsonPrimitive?.content.orEmpty()
            if (title.isBlank() || !query.startsWith(QUERY)) null else Filter(title, query.removePrefix(QUERY).trim())
        }
    }

    internal fun parseTags(answer: ByteArray): Map<String, List<String>> {
        val tags = HashMap<String, List<String>>()
        ExtendedMetadata.entries(answer) { uri, details ->
            val texts = ArrayList<String>()
            for (detail in details) ProtoReader(detail).each(1) { descriptor -> descriptor.text(1)?.let(texts::add) }
            tags[uri.removePrefix(TRACK)] = texts
        }
        return tags
    }
}
