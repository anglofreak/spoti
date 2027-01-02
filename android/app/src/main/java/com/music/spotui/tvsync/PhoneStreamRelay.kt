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

package com.music.spotui.tvsync

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.DriveCopy
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.media.HeaderInjectingHttpDataSourceFactory
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.QualityOrder
import com.music.spotui.threads.Workers
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking

/**
 * Streams a track to the paired TV through this phone's own stream sources.
 *
 * The TV asks for a track it cannot find among the phone's downloads and cached copies
 * (`/v1/stream/relay`). The phone resolves it with the sources in its Playback order (stream
 * extensions and Orpheon extensions), reads the audio through its playback cache, so the phone
 * keeps a copy as well, and writes the requested byte ranges to the TV. A resolved stream is kept
 * for a few minutes per track, so the TV's probe, its playback request and later seeks share one
 * resolution. Direct is not used here: it plays only inside the phone's own player; its finished
 * copies are served as cached copies instead (see [PhoneCacheCatalog]). When the phone's order
 * reaches Direct before any source has the track, the phone answers that Direct is next and which
 * sources it already tried, so the TV continues the same order with its own Direct. A speaker has no
 * Direct of its own, so for a [Speaker] the sources after Direct are asked as well.
 */
@OptIn(UnstableApi::class)
object PhoneStreamRelay {

    private const val TAG = "PhoneStreamRelay"
    private const val SESSION_IDLE_MS = 8L * 60_000L
    private const val MAX_SESSIONS = 4

    /** Response header naming the sources the phone tried without a stream, comma separated. */
    const val HEADER_TRIED = "X-Spotishit-Tried"

    /** Response header naming the next source in the phone's order that the TV should use itself. */
    const val HEADER_NEXT = "X-Spotishit-Next"

    /** Response header naming the source an answer comes from, by its id. */
    const val HEADER_SOURCE = "X-Spotishit-Source"

    /**
     * A speaker that asks for a song, with the ids of the sources whose stream of it the speaker did not play.
     * With [wanted], only the sources named there are asked, in that order instead of the phone's own.
     *
     * A [computer] has a decoder for Apple Lossless and reads a song once, from its beginning to its end, so
     * it can also have a stream that an extension writes into a pipe. With [skipsMisses], a source that is
     * known not to have the song is not asked for it again.
     */
    class Speaker(
        val refused: Set<String> = emptySet(), val wanted: List<String> = emptyList(), val computer: Boolean = false,
        val skipsMisses: Boolean = false,
    ) {
        /** Whether the speaker can play what [source] has, of which [format] is the codec or the name of the quality. */
        fun plays(source: String, format: String): Boolean = source !in refused && (wanted.isEmpty() || source in wanted) &&
            !(if (computer) SURROUND else UNSUPPORTED).containsMatchIn(format)

        private companion object {
            /** Formats that Cast receivers for sound do not decode. */
            val UNSUPPORTED = Regex("alac|e-?ac-?3|ec-3|atmos", RegexOption.IGNORE_CASE)

            /** Formats that a computer does not decode either. */
            val SURROUND = Regex("e-?ac-?3|ec-3|atmos", RegexOption.IGNORE_CASE)
        }
    }

    /** What a resolution attempt found when it found no stream. */
    private class Outcome {
        val tried = ArrayList<String>()
        var next: String = ""
    }

    /** A resolved stream the TV can read ranges of. */
    private class Session(
        val trackId: String,
        val key: String,
        val uri: Uri,
        val upstream: DataSource.Factory,
        @Volatile var length: Long,
        val mimeType: String,
        val label: String,
        val release: (() -> Unit)?,
        /** The id of the source the stream comes from, and its codec or the name of its quality. */
        val source: String = "",
        val format: String = "",
    ) {
        val createdAtMs: Long = SystemClock.elapsedRealtime()
        @Volatile var usedAtMs: Long = createdAtMs

        /** The bytes come out of a pipe, so they can be read a single time. */
        @Volatile var once: Boolean = false
    }

    /** The source of a stream refused or broke off a read, as opposed to the receiver that closed its connection. */
    private class SourceStopped(cause: IOException) : IOException(cause)

    private val sessions = ConcurrentHashMap<String, Session>()

    // Loads the start of a newly resolved stream into the phone's cache, one at a time.
    private val warmer = Workers.single("Spoti-relay-warm")
    private const val WARM_BYTES = 1L shl 20

