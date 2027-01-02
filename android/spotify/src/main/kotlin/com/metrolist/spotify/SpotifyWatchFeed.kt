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

/**
 * Requests preview feeds from spclient's `watch-feed-view` service: the songs of a playlist, an
 * album, an artist or a tag that have a preview clip, in their order. One answer carries about 30
 * songs, each with its clip, its Canvas video when it has one, its artists with their pictures and
 * follower counts, and up to three tags.
 *
 * The service speaks Protobuf. The request names the feed and its entity:
 *
 *   WatchFeedRequest { string feed_id = 1; string entity_id = 2; map<string, string> parameters = 99;
 *                      Pagination { bytes token = 1 } pagination = 101 }
 *
 * The answer is a list of layouts holding typed components (`google.protobuf.Any`); the parser
 * reads the components it knows and passes over the others. The session token is the same one the
 * lyrics and Canvas requests use. The layout is chosen by the client version named in the headers.
 */
object SpotifyWatchFeed {
    private const val ENDPOINT = "https://spclient.wg.spotify.com/watch-feed-view/v1/feed"
    private const val APP_PLATFORM = "Android"
    private const val APP_VERSION = "9.2.0.2053"

    /** The feed of a tag, whose entity is the tag's id. */
    const val TAG = "discovery-feed"

    /** The feed of a playlist. */
    const val PLAYLIST = "playlist"

    /** The feed of an album. */
    const val ALBUM = "album"

    /** The feed of an artist: songs the artist takes part in, the best known first and ten in an answer. */
    const val ARTIST = "artist"

    /** The feed of a podcast: a moment of each of its episodes, the newest first and ten in an answer. */
    const val SHOW = "show"

    /** The feed that begins with a moment of one podcast episode. */
    const val EPISODE = "episode"

    /** Any tag serves to look up one song, because the song asked for comes first (see [track]). */
    private const val LOOKUP_TAG = "37i9dQZF1F4AqNvYsN0ads"

    /** An artist of a song. [followers] is the service's own short text, such as "27.1M followers". */
    data class Artist(val id: String, val name: String, val image: String, val followers: String)

    /** A tag such as "#modern rock"; [id] names its feed ([TAG]). */
    data class Tag(val id: String, val title: String)

    /** One song of a feed. Empty texts mean the answer does not state them. */
    data class Item(
        val trackId: String,
        val title: String,
        val artistLine: String,
        val album: String,
        val cover: String,
        val clip: String,
        /** The address of the Canvas video, or empty when the song has none. */
        val canvas: String,
        val artists: List<Artist>,
        val tags: List<Tag>,
    )

    /**
     * A moment of a podcast episode, from [startMs] to [endMs] in it, or a short [video] of its own that leads to the
     * episode. [line] is the episode's date and length in the service's own words.
     */
    data class Moment(
        val episodeId: String,
        val title: String,
        val line: String,
        val cover: String,
        /** A picture out of the episode's video, or empty. */
        val still: String,
        /** The sound of the moment as a file of its own, or empty. */
        val clip: String,
        val startMs: Long,
        val endMs: Long,
        /** The podcast, described like an artist, or null. */
        val show: Artist?,
        val tags: List<Tag>,
        /** The name of the short video, or empty for a moment of the episode itself. */
        val video: String = "",
        /** What the short video is about. */
        val about: String = "",
    )

    /**
     * One answer: its songs, the token of the next answer (null at the end) and, for the feed of a
     * tag, the tag's own title followed by the neighbouring tags. The feeds of podcasts and of their
     * tags hold [moments] instead of songs.
     */
    class Page(val items: List<Item>, val next: ByteArray?, val tags: List<Tag>, val moments: List<Moment> = emptyList())

    /** The songs of the feed [kind] of [id]; [next] is the token of an earlier [Page]. */
    suspend fun page(kind: String, id: String, next: ByteArray? = null): Result<Page> =
        request(kind, id, emptyMap(), next)

    /** The details of one song, or a failure when the service has no preview of it. */
    suspend fun track(trackId: String): Result<Item> =
        request(TAG, LOOKUP_TAG, mapOf("firstItemUri" to "spotify:track:$trackId"), null).mapCatching { page ->
            page.items.firstOrNull { it.trackId == trackId } ?: throw Spotify.SpotifyException(404, "no preview of this song")
        }

