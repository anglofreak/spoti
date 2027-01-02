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

import com.music.spotui.orpheon.OrpheonPackage
import java.io.File

/**
 * A public repository that an extension is developed in: [path] is `owner/name`, and on GitLab it can
 * have groups in front. A `ref` is a release's tag as it stands in the host's addresses, or null for
 * the files as they are now.
 */
internal data class ExtensionRepository(val host: Host, val path: String) {

    enum class Host(val domain: String) { GITHUB("github.com"), GITLAB("gitlab.com"), CODEBERG("codeberg.org") }

    val page: String get() = "https://${host.domain}/$path"

    val owner: String get() = path.substringBefore('/')

    /** The file [name] at [ref]. */
    fun file(ref: String?, name: String): String = when (host) {
        Host.GITHUB -> "https://raw.githubusercontent.com/$path/${ref ?: NOW}/$name"
        Host.GITLAB -> "$page/-/raw/${ref ?: NOW}/$name"
        Host.CODEBERG -> "$page/raw/${ref ?: NOW}/$name"
    }

    /** All files at [ref] as a `.zip`. */
    fun archive(ref: String?): String = when (host) {
        Host.GITHUB -> "https://codeload.github.com/$path/zip/" + (ref?.let { "refs/tags/$it" } ?: NOW)
        Host.GITLAB -> "$page/-/archive/${ref ?: NOW}/${path.substringAfterLast('/')}.zip"
        Host.CODEBERG -> "$page/archive/${ref ?: NOW}.zip"
    }

    /** The package that an author can attach to the release [tag]; GitLab's releases have no such address. */
    fun attached(tag: String): String? =
        if (host == Host.GITLAB) null else "$page/releases/download/$tag/extension.zip"

    /** Leads on to the page of the newest release. */
    val newestRelease: String
        get() = if (host == Host.GITLAB) "$page/-/releases/permalink/latest" else "$page/releases/latest"

    companion object {
        /** What the hosts call the newest state of the default branch. */
        private const val NOW = "HEAD"

        private val ADDRESS = Regex("^(?:https?://)?(?:www\\.)?([a-z.]+)/([^?#\\s]+)", RegexOption.IGNORE_CASE)
        private val PART = Regex("^[A-Za-z0-9_.-]{1,100}$")

        /** The repository that [address] lies in, or null for any other address, also for that of one `.zip`. */
        fun of(address: String): ExtensionRepository? {
            val (domain, rest) = ADDRESS.find(address.trim())?.destructured ?: return null
            val host = Host.entries.firstOrNull { it.domain == domain.lowercase() } ?: return null
            if (rest.endsWith(".zip", ignoreCase = true)) return null
            return at(host, if (host == Host.GITLAB) rest.substringBefore("/-/") else rest.split('/').take(2).joinToString("/"))
        }

        /** The repository whose address stands in [text], which can be a whole sentence, or null. */
        fun namedIn(text: String?): ExtensionRepository? = addressIn(text)?.let(::of)

        /** The repository at [path] of [host], or null when there can be none. */
        fun at(host: Host, path: String): ExtensionRepository? {
            val parts = path.trim('/').removeSuffix(".git").split('/')
            if (parts.size < 2 || parts.any { !PART.matches(it) || it == "." || it == ".." }) return null
            return ExtensionRepository(host, parts.joinToString("/"))
        }

        /** The tag in [address], that of a release's page, or null. */
        fun tagIn(address: String): String? =
            listOf("/releases/tag/", "/-/releases/").firstOrNull { it in address }
                ?.let { address.substringAfter(it).substringBefore('?').substringBefore('#') }
                ?.takeIf { it.isNotBlank() && !it.startsWith("permalink") }
    }
}

private val ADDRESS_IN_TEXT = Regex("https://[^\\s,()]+")

/** The first web address in [text], or null. */
internal fun addressIn(text: String?): String? = ADDRESS_IN_TEXT.find(text.orEmpty())?.value

/**
 * Where an installed package came from. [ids] are the numbers the host gave the repository and its
 * owner; they stay when either is renamed, and another repository under the old name has others.
 */
internal data class PackageOrigin(val repository: ExtensionRepository, val ids: String?) {

    /** How the origin is kept with the package. Everything that reads it as an address stops at the space. */
    val source: String get() = "address:" + listOfNotNull(repository.page, ids).joinToString(" ")

    fun noteFor(pkg: OrpheonPackage) = file(pkg).writeText(source)

    companion object {
        /** The origin of [pkg], or null when it did not come from a repository. */
        fun of(pkg: OrpheonPackage): PackageOrigin? {
            val source = runCatching { file(pkg).readText().trim() }.getOrDefault("")
            if (!source.startsWith("address:")) return null
            val address = source.removePrefix("address:")
            val repository = ExtensionRepository.of(address) ?: return null
            return PackageOrigin(repository, address.substringAfter(' ', "").ifBlank { null })
        }

        private fun file(pkg: OrpheonPackage) = File(pkg.directory, "source.txt")
    }
}