    /** How often one answer asks for its song again when the source breaks off. */
    private const val MAX_RENEWALS = 3

    /** An address of this age can have ended, so a source that refuses it is asked for another one. */
    private const val FRESH_MS = 60_000L

    // Drops written bytes; used when only the cache should be filled (works on every API level).
    private val DISCARD = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
    private val locks = ConcurrentHashMap<String, Any>()

    /** Kept starts of songs whose source did not give the rest, by their key in the cache. They are not used again until the app starts anew. */
    private val ended = ConcurrentHashMap.newKeySet<String>()

    /**
     * Handles one relay request from [tvName], which is a [speaker] or, without one, a paired TV. The song is
     * wanted in the quality [tier]. Runs on the companion server's client thread.
     */
    fun serve(
        context: Context, query: Map<String, String>, rangeHeader: String?, headOnly: Boolean, output: OutputStream, tvName: String,
        speaker: Speaker? = null, tier: String = PluginRoutes.playbackTier(context),
    ) {
        val app = context.applicationContext
        val trackId = query["spotifyId"].orEmpty().trim()
        if (trackId.length != 22) {
            TvLanHttp.writeResponse(output, 400, contentType = "text/plain", body = "Missing track".toByteArray())
            return
        }
        // A copy that became complete after the TV's last index refresh is served from disk.
        PhoneCacheCatalog.find(app, trackId) { source, format -> speaker?.plays(source, format) ?: true }?.takeIf { isGoodFor(app, tier, it, speaker) }?.let { copy ->
            Log.i(TAG, "relay $trackId to $tvName from a cached copy")
            PhoneCacheCatalog.serve(app, copy, output, rangeHeader, headOnly)
            return
        }
        val outcome = Outcome()
        val session = sessionFor(app, trackId, query, outcome, speaker, tier)
        if (session == null) {
            TvLanHttp.writeResponse(
                output,
                404,
                contentType = "text/plain",
                body = "No source has this track".toByteArray(),
                extraHeaders = mapOf(
                    HEADER_TRIED to outcome.tried.joinToString(","),
                    HEADER_NEXT to outcome.next,
                ),
            )
            return
        }
        session.usedAtMs = SystemClock.elapsedRealtime()
        val renew = { sessionFor(app, trackId, query, Outcome(), speaker, tier) }
        if (headOnly && session.length > 0L) {
            // A probe usually comes just before playback or for the next track: the start of the
            // stream is read into the phone's cache now, so the TV's first read is served locally.
            warmer.execute {
                runCatching {
                    copy(app, session, 0L, minOf(WARM_BYTES, session.length), DISCARD, renew)
                }
            }
        }
        val headers = mapOf(
            TvLanHttp.HEADER_QUALITY to session.label,
            TvLanHttp.HEADER_MIME to session.mimeType,
            HEADER_SOURCE to session.source,
        )
        if (session.once) {
            writeOnce(app, session, output, headOnly, headers, renew)
            return
        }
        if (session.length <= 0L) {
            writeUnknownLength(app, session, output, headOnly, headers)
            return
        }
        TvLanHttp.writeRangedResponse(
            output = output,
            total = session.length,
            contentType = session.mimeType,
            rangeHeader = rangeHeader,
            headOnly = headOnly,
            extraHeaders = headers,
        ) { start, length, sink -> copy(app, session, start, length, sink, renew) }
    }

    /**
     * Whether a cached copy that was made for playing has the quality [tier], when that is not the one for
     * playing, or when a [speaker] chose its sources and the copy is not from the first of them.
     */
    private fun isGoodFor(context: Context, tier: String, copy: PhoneCacheCatalog.Copy, speaker: Speaker?): Boolean =
        tier == PluginRoutes.playbackTier(context) && (speaker?.wanted.isNullOrEmpty() || speaker?.wanted?.first() == copy.source) ||
        copy.entry.run { DriveCopy.meets(tier, ext, DriveCopy.kbpsOf(bytes, durationMs)) }

    /** Drops the resolved streams of [trackId], so the next request asks the sources again. */
    fun forget(trackId: String) {
        for (session in sessions.values) if (session.trackId == trackId) drop(session)
    }

    /** Drops every resolved stream, for example when the phone is unpaired. */
    fun clear() {
        for (session in sessions.values) runCatching { session.release?.invoke() }
        sessions.clear()
    }

