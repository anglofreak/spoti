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
package com.music.spotui.orpheon

import android.content.Context
import com.music.spotui.extensions.ExtensionRepository
import com.music.spotui.extensions.FoundExtension
import com.music.spotui.net.SharedHttp
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import org.json.JSONObject

/**
 * Downloads and installs an Orpheon extension from an address.
 *
 * The address may be a GitHub repository (`github.com/owner/repo`), which is how Orpheon's
 * "Install from an address" works: the newest release's `.zip` asset is used when there is one,
 * otherwise the release archive, otherwise the default branch's archive. A direct `.zip` address
 * is downloaded as it is.
 */
object OrpheonInstaller {

    /** Downloads and installs the package at [address]. Throws with a readable message on failure. */
    fun install(context: Context, address: String): OrpheonPackage {
        val target = File(context.cacheDir, "orpheon-install.zip")
        return try {
            download(address, target)
            OrpheonPackageStore(context).installZip(target, "address:${address.trim()}").getOrThrow()
        } finally {
            target.delete()
        }
    }

    /** Downloads the package at [address], which is a repository or a `.zip`, to [target]. */
    internal fun download(address: String, target: File) {
        val trimmed = address.trim()
        require(trimmed.isNotBlank()) { "Enter an address" }
        // The shared client follows redirects, including between http and https, by default.
        val client: OkHttpClient = SharedHttp.base
        val repository = ExtensionRepository.of(trimmed)
        if (repository != null) {
            val attached = if (repository.host == ExtensionRepository.Host.GITHUB) {
                runCatching { latestReleaseUrl(client, repository) }.getOrNull()
            } else {
                null
            }
            download(client, attached ?: repository.archive(null), target)
        } else {
            val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
            download(client, url, target)
        }
    }

    /**
     * Downloads the package of [extension] to [target] and returns the manifest in it: the file its
     * developer attached to the release, or else the files of the repository.
     */
    internal fun download(context: Context, extension: FoundExtension, target: File): OrpheonManifest {
        val client = SharedHttp.base
        val attached = extension.tag?.let(extension.repository::attached)
        if (attached == null || runCatching { download(client, attached, target) }.isFailure) {
            download(client, extension.repository.archive(extension.tag), target)
        }
        val manifest = OrpheonPackageStore(context).manifestOf(target)
        require(manifest.id == extension.manifest.id) { "The package is ${manifest.id}, not ${extension.manifest.id}" }
        return manifest
    }

    private fun latestReleaseUrl(client: OkHttpClient, repository: ExtensionRepository): String? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/${repository.path}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Spoti/${com.music.spotui.BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val json = JSONObject(response.body?.string().orEmpty())
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name")
                    if (!name.endsWith(".zip", true)) continue
                    val url = asset.optString("browser_download_url")
                    if (url.isNotBlank()) return url
                }
            }
            return json.optString("zipball_url").takeIf { it.isNotBlank() }
        }
    }

    private fun download(client: OkHttpClient, url: String, target: File) {
        val request = Request.Builder().url(url).header("User-Agent", "Spoti/${com.music.spotui.BuildConfig.VERSION_NAME}").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The address answered HTTP ${response.code}")
            val body = response.body ?: error("The address returned no file")
            target.outputStream().use { output ->
                val input = body.byteStream()
                val part = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(part)
                    if (count < 0) break
                    output.write(part, 0, count)
                    // Checked on the way, so a long answer does not fill the storage.
                    require(output.channel.position() <= 20L * 1024 * 1024) { "The package is larger than 20 MB" }
                }
            }
        }
    }
}
