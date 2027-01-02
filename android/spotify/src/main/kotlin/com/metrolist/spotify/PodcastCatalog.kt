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

import com.metrolist.http.HttpStatusCode
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.client
import com.metrolist.spotify.SpotifyRequests.graphqlPost
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.nullWhenMissing
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.spclientJson
import com.metrolist.spotify.SpotifyRequests.succeeded
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyEpisodePage
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.metrolist.spotify.models.SpotifyReputation
import com.metrolist.spotify.models.SpotifyShowDetails
import java.net.URLEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Podcast shows, their episodes and the comments on them. The show page, its episode list and
 * single episodes use the same catalog queries as the web player. The listening state (position,
 * finished) comes with each episode.
 *
 * What Now Playing needs of an episode (transcript, chapters, comments) is returned as the
 * service's JSON, which the application turns into its own models. The field names follow the web
 * player's Now Playing view for episodes.
 */
internal object PodcastCatalog {
    /** How many episodes one request describes. */
    private const val DESCRIBED_AT_ONCE = 50

    suspend fun showDetails(showId: String): SpotifyShowDetails {
        val variables = buildJsonObject {
            put("uri", "spotify:show:$showId")
            put("includeContentCapabilityTrait", true)
            put("includeEpisodeContentRatingsV2", true)
        }
        val show = queryData("queryShowMetadataV2", variables, allowPublicToken = true)?.obj("podcastUnionV2")
            ?: throw invalidAnswer("queryShowMetadataV2")
        return parseGqlShow(show) ?: throw SpotifyException(404, "Show $showId not found")
    }

    suspend fun episodePage(showId: String, offset: Int, limit: Int): SpotifyEpisodePage {
        val variables = buildJsonObject {
            put("uri", "spotify:show:$showId")
            put("offset", offset)
            put("limit", limit)
            put("includeEpisodeContentRatingsV2", true)
        }
        val episodes = queryData("queryPodcastEpisodes", variables, allowPublicToken = true)
            ?.obj("podcastUnionV2")?.obj("episodesV2")
            ?: throw invalidAnswer("queryPodcastEpisodes")
        val rows = episodes.arr("items").orEmpty()
        val items = rows.mapNotNull { row ->
            (row as? JsonObject)?.obj("entity")?.obj("data")?.let(::parseGqlEpisode)
        }
        val total = episodes.int("totalCount") ?: (offset + rows.size)
        val next = episodes.obj("pagingInfo")?.int("nextOffset")
            ?: (offset + rows.size).takeIf { rows.isNotEmpty() && it < total }
        return SpotifyEpisodePage(items, total, next)
    }

    /** The shows the web player lists under "More like this" on the page of [showId]. */
    suspend fun similarShows(showId: String): List<SpotifyShowDetails> {
        val variables = buildJsonObject { put("uri", "spotify:show:$showId") }
        val rows = queryData("internalLinkRecommenderShow", variables, allowPublicToken = true)
            ?.obj("seoRecommendedPodcast")?.objects("items").orEmpty()
        return rows.mapNotNull { row -> row.obj("data")?.let(::parseGqlShow) }.filter { it.name.isNotBlank() }
    }

    /** Those of [episodeIds] that can be watched as well as heard. */
    suspend fun watchable(episodeIds: List<String>): Set<String> {
        val found = HashSet<String>()
        for (ids in episodeIds.chunked(DESCRIBED_AT_ONCE)) {
            val variables = buildJsonObject {
                putJsonArray("uris") { ids.forEach { add("spotify:episode:$it") } }
                put("includeEpisodeContentRatingsV2", false)
            }
            val data = queryData("decorateContextEpisodesOrChapters", variables, allowPublicToken = true) ?: throw invalidAnswer("decorateContextEpisodesOrChapters")
            found += videosIn(data)
        }
        return found
    }

    /** The episodes of such an answer that have a video. */
    internal fun videosIn(data: JsonObject): List<String> = data.objects("episodes")
        .filter { "VIDEO" in it.strings("mediaTypes") }
        .mapNotNull { it.str("uri")?.takeIf { uri -> uri.startsWith("spotify:episode:") }?.substringAfterLast(":") }

    suspend fun episodeDetails(episodeId: String): SpotifyEpisodeDetails {
        val variables = buildJsonObject {
            put("uri", "spotify:episode:$episodeId")
            put("includeEpisodeContentRatingsV2", true)
        }
        val episode = queryData("getEpisodeOrChapter", variables, allowPublicToken = true)?.obj("episodeUnionV2")
            ?: throw invalidAnswer("getEpisodeOrChapter")
        return parseGqlEpisode(episode)?.copy(htmlDescription = episode.str("htmlDescription")?.trim().orEmpty())
            ?: throw SpotifyException(404, "Episode $episodeId not found")
    }