    private fun sessionFor(
        context: Context, trackId: String, query: Map<String, String>, outcome: Outcome, speaker: Speaker?, tier: String,
    ): Session? {
        val name = listOf(trackId, tier).plus(speaker?.wanted.orEmpty()).joinToString("|")
        // Addresses of sources are valid for a limited time, so one that was not used for a while is asked for again.
        trim()
        if (speaker != null) sessions[name]?.let { if (!speaker.plays(it.source, it.format)) drop(it) }
        sessions[name]?.let { return it }
        val lock = locks.getOrPut(name) { Any() }
        synchronized(lock) {
            sessions[name]?.let { return it }
            makeRoom()
            val started = SystemClock.elapsedRealtime()
            val created = runCatching { resolve(context, trackId, query, outcome, speaker, tier) }
                .onFailure { Log.w(TAG, "relay $trackId failed: ${it.javaClass.simpleName} ${it.message}") }
                .getOrNull()
            val ms = SystemClock.elapsedRealtime() - started
            if (created == null) {
                Log.i(TAG, "relay $trackId: no source in $ms ms (tried ${outcome.tried}, next '${outcome.next}')")
                return null
            }
            Log.i(TAG, "relay $trackId resolved by ${created.label} in $ms ms (${created.length} B)")
            sessions[name] = created
            return created
        }
    }

    /** Drops [session]; the next request for its song asks the sources again. */
    private fun drop(session: Session) {
        if (sessions.values.remove(session)) runCatching { session.release?.invoke() }
    }

    /** Reads from the source of [session], which stays in use meanwhile and is dropped when the source refuses or breaks off. */
    private inline fun <T> reading(session: Session, read: () -> T): T = try {
        session.usedAtMs = SystemClock.elapsedRealtime()
        read()
    } catch (e: IOException) {
        Log.i(TAG, "relay ${session.trackId}: ${session.label} ended with ${e.javaClass.simpleName}")
        drop(session)
        throw SourceStopped(e)
    }

    private fun trim() {
        val now = SystemClock.elapsedRealtime()
        for (session in sessions.values) if (now - session.usedAtMs > SESSION_IDLE_MS) drop(session)
    }

    private fun makeRoom() {
        while (sessions.size >= MAX_SESSIONS) {
            val oldest = sessions.values.minByOrNull { it.usedAtMs } ?: break
            sessions.values.remove(oldest)
            runCatching { oldest.release?.invoke() }
        }
    }

    /** The sources to ask in the quality [tier]: the phone's, or those that [speaker] names. One that has no place in this quality is named there too. */
    private fun sources(context: Context, tier: String, speaker: Speaker?): List<PluginRoutes.SourceRow> {
        val rows = PluginRoutes.sourceRows(context, tier)
        val wanted = speaker?.wanted.orEmpty()
        if (wanted.isEmpty()) return rows
        val all = rows + QualityOrder.tiers(downloads = false).filter { it != tier }.flatMap { PluginRoutes.sourceRows(context, it) }
        return wanted.mapNotNull { id -> all.firstOrNull { it.providerId == id } }
    }

    private fun songOf(trackId: String, query: Map<String, String>) = SongsModel(
        id = 0,
        title = query["title"].orEmpty(),
        album = query["album"].orEmpty(),
        singer = query["artist"].orEmpty(),
        coverUri = query["cover"].orEmpty(),
        url = "https://open.spotify.com/track/$trackId",
        spotifyTrackId = trackId,
        durationMs = query["durationMs"]?.toIntOrNull() ?: 0,
        explicit = query["explicit"].toBoolean(),
    )

