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
package com.music.spotui.extensions

import android.content.Context
import com.music.spotui.plugin.host.bundle.BundleInspectionResult
import com.music.spotui.plugin.host.bundle.BundleVerificationResult
import com.music.spotui.plugin.host.bundle.BundleVerifier
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.tukaani.xz.XZInputStream

/**
 * Sandboxed `.sxt` extension bundles packaged inside Spotishit's own signed APK so they can be
 * discovered and installed without Developer mode even before the remote catalog lists them.
 *
 * The build packs the files of `assets/extensions/` into one archive, because the bundles have much
 * of their code in common (`PackedAssets.kt` in build-logic). [BUNDLES] names the bundles in it and
 * the SHA-256 of the file each was made from.
 *
 * Each entry pins its exact SHA-256 digest and version. When the remote obeliskbots.us catalog
 * publishes an entry for the same extension ID, [BundleExtensionStore] prefers the catalog entry
 * and accepts normal signed updates from it.
 */
object BundledExtensions {

    /** The packaged bundles: a line with the file name and its SHA-256 for each. */
    private const val BUNDLES = "bundled/extensions.txt"

    /** The files of all bundles, each in a folder with the file name of its bundle. */
    private const val ARCHIVE = "bundled/extensions.zip.xz"

    /** Descriptor for one `.sxt` bundle shipped with the app; [fileName] is its name in `assets/extensions/`. */
    data class Spec(
        val id: String,
        val name: String,
        val version: String,
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val brandColor: Long,
        val tagline: String,
        val description: String,
        val features: Set<ExtensionFeature>,
        val sites: List<String>,
        val minHostApi: Int = 4,
    )

    /**
     * JioSaavn catalogue source. Its `.sxt` is not part of the public repository; a build lists it
     * only when the file is placed in `assets/extensions/`. It is offered in Discover, never
     * installed without the listener's tap.
     */
    val JIOSAAVN: Spec = Spec(
        id = ProviderDefaults.JIOSAAVN_ID,
        name = "JioSaavn",
        version = "1.1.3",
        fileName = "com.music.spotui.plugin.jiosaavn.sxt",
        sha256 = "037c414794c7cfb6bdd00e78dd7c8e353ea6de45a4a31e44cb37a3a50dbaef61",
        sizeBytes = 64_347L,
        brandColor = 0xFF1CA08CL,
        tagline = "AAC audio up to 320 kbps from the JioSaavn catalog",
        description = "Matches each song in the JioSaavn catalog through saavn.squid.wtf by title, artist and " +
            "length and plays the same recording. Songs without an exact match go to the next source in the " +
            "play order. The catalog offered depends on your region.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("zeus.squid.wtf", "saavn.squid.wtf", "saavncdn.com"),
        minHostApi = 7,
    )

    /**
     * Home Server (WebDAV): lists and plays the listener's own music files from a WebDAV server
     * they add under Library, Your servers (plugin API 1.6, "library"). Like JioSaavn, a build
     * lists it only when the file is placed in `assets/extensions/`.
     */
    val WEBDAV: Spec = Spec(
        id = "com.music.spotui.plugin.webdav",
        name = "Home Server (WebDAV)",
        version = "1.0.2",
        fileName = "com.music.spotui.plugin.webdav.sxt",
        sha256 = "cee3faad72892fc84f1e509747e132c39791393f17d09bbeabf79552fe7de01f",
        sizeBytes = 57_820L,
        brandColor = 0xFF5B4FD6L,
        tagline = "Play the music files on your own server",
        description = "Browse, search and play the music files on a WebDAV server you add, for example Nextcloud, " +
            "ownCloud or a NAS. Add the server under Library, Your servers. Only HTTPS servers are supported, and " +
            "Spoti plays each file straight from your server.",
        features = emptySet(),
        sites = emptyList(),
        minHostApi = 7,
    )