    suspend fun nowPlaying(episodeId: String): JsonObject {
        val variables = buildJsonObject { put("uri", "spotify:episode:$episodeId") }
        return graphqlPost("queryNpvEpisode", variables, allowPublicToken = true)
    }

    suspend fun transcript(episodeId: String): String? {
        val path = "transcript-read-along/v2/episode/$episodeId?format=json&maxSentenceLength=100&excludeCC=false"
        return nullWhenMissing { spclientJson(path, accountToken(), "transcript", episodeId) }
    }

    suspend fun words(episodeId: String, startMs: Long, endMs: Long): String? {
        val path = "timesynced-text-distribution/v1/get-timesynced-text/spotify:episode:$episodeId?start_time_ms=$startMs&end_time_ms=$endMs"
        return nullWhenMissing { spclientJson(path, accountToken(), "words", episodeId) }
    }

    suspend fun chapters(episodeId: String): String? {
        val list = "spotify:list:podcast-chapters:" + URLEncoder.encode("spotify:episode:$episodeId", "UTF-8")
        val path = "context-resolve/v1/" + URLEncoder.encode(list, "UTF-8")
        return nullWhenMissing { spclientJson(path, accountToken(), "chapters", episodeId) }
    }

    suspend fun names(uris: List<String>): Map<String, String> {
        val names = HashMap<String, String>()
        for (batch in uris.distinct().chunked(ExtendedMetadata.BATCH)) {
            names += namesIn(ExtendedMetadata.ask("names", batch, ExtendedMetadata.IDENTITY).getOrThrow())
        }
        return names
    }

    internal fun namesIn(answer: ByteArray): Map<String, String> = buildMap {
        ExtendedMetadata.entries(answer) { uri, details ->
            details.firstNotNullOfOrNull { ProtoReader(it).text(2)?.trim()?.ifEmpty { null } }?.let { put(uri, it) }
        }
    }

    /** The pictures in the shape of a video of the entries [uris], by their address. An entry without one is left out. */
    suspend fun pictures(uris: List<String>): Map<String, String> {
        val pictures = HashMap<String, String>()
        for (batch in uris.distinct().chunked(ExtendedMetadata.BATCH)) {
            pictures += picturesIn(ExtendedMetadata.ask("pictures", batch, ExtendedMetadata.VISUALS).getOrThrow())
        }
        return pictures
    }

    /** How the shows or episodes [uris] stand with all listeners. One of which nothing is known is left out. */
    suspend fun reputations(uris: List<String>): Map<String, SpotifyReputation> {
        val found = HashMap<String, SpotifyReputation>()
        for (batch in uris.distinct().chunked(ExtendedMetadata.BATCH)) {
            found += reputationsIn(ExtendedMetadata.ask("reputation", batch, ExtendedMetadata.REPUTATION).getOrThrow())
        }
        return found
    }

    internal fun reputationsIn(answer: ByteArray): Map<String, SpotifyReputation> = buildMap {
        ExtendedMetadata.entries(answer) { uri, details -> details.firstOrNull()?.let { put(uri, reputation(ProtoReader(it))) } }
    }

    /** The names of the subjects of the shows [uris]. One without subjects is left out. */
    suspend fun topics(uris: List<String>): Map<String, List<String>> {
        val found = HashMap<String, List<String>>()
        for (batch in uris.distinct().chunked(ExtendedMetadata.BATCH)) {
            found += topicsIn(ExtendedMetadata.ask("showTopics", batch, ExtendedMetadata.PODCAST_TOPICS, translated = true).getOrThrow())
        }
        return found
    }

    internal fun topicsIn(answer: ByteArray): Map<String, List<String>> = buildMap {
        ExtendedMetadata.entries(answer) { uri, details ->
            val names = ArrayList<String>()
            details.firstOrNull()?.let { ProtoReader(it).each(1) { topic -> topic.text(2)?.takeIf(String::isNotBlank)?.let(names::add) } }
            if (names.isNotEmpty()) put(uri, names)
        }
    }

    private fun reputation(reader: ProtoReader): SpotifyReputation {
        var found = SpotifyReputation()
        while (reader.next()) {
            when (reader.field) {
                3 -> if (reader.isBytes) reader.skip() else found = found.copy(plays = reader.varint())
                7 -> if (!reader.isBytes) reader.skip() else ProtoReader(reader.bytes()).let { chart ->
                    while (chart.next()) when {
                        chart.field == 1 && chart.isBytes -> found = found.copy(chart = ProtoReader(chart.bytes()).text(1).orEmpty())
                        chart.field == 2 && !chart.isBytes -> found = found.copy(place = chart.varint().toInt())
                        else -> chart.skip()
                    }
                }
                9 -> if (!reader.isBytes) reader.skip() else ProtoReader(reader.bytes()).let { mark ->
                    while (mark.next()) if (mark.field == 2 && !mark.isBytes) found = found.copy(verified = mark.varint() != 0L) else mark.skip()
                }
                else -> reader.skip()
            }
        }
        return found
    }