    /** Asks the sources in the phone's Playback order for [trackId] in the quality [tier] and opens the first stream found. */
    private fun resolve(
        context: Context, trackId: String, query: Map<String, String>, outcome: Outcome, speaker: Speaker?, tier: String,
    ): Session? {
        if (!PluginRoutes.streamRouted()) return null
        val song = songOf(trackId, query)
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        val excluded = PluginRoutes.switchedOffFor(context, song)
        val rows = sources(context, tier, speaker).filterNot {
            it.providerId in excluded ||
                speaker != null && it.providerId in speaker.refused ||
                speaker?.computer == true && it.providerId == ProviderDefaults.COMPUTER_ID
        }
        cachedStartSession(context, trackId, song, tier, rows, outcome, speaker)?.let { return it }
        for (row in rows) {
            if (row.providerId == ProviderDefaults.DIRECT_ID) {
                if (speaker != null) continue
                // Direct plays only in this phone's own player, so the TV plays it itself; the
                // sources after Direct are not asked here, which keeps the user's order.
                outcome.next = row.providerId
                return null
            }
            outcome.tried += row.providerId
            if (speaker?.skipsMisses == true && hasNothing(row.providerId, descriptor)) continue
            sourceSession(context, trackId, song, tier, row, descriptor, speaker)?.let { return it }
        }
        if (speaker == null) return otherVersion(context, trackId, song, tier, rows, speaker)
        // The app's own YouTube source is otherwise asked only where Direct cannot be used, and with a
        // speaker that is everywhere.
        val youTube = ProviderDefaults.YOUTUBE_ID
        val hasIt = speaker.wanted.isEmpty() && PluginRoutes.host()?.registry?.listBuiltInProviders()?.any { it.providerId == youTube } == true
        if (hasIt && youTube !in excluded && youTube !in speaker.refused && rows.none { it.providerId == youTube }) {
            outcome.tried += youTube
            hostSession(context, trackId, song, tier, youTube, "YouTube", descriptor, speaker)?.let { return it }
        }
        otherVersion(context, trackId, song, tier, rows, speaker)?.let { return it }
        if (rows.any { it.providerId == ProviderDefaults.DIRECT_ID }) outcome.next = ProviderDefaults.DIRECT_ID
        return null
    }

    /**
     * The song from the first of [rows] that has it only in its other version, clean or explicit, for
     * a song that no source has as it is wanted.
     */
    private fun otherVersion(
        context: Context, trackId: String, song: SongsModel, tier: String, rows: List<PluginRoutes.SourceRow>, speaker: Speaker?,
    ): Session? {
        // Described anew, because the sources were asked after the catalogue said whether the song is explicit.
        val wanted = PluginRoutes.descriptor(song, tier, pinned = false)
        val either = RecordingIdentity.allowingOtherVersion(wanted, true)
        val dispatcher = PluginRoutes.host()?.dispatcher
        return rows.firstNotNullOfOrNull { row ->
            val hasOther = OrpheonRuntime.streamProvider(row.providerId)?.let { it.isCatalogMiss(wanted) && !it.isCatalogMiss(either) }
                ?: dispatcher?.hasOnlyOtherVersion(row.providerId, wanted)
            if (hasOther == true) sourceSession(context, trackId, song, tier, row, either, speaker) else null
        }
    }

