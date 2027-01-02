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
 * The messages of spclient's `extended-metadata` service, which answers with one kind of detail
 * for many catalog entries at once. It speaks Protobuf:
 *
 *   BatchedEntityRequest { repeated EntityRequest { string entity_uri = 1;
 *                          repeated ExtensionQuery { ExtensionKind extension_kind = 1 } query = 2 } entity_request = 2 }
 *   BatchedExtensionResponse { repeated EntityExtensionDataArray { repeated EntityExtensionData {
 *                              string entity_uri = 2; google.protobuf.Any extension_data = 3 } extension_data = 3 } = 2 }
 *
 * The session token is the same one the lyrics and Canvas requests use.
 */
internal object ExtendedMetadata {
    private const val ADDRESS = "https://spclient.wg.spotify.com/extended-metadata/v0/extended-metadata"

    /** The subjects of a show: `PodcastTopics { repeated PodcastTopic { string uri = 1; string title = 2 } topics = 1 }`. */
    const val PODCAST_TOPICS = 3L

    /** The genres and moods of a song: `ExtensionDescriptorData { repeated ExtensionDescriptor { string text = 1 } descriptors = 1 }`. */
    const val TRACK_DESCRIPTOR = 6L

    /** What an entry is called: `IdentityTrait { string type = 1; string name = 2; string description = 3 }`. */
    const val IDENTITY = 178L

    /** The pictures of an entry: a square one in field 1, and one in the shape of a video in a later field. */
    const val VISUALS = 179L

    /**
     * What the service says about an entry to all listeners: its plays in field 3, its place in a chart in field 7
     * (`{ { string name = 1 } chart = 1; int32 place = 2 }`) and whether it is verified in field 9.
     */
    const val REPUTATION = 185L

    /** The most entries one request asks for. */
    const val BATCH = 500

    /**
     * Asks for the detail [kind] of the entries [uris], at most [BATCH] of them, with its texts in the language of the
     * catalog when they are to be [translated]. [name] is noted in the network record.
     */
    suspend fun ask(name: String, uris: List<String>, kind: Long, translated: Boolean = false): Result<ByteArray> = SpotifyTags.request(name) { token ->
        SpotifyCanvas.client.post(ADDRESS) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/protobuf")
            if (translated) Spotify.hooks.configureCatalogRequest(this)
            setBody(body(uris, kind), SpotifyCanvas.PROTOBUF)
        }
    }.mapCatching { it.readRawBytes() }

    fun body(uris: List<String>, kind: Long): ByteArray {
        val query = ProtoWriter().varint(1, kind).toByteArray()
        val body = ProtoWriter()
        for (uri in uris) body.bytes(2, ProtoWriter().string(1, uri).bytes(2, query).toByteArray())
        return body.toByteArray()
    }

    /** Calls [read] with the address of every entry in [answer] and its details, which may be none. */
    inline fun entries(answer: ByteArray, read: (uri: String, details: List<ByteArray>) -> Unit) {
        ProtoReader(answer).each(2) { array ->
            array.each(3) { entity ->
                var uri = ""
                val details = ArrayList<ByteArray>()
                while (entity.next()) {
                    when (entity.field) {
                        2 -> uri = entity.string()
                        3 -> ProtoReader(entity.bytes()).let { any -> while (any.next()) if (any.field == 2 && any.isBytes) details += any.bytes() else any.skip() }
                        else -> entity.skip()
                    }
                }
                if (uri.isNotEmpty()) read(uri, details)
            }
        }
    }
}

/** Calls [read] for every nested message in the field [number]; the other fields are passed over. */
internal inline fun ProtoReader.each(number: Int, read: (ProtoReader) -> Unit) {
    while (next()) if (field == number && isBytes) read(ProtoReader(bytes())) else skip()
}

/** The text in the field [number], or null when the message has none. */
internal fun ProtoReader.text(number: Int): String? {
    while (next()) if (field == number && isBytes) return string() else skip()
    return null
}