    private suspend fun request(kind: String, id: String, parameters: Map<String, String>, next: ByteArray?): Result<Page> =
        runCatching {
            val token = Spotify.accessToken?.takeIf { it.isNotBlank() } ?: throw Spotify.SpotifyException(401, "Not authenticated")
            val body = ProtoWriter().string(1, kind).string(2, id)
            parameters.forEach { (name, value) -> body.bytes(99, ProtoWriter().string(1, name).string(2, value).toByteArray()) }
            if (next != null) body.bytes(101, ProtoWriter().bytes(1, next).toByteArray())
            val response = SpotifyCanvas.client.post(ENDPOINT) {
                header("Authorization", "Bearer $token")
                header("Accept", "application/protobuf")
                header("App-Platform", APP_PLATFORM)
                header("Spotify-App-Version", APP_VERSION)
                setBody(body.toByteArray(), SpotifyCanvas.PROTOBUF)
            }
            Spotify.hooks.recordNetworkRequest("watch-feed", id, response.status.value)
            if (response.status.value !in 200..299) throw Spotify.SpotifyException(response.status.value, "watch feed HTTP ${response.status.value}")
            parse(response.readRawBytes())
        }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }

    /** Reads an answer of the service. Songs without an id or a clip are left out, and episodes without a moment. */
    fun parse(answer: ByteArray): Page {
        val items = ArrayList<Item>()
        val moments = ArrayList<Moment>()
        val titles = ArrayList<String>()
        val pages = ArrayList<String>()
        var next: ByteArray? = null
        message(answer) { field ->
            when (field) {
                1 -> component(bytes()) { _, value -> tagTitles(value, titles) }
                2 -> component(bytes()) { type, value -> if (type.endsWith("Layout")) item(value, items, moments) }
                // The neighbouring tags are named by the addresses of their feeds.
                99 -> message(bytes()) { if (it == 1) pages += string() else skip() }
                100 -> message(bytes()) { if (it == 2) next = bytes() else skip() }
                else -> skip()
            }
        }
        val ids = pages.map { it.substringAfter("discovery-feed:", "").substringBefore('?') }
        // The header names the tag shown first, then its neighbours in the order of their addresses.
        val tags = if (titles.size == ids.size + 1) titles.drop(1).mapIndexed { i, title -> Tag(ids[i], title) } else emptyList()
        return Page(items, next?.takeIf { it.isNotEmpty() }, tags.filter { it.id.isNotEmpty() }, moments)
    }

    private fun tagTitles(header: ByteArray, titles: MutableList<String>) = message(header) { field ->
        if (field != 6) return@message skip()
        component(bytes()) { type, body ->
            if (type.endsWith("PivotingHeaderBodyComponent")) {
                message(body) { inner ->
                    if (inner != 1) return@message skip()
                    component(bytes()) { _, text -> message(text) { if (it == 2) titles += string() else skip() } }
                }
            }
        }
    }

    private class Draft {
        var id = ""
        var title = ""
        var line = ""
        var album = ""
        var cover = ""
        var clip = ""
        var canvas = ""
        var episode = ""
        var still = ""
        var about = ""

        /** The name of a video file, and the episode to which the row at the bottom leads. */
        var file = ""
        var linked = ""
        var startMs = 0L
        var endMs = 0L
        val artists = ArrayList<Artist>()
        val tags = ArrayList<Tag>()
    }

    private fun item(layout: ByteArray, items: MutableList<Item>, moments: MutableList<Moment>) {
        val draft = Draft()
        // Every field of a layout that holds components is read the same way, whatever its place.
        message(layout) { field ->
            if (!isBytes || field == 1 || field in 8..9) {
                skip()
            } else {
                component(bytes()) { type, value -> draft.read(type, value) }
            }
        }
        val show = draft.artists.firstOrNull()
        if (draft.episode.length == 22 && draft.endMs > draft.startMs) {
            moments += Moment(draft.episode, draft.title, draft.line, draft.cover, draft.still, draft.clip, draft.startMs, draft.endMs, show, draft.tags)
        } else if (draft.episode.isEmpty() && draft.linked.length == 22 && draft.file.isNotEmpty()) {
            val cover = draft.cover.ifEmpty { show?.image.orEmpty() }
            moments += Moment(draft.linked, draft.title, draft.line, cover, draft.still, "", 0L, 0L, show, draft.tags, draft.file, draft.about)
        } else if (draft.id.length == 22 && draft.clip.isNotEmpty()) {
            items += Item(draft.id, draft.title, draft.line, draft.album, draft.cover, draft.clip, draft.canvas, draft.artists, draft.tags)
        }
    }

    private fun Draft.read(type: String, value: ByteArray) {
        when (type) {
            "CanvasContent" -> message(value) { field ->
                when (field) {
                    1 -> id = string().substringAfterLast(':')
                    2 -> message(bytes()) { if (it == 1) canvas = string() else skip() }
                    3 -> clip = clip(bytes())
                    else -> skip()
                }
            }
            "TrackPreviewContent" -> message(value) { field ->
                when (field) {
                    1 -> id = string().substringAfterLast(':')
                    2 -> clip = clip(bytes())
                    3 -> cover = image(bytes()).ifEmpty { cover }
                    else -> skip()
                }
            }
            // A moment of an episode with a video, and of one that is only heard.
            "VideoContent" -> message(value) { field ->
                when (field) {
                    1 -> episode = episodeOf(string())
                    2 -> moment(bytes())
                    3 -> still = image(bytes())
                    else -> skip()
                }
            }
            "ReadAlongContent" -> message(value) { field ->
                if (field != 2) return@message skip()
                message(bytes()) {
                    when (it) {
                        1 -> moment(bytes())
                        3 -> episode = episodeOf(string())
                        else -> skip()
                    }
                }
            }
            "CreatorRowComponent" -> if (artists.isEmpty()) artists += artists(value)
            "HashtagRowComponent" -> message(value) { field ->
                if (field == 1) component(bytes()) { _, tag -> tag(tag)?.let(tags::add) } else skip()
            }
            "TrackContextMenuButtonComponent" -> message(value) { field ->
                if (field != 2) return@message skip()
                message(bytes()) {
                    when (it) {
                        2 -> album = string()
                        3 -> cover = image(bytes()).ifEmpty { cover }
                        else -> skip()
                    }
                }
            }
            "BoxedEntityRowComponentV2" -> message(value) { field ->
                when (field) {
                    1 -> title = string()
                    2 -> line = string()
                    3 -> image(bytes()).let { if (cover.isEmpty()) cover = it }
                    6 -> message(bytes()) { if (it == 1) linked = episodeOf(uri(bytes())) else skip() }
                    else -> skip()
                }
            }
            "ExpandableDescriptionRowComponent" -> message(value) { if (it == 1) about = string() else skip() }
        }
    }

    /** The file of a moment, whose address is named only when it is a sound, and where it lies in its episode. */
    private fun Draft.moment(source: ByteArray) = message(source) { field ->
        when (field) {
            1 -> string().let { if (it.startsWith("https://")) clip = it else file = it }
            3 -> startMs = varint()
            4 -> endMs = varint()
            else -> skip()
        }
    }

    private fun episodeOf(uri: String): String = uri.substringAfter("spotify:episode:", "")

    private fun uri(link: ByteArray): String {
        var uri = ""
        message(link) { if (it == 1) uri = string() else skip() }
        return uri
    }

    private fun clip(file: ByteArray): String {
        var base = ""
        var name = ""
        message(file) { field ->
            when (field) {
                1 -> base = string()
                2 -> name = string()
                else -> skip()
            }
        }
        return if (base.startsWith("https://") && name.isNotEmpty()) base + name else ""
    }

    private fun image(image: ByteArray): String {
        var url = ""
        message(image) { if (it == 1) url = string() else skip() }
        return url.takeIf { it.startsWith("https://") }.orEmpty()
    }

    /** A round picture is an artwork inside a visual. */
    private fun visual(visual: ByteArray): String {
        var url = ""
        message(visual) { if (it == 1) url = image(bytes()) else skip() }
        return url
    }

    private fun tag(value: ByteArray): Tag? {
        var id = ""
        var title = ""
        message(value) { field ->
            when (field) {
                1 -> id = string()
                2 -> title = string()
                else -> skip()
            }
        }
        return if (id.isNotEmpty() && title.isNotEmpty()) Tag(id, title) else null
    }

    /**
     * The artists of a song. One artist is described by the row itself; several are described by
     * the rows of the sheet that the row opens, each with its own follower count.
     */
    private fun artists(row: ByteArray): List<Artist> {
        val uris = ArrayList<String>()
        val pictures = ArrayList<String>()
        val listed = ArrayList<Artist>()
        var title = ""
        var subtitle = ""
        message(row) { field ->
            when (field) {
                1 -> uris += string()
                2 -> pictures += visual(bytes())
                3 -> title = string()
                4 -> subtitle = string()
                6 -> message(bytes()) { action ->
                    if (action != 2) return@message skip()
                    component(bytes()) { _, sheet ->
                        message(sheet) { entry ->
                            if (entry == 2) {
                                component(bytes()) { type, value -> if (type == "CreatorFollowRowComponent") listed += follow(value) }
                            } else {
                                skip()
                            }
                        }
                    }
                }
                else -> skip()
            }
        }
        if (listed.isNotEmpty()) return listed
        if (uris.size == 1) return listOf(Artist(uris[0].substringAfterLast(':'), title, pictures.firstOrNull().orEmpty(), subtitle))
        val names = title.split(", ")
        if (names.size != uris.size) return emptyList()
        return uris.mapIndexed { i, uri -> Artist(uri.substringAfterLast(':'), names[i], pictures.getOrElse(i) { "" }, "") }
    }

    private fun follow(row: ByteArray): Artist {
        var id = ""
        var picture = ""
        var name = ""
        var followers = ""
        message(row) { field ->
            when (field) {
                1 -> id = string().substringAfterLast(':')
                2 -> picture = visual(bytes())
                3 -> name = string()
                4 -> followers = string()
                else -> skip()
            }
        }
        return Artist(id, name, picture, followers)
    }

    /** Walks the fields of [data]; [read] takes or skips the value of each one. */
    private inline fun message(data: ByteArray, read: ProtoReader.(Int) -> Unit) {
        val reader = ProtoReader(data)
        while (reader.next()) reader.read(reader.field)
    }

    /** Opens a `google.protobuf.Any`: [read] gets the short name of its type and its content. */
    private inline fun component(any: ByteArray, read: (String, ByteArray) -> Unit) {
        var type = ""
        var value = ByteArray(0)
        val reader = ProtoReader(any)
        while (reader.next()) {
            when {
                reader.field == 1 && reader.isBytes -> type = reader.string().substringAfterLast('.')
                reader.field == 2 && reader.isBytes -> value = reader.bytes()
                else -> reader.skip()
            }
        }
        if (type.isNotEmpty()) read(type, value)
    }
}