    /** Asks the source of [row] for [song] and opens its stream; null when it has none that can be read here. */
    private fun sourceSession(
        context: Context, trackId: String, song: SongsModel, tier: String, row: PluginRoutes.SourceRow, descriptor: TrackDescriptor,
        speaker: Speaker?,
    ): Session? {
        if (!row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            return hostSession(context, trackId, song, tier, row.providerId, row.displayName, descriptor, speaker)
        }
        val provider = OrpheonRuntime.streamProvider(row.providerId) ?: return null
        if (provider.isCatalogMiss(descriptor) || provider.isPaused()) return null
        val stream = runCatching { runBlocking { provider.warmStream(descriptor) } }.getOrNull() ?: return null
        val url = stream.streamUrl?.takeIf { it.isNotBlank() && stream.transportType == PluginContract.TransportType.URL }
            ?: return null
        if (speaker?.plays(row.providerId, formatOf(stream)) == false) return null
        val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() } ?: url
        val key = PlaybackCache.extensionKey(row.providerId, tier, "spotify:track:$trackId", asset, explicit = song.explicit)
        val stored = remember(context, key, stream)
        return Session(
            trackId = trackId,
            key = stored,
            uri = Uri.parse(url),
            upstream = HeaderInjectingHttpDataSourceFactory(stream.headers, DeferredStreamDataSource.USER_AGENT),
            length = knownLength(context, key, stream),
            mimeType = mimeOf(stream),
            label = label(row.displayName, stream),
            release = null,
            source = row.providerId,
            format = formatOf(stream),
        )
    }

    /** Asks the extension or built-in source [providerId] for [song] and opens its stream; null when it has none that can be read here. */
    private fun hostSession(
        context: Context, trackId: String, song: SongsModel, tier: String, providerId: String, displayName: String,
        descriptor: TrackDescriptor, speaker: Speaker?,
    ): Session? {
        val host = PluginRoutes.host() ?: return null
        val resolved = runBlocking {
            host.dispatcher.resolvePlayback(
                track = descriptor,
                interactiveTap = true,
                pinnedProviderId = providerId,
                enrichIdentity = true,
            )
        } as? PluginHostResult.Success ?: return null
        val stream = resolved.value.streamResult ?: return null
        fun close() {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
        }
        val pipe = stream.transportType == PluginContract.TransportType.PIPE_FD
        val readable = if (pipe) speaker?.computer == true else stream.seekable &&
            (stream.transportType == PluginContract.TransportType.URL || stream.transportType == PluginContract.TransportType.SEEKABLE_FD)
        if (!readable || speaker?.plays(providerId, formatOf(stream)) == false) {
            close()
            return null
        }
        val resolvedTier = resolved.value.streamTier ?: tier
        val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
            ?: when {
                stream.transportType == PluginContract.TransportType.URL -> stream.streamUrl.orEmpty()
                // Without a name for the file, the bytes of a pipe are not kept.
                pipe -> ""
                else -> PlaybackCache.externalAssetKey(providerId, resolvedTier, trackId)
            }
        val key = if (asset.isEmpty() && pipe) "" else PlaybackCache.extensionKey(providerId, resolvedTier, "spotify:track:$trackId", asset, explicit = song.explicit)
        val bridged = host.streamBridge.bridge(
            pluginId = providerId,
            streamResult = stream,
            title = song.title,
            artist = song.singer,
            coverUri = song.coverUri,
            album = song.album,
        ) as? PluginHostResult.Success
        if (bridged == null) {
            close()
            return null
        }
        val media = bridged.value
        val uri = media.mediaItem.localConfiguration?.uri
        if (uri == null) {
            media.close()
            return null
        }
        val stored = if (key.isEmpty()) "" else remember(context, key, stream)
        return Session(
            trackId = trackId,
            key = stored,
            uri = uri,
            upstream = media.dataSourceFactory,
            length = knownLength(context, key, stream),
            mimeType = mimeOf(stream),
            label = label(resolved.value.providerDisplayName.ifBlank { displayName }, stream),
            release = { runCatching { media.close() } },
            source = providerId,
            format = formatOf(stream),
        ).apply { once = pipe }
    }

    /** The codec and the name of the quality of [stream], as far as its source tells them. */
    private fun formatOf(stream: StreamResult): String =
        listOfNotNull(stream.audio?.codec, stream.audio?.qualityLabel, stream.audio?.mimeType).joinToString(" ")

    /**
     * A session for a song whose first [PlaybackCache.INSTANT_START_BYTES] or more are already in
     * the phone's cache from a source in the Playback order (ahead of Direct). The cached bytes are
     * served at once; the source is asked for the rest only when a read passes the cached part.
     *
     * Only a source that comes before every other one that may have the song is used this way, so a
     * song does not come from a source further down because that one was played before.
     */
    private fun cachedStartSession(
        context: Context,
        trackId: String,
        song: SongsModel,
        tier: String,
        rows: List<PluginRoutes.SourceRow>,
        outcome: Outcome,
        speaker: Speaker?,
    ): Session? {
        val cache = runCatching { PlaybackCache.cache(context) }.getOrNull() ?: return null
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
            .filter { it.startsWith("extension|") && it.contains("spotify:track:$trackId") }
        if (keys.isEmpty()) return null
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        // The TV plays Direct itself, so what comes after it is not looked at here.
        val asked = if (speaker == null) rows.takeWhile { it.providerId != ProviderDefaults.DIRECT_ID } else rows.filter { it.providerId != ProviderDefaults.DIRECT_ID }
        return inOrder(asked, { cachedStart(context, trackId, song, tier, it, keys, speaker) }) { hasNothing(it.providerId, descriptor) }
    }

    /** What the first of [rows] gives that may have the song: those before it are known to have [nothing]. */
    internal fun <R, T : Any> inOrder(rows: List<R>, kept: (R) -> T?, nothing: (R) -> Boolean): T? {
        for (row in rows) {
            kept(row)?.let { return it }
            if (!nothing(row)) return null
        }
        return null
    }

    /** Whether the source [providerId] is known to have nothing for the song that [query] describes. */
    fun hasNothing(context: Context, providerId: String, query: Map<String, String>, tier: String): Boolean =
        hasNothing(providerId, PluginRoutes.descriptor(songOf(query.getValue("spotifyId"), query), tier, pinned = false))

    /** Whether the source [providerId] is known to have nothing for the song of [descriptor], so the next one is asked. */
    private fun hasNothing(providerId: String, descriptor: TrackDescriptor): Boolean {
        OrpheonRuntime.streamProvider(providerId)?.let { return it.isCatalogMiss(descriptor) || it.isPaused() }
        return PluginRoutes.host()?.dispatcher?.hasNothingNow(providerId, descriptor) ?: true
    }

    /** The start of the song that the phone has kept from the source of [row], among the cached files [keys]. */
    private fun cachedStart(
        context: Context, trackId: String, song: SongsModel, tier: String, row: PluginRoutes.SourceRow, keys: List<String>, speaker: Speaker?,
    ): Session? {
        val isPlayed = tier == PluginRoutes.playbackTier(context)
        val own = "extension|${row.providerId}|"
        // A computer names the quality it wants, and a file in a lower one is not played in its place.
        val named = keys.filter { it.startsWith(own) && PlaybackCache.isUsableCopy(it, song.explicit) }
            .sortedByDescending { it.startsWith("$own$tier|") }
        for (key in named) {
            if (key in ended) continue
            if (!key.startsWith("$own$tier|") && (!isPlayed || speaker?.computer == true)) break
            val length = PlaybackCache.contentLength(context, key)
            if (length <= 0L || PlaybackCache.cachedPrefixBytes(context, key) < PlaybackCache.INSTANT_START_BYTES) continue
            val container = PlaybackCache.streamContainer(context, key).orEmpty().lowercase(Locale.ROOT)
            val mime = PlaybackCache.streamMimeType(context, key)?.takeIf { it.isNotBlank() } ?: when (container) {
                "flac" -> "audio/flac"
                "m4a", "mp4", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                "webm" -> "audio/webm"
                else -> continue
            }
            val quality = PlaybackCache.streamQualityLabel(context, key).orEmpty()
            if (speaker?.plays(row.providerId, quality) == false) continue
            val label = TvLanHttp.joinLabel(listOf(row.displayName, quality))
            val providerId = row.providerId
            val upstream = com.music.spotui.cache.DeferredStreamDataSource.Factory(
                label = song.title.ifBlank { trackId },
                resolver = { resolveFor(context, providerId, song, tier, key).also { if (it == null) ended += key } },
                expectedLength = length,
                onLengthMismatch = { PlaybackCache.removeCopy(context, key, expectedLength = length) },
            )
            Log.i(TAG, "relay $trackId from the phone's cached start ($label)")
            return Session(
                trackId = trackId,
                key = key,
                uri = Uri.parse("https://${com.music.spotui.cache.DeferredStreamDataSource.PLACEHOLDER_HOST}/relay/$trackId"),
                upstream = upstream,
                length = length,
                mimeType = mime,
                label = label,
                release = null,
                source = row.providerId,
                format = quality,
            )
        }
        return null
    }

    /** Resolves [providerId]'s stream of [song] when a relayed read passes the cached start. */
    private fun resolveFor(context: Context, providerId: String, song: SongsModel, tier: String, key: String): com.music.spotui.cache.DeferredStreamDataSource.Resolved? {
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = true)
        val orpheon = OrpheonRuntime.streamProvider(providerId)
        if (orpheon != null) {
            val stream = runCatching { runBlocking { orpheon.warmStream(descriptor) } }.getOrNull() ?: return null
            return com.music.spotui.cache.DeferredStreamDataSource.Resolved.of(stream)
        }
        val host = PluginRoutes.host() ?: return null
        val resolved = runBlocking {
            host.dispatcher.resolvePlayback(
                track = descriptor,
                interactiveTap = true,
                pinnedProviderId = providerId,
                enrichIdentity = false,
            )
        } as? PluginHostResult.Success ?: run {
            // The source had this song before, so its refusal is about this moment and not about the song.
            host.dispatcher.noteHadTrack(providerId, descriptor)
            return null
        }
        val stream = resolved.value.streamResult ?: return null
        if (stream.transportType == PluginContract.TransportType.URL) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return com.music.spotui.cache.DeferredStreamDataSource.Resolved.of(stream)
        }
        // Only its name tells that a pipe gives the file whose start was kept.
        val name = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY).orEmpty()
        val another = stream.transportType == PluginContract.TransportType.PIPE_FD && (name.isBlank() || name !in key)
        val bridged = (if (another) null else host.streamBridge.bridge(
            pluginId = providerId,
            streamResult = stream,
            title = song.title,
            artist = song.singer,
            coverUri = song.coverUri,
            album = song.album,
        )) as? PluginHostResult.Success ?: run {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return null
        }
        return com.music.spotui.cache.DeferredStreamDataSource.Resolved(
            contentLength = knownLength(context, "", stream),
            customDataSource = bridged.value.dataSourceFactory.createDataSource(),
            onClose = { bridged.value.close() },
        )
    }

    /**
     * Records the length and format of [stream] under [key] and returns the key its bytes are
     * cached under: [key], or a key of its own when a different copy under [key] is in use (see
     * PlaybackCache.admitStream), so the two files are never mixed.
     */
    private fun remember(context: Context, baseKey: String, stream: StreamResult): String {
        val length = stream.audio?.contentLengthBytes ?: -1L
        val key = if (PlaybackCache.admitStream(context, baseKey, length)) baseKey else "$baseKey#length=$length"
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
        )
        return key
    }

    private fun knownLength(context: Context, key: String, stream: StreamResult): Long {
        stream.audio?.contentLengthBytes?.takeIf { it > 0L }?.let { return it }
        PlaybackCache.contentLength(context, key).takeIf { it > 0L }?.let { return it }
        val growing = stream.extras.getBoolean(com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD, false)
        if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && !growing) {
            runCatching { stream.streamFd?.statSize ?: -1L }.getOrDefault(-1L).takeIf { it > 0L }?.let { return it }
        }
        return -1L
    }

    private fun mimeOf(stream: StreamResult): String {
        stream.audio?.mimeType?.takeIf { it.isNotBlank() }?.let { return it }
        return when (stream.audio?.container.orEmpty().lowercase(Locale.ROOT)) {
            "flac" -> "audio/flac"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "webm" -> "audio/webm"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
    }

    private fun label(provider: String, stream: StreamResult): String =
        TvLanHttp.joinLabel(listOf(provider, stream.audio?.qualityLabel.orEmpty()))

    /** A data source that reads [session] through the playback cache, filling it as it goes. A stream without a name there is read as it is. */
    private fun source(context: Context, session: Session): DataSource {
        if (session.key.isEmpty()) return session.upstream.createDataSource()
        val cache = PlaybackCache.cache(context)
        return CacheDataSource(
            cache,
            session.upstream.createDataSource(),
            FileDataSource(),
            PlaybackCache.sinkFactory(cache).createDataSink(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )
    }

    /**
     * Writes [length] bytes of [session] from [start] on to [sink]. A receiver takes a song as slowly as
     * it plays it, so the source can break off or its address can end long before the song does; then
     * [renew] gives another stream of the song, and the answer goes on where it stopped when that is the
     * same file. Without it, the receiver would take the end of the answer for the end of the song.
     */
    private fun copy(context: Context, session: Session, start: Long, length: Long, sink: OutputStream, renew: () -> Session?) {
        var current = session
        var written = 0L
        var renewals = 0
        while (true) {
            val before = written
            var cause: IOException? = null
            try {
                copyPart(context, current, start + written, length - written, sink) { written += it }
            } catch (stopped: SourceStopped) {
                cause = stopped
            }
            if (written >= length) return
            val stopped = cause ?: IOException("the source ended ${length - written} B early").also { drop(current) }
            val aged = SystemClock.elapsedRealtime() - current.createdAtMs > FRESH_MS
            if (renewals++ >= MAX_RENEWALS || (written == before && !aged)) throw stopped
            val next = renew() ?: throw stopped
            if (next.source != current.source) throw stopped
            if (next.length <= 0L && next.key == current.key) next.length = current.length
            if (next.length != current.length) throw stopped
            Log.i(TAG, "relay ${session.trackId}: ${next.label} goes on after $written of $length B")
            current = next
        }
    }

    /** Reads one stream of the song until [length] bytes were written, and counts them with [wrote]. */
    private inline fun copyPart(context: Context, session: Session, start: Long, length: Long, sink: OutputStream, wrote: (Int) -> Unit) {
        val source = source(context, session)
        val spec = DataSpec.Builder()
            .setUri(session.uri)
            .setKey(session.key)
            .setPosition(start)
            .setLength(length)
            .build()
        try {
            reading(session) { source.open(spec) }
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val n = reading(session) { source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()) }
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                sink.write(buffer, 0, n)
                remaining -= n
                wrote(n)
            }
            sink.flush()
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * Writes a stream that comes out of a pipe. A first request that asks only for the headers leaves the
     * pipe untouched; the one that reads it takes the session with it, and another one gets a stream of its
     * own from [renew]. The answer is sent in pieces unless its length is known, so the receiver can tell
     * a song that broke off from one that has ended.
     *
     * The extension writes into the pipe from its own process, which can have ended while nobody read. The
     * first bytes are therefore read before the answer begins, and without them [renew] is asked once more.
     */
    private fun writeOnce(
        context: Context, session: Session, output: OutputStream, headOnly: Boolean, extra: Map<String, String>, renew: () -> Session?,
    ) {
        fun take(one: Session) = one.once && sessions.values.remove(one)
        val buffer = ByteArray(64 * 1024)
        var own = if (headOnly || take(session)) session else renew()?.takeIf(::take)
        var begun = if (headOnly) null else own?.let { begin(context, it, buffer) }
        if (!headOnly && own != null && begun == null) {
            own = renew()?.takeIf(::take)
            begun = own?.let { begin(context, it, buffer) }
        }
        if (own == null || (begun == null && !headOnly)) {
            TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
            return
        }
        val pieces = own.length <= 0L
        val head = StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: ").append(own.mimeType).append("\r\nConnection: close\r\n")
            .append(if (pieces) "Transfer-Encoding: chunked\r\n" else "Content-Length: ${own.length}\r\n")
        for ((k, v) in extra) head.append(k).append(": ").append(v).append("\r\n")
        head.append("\r\n")
        if (begun == null) {
            output.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            return
        }
        val (source, first) = begun
        try {
            output.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            var written = 0L
            var n = first
            while (n >= 0) {
                if (n > 0) {
                    if (pieces) output.write("${Integer.toHexString(n)}\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                    output.write(buffer, 0, n)
                    if (pieces) output.write(LINE_END)
                    written += n
                }
                n = source.read(buffer, 0, buffer.size)
            }
            if (pieces) output.write("0\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            Log.i(TAG, "relay ${own.trackId}: ${own.label} sent $written B")
        } finally {
            runCatching { source.close() }
            runCatching { own.release?.invoke() }
        }
    }

    /** Opens the pipe of [session] and reads its first bytes into [buffer]. Null when it ended before them; the session is then given back. */
    private fun begin(context: Context, session: Session, buffer: ByteArray): Pair<DataSource, Int>? {
        val source = source(context, session)
        try {
            source.open(DataSpec.Builder().setUri(session.uri).setKey(session.key.ifEmpty { null }).build())
            var n = 0
            while (n == 0) n = source.read(buffer, 0, buffer.size)
            if (n > 0) return source to n
        } catch (e: IOException) {
            Log.i(TAG, "relay ${session.trackId}: ${session.label} had ended before it was read: ${e.message}")
        }
        runCatching { source.close() }
        runCatching { session.release?.invoke() }
        return null
    }

    private val LINE_END = "\r\n".toByteArray(StandardCharsets.ISO_8859_1)

    /**
     * Writes a stream whose length is not known yet (an extension still producing the file) as
     * one response that ends when the stream ends. Range requests are not offered for it.
     */
    private fun writeUnknownLength(context: Context, session: Session, output: OutputStream, headOnly: Boolean, extra: Map<String, String>) {
        val source = source(context, session)
        try {
            val spec = DataSpec.Builder().setUri(session.uri).setKey(session.key).setPosition(0L).build()
            val opened = reading(session) { source.open(spec) }
            if (opened > 0L && opened != C.LENGTH_UNSET.toLong()) session.length = opened
            val head = StringBuilder()
                .append("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(session.mimeType).append("\r\n")
                .append("Connection: close\r\n")
            if (session.length > 0L) head.append("Content-Length: ").append(session.length).append("\r\n")
            for ((k, v) in extra) head.append(k).append(": ").append(v).append("\r\n")
            head.append("\r\n")
            output.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            if (headOnly) {
                output.flush()
                return
            }
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = reading(session) { source.read(buffer, 0, buffer.size) }
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                output.write(buffer, 0, n)
            }
            output.flush()
        } finally {
            runCatching { source.close() }
        }
    }
}