    /**
     * Tidal: plays the matching recording from the listener's own paid Tidal subscription, signed in
     * with a code on Tidal's page. Like JioSaavn, a build lists it only when the file is placed in
     * `assets/extensions/`.
     */
    val TIDAL: Spec = Spec(
        id = "com.music.spotui.plugin.tidal",
        name = "Tidal",
        version = "1.1.2",
        fileName = "com.music.spotui.plugin.tidal.sxt",
        sha256 = "46f651fc7e104c984af1614fdc59bee04a799b60061635728adc1e53411d7800",
        sizeBytes = 82_796L,
        brandColor = 0xFF2B2F3AL,
        tagline = "Lossless FLAC from your Tidal subscription",
        description = "Matches each song in Tidal's catalog by ISRC, or by title, artist and length, and plays " +
            "the same recording from your own Tidal subscription: FLAC (16-bit, 44.1 kHz) at Lossless quality or " +
            "higher, AAC otherwise. A paid Tidal subscription is needed; you sign in on Tidal's page with a code.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("tidal.com"),
        minHostApi = 7,
    )

    /**
     * Qobuz: plays the matching recording from the listener's own paid Qobuz subscription, signed in
     * on Qobuz's page. Like JioSaavn, a build lists it only when the file is placed in `assets/extensions/`.
     */
    val QOBUZ: Spec = Spec(
        id = "com.music.spotui.plugin.qobuz",
        name = "Qobuz",
        version = "1.1.2",
        fileName = "com.music.spotui.plugin.qobuz.sxt",
        sha256 = "74368525188fd56b8e65be708af193076cd434719d2eff21b657e0701284db1f",
        sizeBytes = 89_228L,
        brandColor = 0xFF1F3A73L,
        tagline = "Lossless and hi-res FLAC from your Qobuz subscription",
        description = "Matches each song in Qobuz's catalog by ISRC, or by title, artist and length, and plays " +
            "the same recording from your own Qobuz subscription: FLAC up to 24-bit and 192 kHz at Hi-Res quality, " +
            "16-bit FLAC at Lossless, MP3 320 kbps otherwise. A paid Qobuz subscription is needed; you sign in on " +
            "Qobuz's page.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("qobuz.com"),
        minHostApi = 7,
    )

    /**
     * ARCOD: plays the matching recording from ARCOD Player with the listener's ARCOD account, signed
     * in on ARCOD's page. Like JioSaavn, a build lists it only when the file is placed in `assets/extensions/`.
     */
    val ARCOD: Spec = Spec(
        id = ProviderDefaults.ARCOD_ID,
        name = "ARCOD",
        version = "1.0.5",
        fileName = "com.music.spotui.plugin.arcod.sxt",
        sha256 = "5c39d080ac3de2e9b193c4d7fc7eaf3b91708d4711fde46736678fdc09f2a42d",
        sizeBytes = 67_435L,
        brandColor = 0xFF3A165CL,
        tagline = "Lossless and hi-res FLAC from ARCOD Player",
        description = "Finds each song in ARCOD Player's catalog by ISRC, or by title, artist and length, and plays " +
            "the matching recording: FLAC up to 24-bit and 192 kHz at Hi-Res quality, 16-bit FLAC at Lossless, MP3 " +
            "320 kbps otherwise. An ARCOD account is needed; you sign in on ARCOD's own page.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("arcod.xyz"),
        minHostApi = 7,
    )

    /**
     * Cyan: finds each song in Amazon Music's catalogue through cyan-dl.pages.dev and plays and saves
     * the matching recording as lossless FLAC. Like JioSaavn, a build lists it only when the file is
     * placed in `assets/extensions/`.
     */
    val CYAN: Spec = Spec(
        id = ProviderDefaults.CYAN_ID,
        name = "Cyan",
        version = "1.0.9",
        fileName = "com.music.spotui.plugin.cyan.sxt",
        sha256 = "e90448b2bfd5b71c83dc79e84407ec20131a127cfc3df744a13179696a5b6b57",
        sizeBytes = 110_956L,
        brandColor = 0xFF0E9BB8L,
        tagline = "Lossless FLAC from Amazon Music through Cyan",
        description = "Finds each song in Amazon Music's catalog through cyan-dl.pages.dev by title, artist and " +
            "length, then plays and saves the matching recording as lossless FLAC. Spoti's lossless check " +
            "verifies the audio while it plays. No account is needed.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("cyan-dl.pages.dev", "d17vo8z6jop21h.cloudfront.net"),
        minHostApi = 7,
    )