    private val PICTURE = Regex("https://i\\.scdn\\.co/image/[0-9a-f]{40}")

    internal fun picturesIn(answer: ByteArray): Map<String, String> = buildMap {
        ExtendedMetadata.entries(answer) { uri, details -> details.firstNotNullOfOrNull(::widePicture)?.let { put(uri, it) } }
    }

    /** The first address after the square picture, which is that of the show for every chapter. */
    private fun widePicture(details: ByteArray): String? {
        val reader = ProtoReader(details)
        while (reader.next()) {
            if (reader.field == 1 || !reader.isBytes) reader.skip()
            else PICTURE.find(String(reader.bytes(), Charsets.ISO_8859_1))?.let { return it.value }
        }
        return null
    }

    suspend fun comments(episodeId: String, pageToken: String?): JsonObject {
        val variables = buildJsonObject {
            put("uri", "spotify:episode:$episodeId")
            put("token", pageToken)
        }
        return graphqlPost("getCommentsForEntity", variables)
    }

    suspend fun replies(commentUri: String, pageToken: String?): JsonObject {
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("pageToken", pageToken)
        }
        return graphqlPost("getReplies", variables)
    }

    suspend fun addComment(episodeId: String, text: String): Boolean {
        val variables = buildJsonObject {
            put("entityUri", "spotify:episode:$episodeId")
            put("text", text)
        }
        return saysSuccess(queryData("addComment", variables)?.obj("createComment"), "SuccessCreateComment")
    }

    suspend fun addReply(commentUri: String, text: String): Boolean {
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("text", text)
        }
        return saysSuccess(queryData("addCommentReply", variables)?.obj("createCommentReply"), "SuccessCreateCommentReply")
    }

    suspend fun setReaction(commentUri: String, reactionUnicode: String?): Boolean {
        if (reactionUnicode == null) {
            val variables = buildJsonObject { put("commentUri", commentUri) }
            val removed = queryData("deleteCommentReaction", variables)?.obj("deleteCommentReaction")
            return removed?.str("__typename") == "SuccessDeleteCommentReaction"
        }
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("reactionUnicode", reactionUnicode)
        }
        return saysSuccess(queryData("addCommentReaction", variables)?.obj("putCommentReaction"), "SuccessPutCommentReaction")
    }

    /** Whether [result] is of the kind [successType] and reports success. */
    private fun saysSuccess(result: JsonObject?, successType: String): Boolean =
        result?.str("__typename") == successType && result.bool("success") == true

    suspend fun audio(episodeId: String): SpotifyEpisodeAudio {
        val response = client.get(SPCLIENT + "soundfinder/v1/unauth/episode/$episodeId/com.widevine.alpha") {
            Spotify.accessToken?.let { header("Authorization", "Bearer $it") }
            header("Accept", "application/json")
        }
        Spotify.hooks.recordNetworkRequest("spclient", "soundfinder", response.status.value)
        if (response.status == HttpStatusCode.NotFound) return SpotifyEpisodeAudio()
        if (!response.succeeded) throw SpotifyException(response.status.value, "soundfinder HTTP ${response.status.value}")
        val root = readObject(response.bodyAsText())
        val pass = root.str("passthrough")?.uppercase().orEmpty().ifBlank { "NONE" }
        return SpotifyEpisodeAudio(
            url = root.str("passthroughUrl")?.takeIf { it.startsWith("http") && pass != "NONE" },
            passthrough = pass,
            format = root.str("format").orEmpty(),
            copyUrls = root.arr("url").orEmpty().mapNotNull { element ->
                (element as? JsonPrimitive)?.content?.takeIf { it.startsWith("https://") }
            },
            fileId = root.str("fileId").orEmpty().takeIf { it.matches(Regex("[0-9a-f]{40}")) }.orEmpty(),
            videoId = root.objects("video").firstOrNull { it.bool("requiresDRM") == false }
                ?.str("manifestId")?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }.orEmpty(),
        )
    }

    /** The video that [videoId] names, or null when it cannot be played ([parseEpisodeVideo]) or does not exist. */
    suspend fun video(videoId: String): SpotifyEpisodeVideo? {
        val text = nullWhenMissing { spclientJson("manifests/v9/json/sources/$videoId/options/supports_drm", accountToken(), "video", videoId) }
        return text?.let { parseEpisodeVideo(readObject(it)) }
    }
}