    /**
     * Ak1ra: plays and saves lossless ALAC from Apple Music through wrapper-lite, with direct
     * streaming and no audio cache. Like JioSaavn, a build lists it only when the file is
     * placed in `assets/extensions/`.
     */
    val AK1RA: Spec = Spec(
        id = ProviderDefaults.AK1RA_ID,
        name = "Ak1ra",
        version = "2.0.5",
        fileName = "com.music.spotui.plugin.ak1ra.sxt",
        sha256 = "1e596fa97ee0e9feece6459af782adcc9c96008f566089800cb738f52e904b67",
        sizeBytes = 135_322L,
        brandColor = 0xFF19344AL,
        tagline = "Lightweight lossless ALAC playback and downloads from Apple Music",
        description = "Matches each song in the public iTunes catalog by title, artist and length, gets the " +
            "lossless ALAC HLS stream through wrapper-lite at wm.wol.moe with the listener's API key, and " +
            "pipes the repaired fragments directly to playback or a download without an audio cache. " +
            "Requires a wrapper-lite API key in the extension settings.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("wm.wol.moe", "itunes.apple.com", "aod.itunes.apple.com"),
        minHostApi = 7,
    )

    /**
     * Stash: matches each song in Tidal's catalogue and plays it through Stash's free Tidal relay,
     * as lossless FLAC at Lossless quality or higher and as AAC otherwise. Like JioSaavn, a build
     * lists it only when the file is placed in `assets/extensions/`.
     */
    val STASH: Spec = Spec(
        id = ProviderDefaults.STASH_ID,
        name = "Stash",
        version = "1.0.5",
        fileName = "com.music.spotui.plugin.stash.sxt",
        sha256 = "d300c97122f289ff71cfe9c5d1794723eec1f617bc22501e65e0b2d75eadf193",
        sizeBytes = 82_467L,
        brandColor = 0xFF8736C6L,
        tagline = "Lossless FLAC from Stash's free Tidal relay",
        description = "Matches each song in Tidal's catalogue by ISRC, or by title, artist and length, and plays " +
            "the matching recording through Stash's free Tidal relay: FLAC when Spoti's quality is Lossless " +
            "or higher, AAC otherwise. Each install has a free daily allowance of 300 track answers set by Stash, " +
            "counting FLAC and AAC answers together, with no account needed. Stash is free and open source under " +
            "GPL-3.0+.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf(
            "stash-tipjar.rawnaldclark.workers.dev",
            "stash-addon-tidal.stash-addons.workers.dev",
            "stash-tidal-relay.rawnaldclark.workers.dev",
            "tidal.com",
        ),
        minHostApi = 7,
    )

    /**
     * SpotiFLAC: matches each song in Qobuz's public catalogue and requests the FLAC file through
     * SpotiFLAC's provider gateway after a one-time device verification. Like JioSaavn, a build lists
     * it only when the file is placed in `assets/extensions/`.
     */
    val SPOTIFLAC: Spec = Spec(
        id = ProviderDefaults.SPOTIFLAC_ID,
        name = "SpotiFLAC",
        version = "1.1.7",
        fileName = "com.music.spotui.plugin.spotiflac.sxt",
        sha256 = "2be1e5613c19aa90c27f5db79bfd405ac4072c93a844cb569a45edd8d1dfccfb",
        sizeBytes = 92_726L,
        brandColor = 0xFF1DB954L,
        tagline = "Lossless FLAC playback and downloads",
        description = "Matches each song in Qobuz's public catalog by ISRC, or by title and artist, and requests " +
            "the FLAC file through SpotiFLAC's provider gateway (api.zarz.moe). It plays that file and saves it as a " +
            "download. The gateway asks for a device verification once; Spoti runs that browser check out of " +
            "sight when it can and shows the page only if Cloudflare needs an answer.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("api.zarz.moe", "www.qobuz.com", "akamaized.net"),
        minHostApi = 7,
    )

    /**
     * Monochrome 1.0.9 for Monochrome's current service: audio needs a session, which Monochrome
     * issues for the result of its browser check on monochrome.st/challenge. The app runs that
     * check out of sight ([AutomaticChecks]); no account is involved. Since 1.0.6 it
     * accepts the signed Cloudflare R2 addresses (`r2.cloudflarestorage.com`) that many of
     * Monochrome's playback grants return, and since 1.0.9 its own audio hosts under their new name
     * (`*.jukebox.work`). Preferred over the catalog's older 1.0.2, which still
     * uses the retired address.
     */
    val MONOCHROME: Spec = Spec(
        id = ProviderDefaults.MONOCHROME_ID,
        name = "Monochrome",
        version = "1.0.11",
        fileName = "com.music.spotui.plugin.monochrome.sxt",
        sha256 = "b8095749a4b6593a3b50d4fd27d56b34f83154d91cd707e3e4d9f16b99f9d59d",
        sizeBytes = 107_030L,
        brandColor = 0xFF9AA0A6L,
        tagline = "Lossless and hi-res FLAC streaming, downloads and lyrics",
        description = "Matches tracks in Monochrome's catalog by ISRC, or by title, version, artist and length, then " +
            "plays and saves the FLAC audio Monochrome serves. Monochrome asks each device to pass a short browser " +
            "check on monochrome.st before it serves audio. No account is needed: Spoti runs the check out of " +
            "sight when the extension asks for it, and shows it only if it needs an answer.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
        sites = listOf("monochrome.st", "jukebox.work", "r2.cloudflarestorage.com", "lrc.red", "lyrics-api.binimum.org"),
        minHostApi = 7,
    )

    /**
     * NetEase Cloud Music: finds each song in NetEase Cloud Music's catalogue through ncm.squid.wtf
     * and plays and saves it as lossless FLAC when NetEase offers one, otherwise as MP3 320 kbps.
     * Like JioSaavn, a build lists it only when the file is placed in `assets/extensions/`.
     */
    val NCM: Spec = Spec(
        id = ProviderDefaults.NCM_ID,
        name = "NetEase Cloud Music",
        version = "1.1.2",
        fileName = "com.music.spotui.plugin.ncm.sxt",
        sha256 = "11a56f4c65f04c93347bee565f89835cd20f7d445bf18959c6b3a2cc71074f20",
        sizeBytes = 62_415L,
        brandColor = 0xFFC20C0CL,
        tagline = "Lossless FLAC and MP3 320 kbps from NetEase Cloud Music",
        description = "Matches each song in NetEase Cloud Music's catalog through ncm.squid.wtf by title, " +
            "artist and length, then plays and saves the matching recording: lossless FLAC when NetEase offers " +
            "it, otherwise MP3 at 320 kbps (128 kbps at the Data saver tier). Songs without an exact match go " +
            "to the next source in the play order. No account is needed.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("ncm.squid.wtf", "music.126.net"),
        minHostApi = 7,
    )

    /**
     * Bundled extensions this build can offer. Each is listed only when its asset is present in the
     * APK, so the public framework build, which ships no content extension, lists none.
     */
    val ALL: List<Spec> = listOf(SPOTIFLAC, MONOCHROME, JIOSAAVN, NCM, WEBDAV, TIDAL, QOBUZ, ARCOD, CYAN, AK1RA, STASH)

    /** Returns the specs of all bundles that are present in this APK. */
    fun available(context: Context): List<Spec> = packaged(context).let { files -> ALL.filter { it.fileName in files } }

    /** Finds a bundled extension spec by [id] when its bundle is present in this APK. */
    fun findAvailable(context: Context, id: String): Spec? =
        ALL.firstOrNull { it.id == id }?.takeIf { it.fileName in packaged(context) }

    /** Converts [spec] into a Discover listing shown when the remote catalog does not list it yet. */
    fun toDiscoverListing(
        spec: Spec,
        inFlight: ExtensionPhase?,
        hostSupportsApi: Boolean,
    ): ExtensionListing = ExtensionListing(
        id = spec.id,
        name = spec.name,
        tagline = spec.tagline,
        description = spec.description,
        author = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
        iconUrl = null,
        brandColor = spec.brandColor,
        version = null,
        latestVersion = spec.version,
        sizeBytes = spec.sizeBytes,
        features = spec.features,
        sites = spec.sites,
        kind = ExtensionKind.Sandboxed,
        phase = inFlight ?: ExtensionPhase.NotInstalled(available = hostSupportsApi),
        enabled = false,
        account = ExtensionAccount.NotNeeded,
        statusText = null,
        hasSettings = false,
        publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
        publisherKind = ExtensionPublisherKind.Official,
        lossless = ProviderDefaults.returnsLossless(spec.id),
        setup = ExtensionSetups.known(spec.id),
    )

    /**
     * Writes the bundle of [spec] into a temporary file, checks that it was made from the file with
     * the pinned SHA-256 and its structure via [BundleVerifier.inspect], and returns both the temp
     * file and a [BundleVerificationResult.Valid] descriptor ready for `BundleRepository.installVerified`.
     */
    @Throws(IOException::class)
    fun stageAndVerify(
        context: Context,
        spec: Spec,
        compatibilityChecker: ApiCompatibilityChecker,
    ): Pair<File, BundleVerificationResult.Valid> {
        if (packaged(context)[spec.fileName] != spec.sha256) throw IOException("The app carries another ${spec.fileName}.")
        val tempFile = File(context.cacheDir, "bundled-${spec.id}-${UUID.randomUUID()}.sxt")
        try {
            unpack(context, spec.fileName, tempFile)
            val verifier = BundleVerifier(
                trustedSignerKeys = emptySet(),
                compatibilityChecker = compatibilityChecker,
            )
            when (val inspected = verifier.inspect(
                bundleFile = tempFile,
                expectedId = spec.id,
                expectedVersion = spec.version,
            )) {
                is BundleInspectionResult.Invalid -> {
                    tempFile.delete()
                    throw IOException(inspected.detail)
                }
                is BundleInspectionResult.Ready -> {
                    // The digest of the published file, which the catalog uses to revoke a bundle.
                    val valid = inspected.toValid(signerKey(spec)).copy(bundleSha256 = spec.sha256)
                    return tempFile to valid
                }
            }
        } catch (err: Throwable) {
            tempFile.delete()
            if (err is IOException) throw err
            throw IOException(err.message ?: "Failed to verify bundled extension.", err)
        }
    }

    /** What stands for the signer of a copy that the app carries: its pinned digest, another one for each version. */
    fun signerKey(spec: Spec): String = "bundled:${spec.sha256}"

    /** The file names of the bundles in this APK with their SHA-256; none in a build without extensions. */
    private fun packaged(context: Context): Map<String, String> = try {
        context.assets.open(BUNDLES).bufferedReader().useLines { lines ->
            lines.associate { it.substringBefore(' ') to it.substringAfter(' ') }
        }
    } catch (_: IOException) {
        emptyMap()
    }

    /** Writes the bundle [fileName] from the archive to [target]. */
    private fun unpack(context: Context, fileName: String, target: File) {
        ZipInputStream(XZInputStream(context.assets.open(ARCHIVE))).use { archive ->
            ZipOutputStream(target.outputStream()).use { bundle ->
                generateSequence { archive.nextEntry }.filter { it.name.startsWith("$fileName/") }.forEach { entry ->
                    bundle.putNextEntry(ZipEntry(entry.name.substringAfter('/')))
                    archive.copyTo(bundle)
                }
            }
        }
    }
}
