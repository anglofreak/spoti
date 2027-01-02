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

import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.net.SharedHttp
import com.music.spotui.orpheon.OrpheonManifest
import com.music.spotui.orpheon.OrpheonPackage
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.extensions.ExtensionRepository.Host
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** An extension that its developer offers in a public repository, as it is at the release [tag] or, without one, now. */
internal class FoundExtension(
    val origin: PackageOrigin,
    val tag: String?,
    val updatedAt: String,
    val stars: Int,
    val manifestText: String,
    val manifest: OrpheonManifest,
) {
    val id: String get() = OrpheonRuntime.PROVIDER_PREFIX + manifest.id
    val repository: ExtensionRepository get() = origin.repository
    val iconUrl: String get() = repository.file(tag, manifest.icon ?: "icon.png")
    val bannerUrl: String? get() = manifest.banner?.let { repository.file(tag, it) }
}

/** Whether this version wants to do more, or to reach more addresses, than [earlier] was installed with. */
internal fun OrpheonManifest.asksMoreThan(earlier: OrpheonManifest): Boolean =
    actions.any { !earlier.hasAction(it.name) } || !earlier.networkHosts.containsAll(networkHosts)

/**
 * The extensions of other developers. Every public repository on GitHub, GitLab and Codeberg with the
 * topic `myspoti-extension` is offered, as in the stores of Orpheon, Myspoti and Revera, so a developer
 * needs to announce an extension nowhere else. The same data tells whether an installed one has a newer
 * version in the repository it came from.
 *
 * Each host is searched with one request; the manifests are read from the files of the repositories.
 * What was found is kept in [kept] and searched again after six hours at the earliest. A host that does
 * not answer leaves its extensions as they were.
 */
internal class ExtensionFinder(
    private val kept: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    /** The text at an address, or null when nothing is there. */
    private val read: (address: String) -> String? = ::readText,
    /** Where an address leads on to, or null. */
    private val redirect: (address: String) -> String? = ::redirectOf,
) {
    /** What was found, the extensions with most stars first. Copies can have the same id. */
    @Volatile
    private var all: List<FoundExtension> = emptyList()

    /** What the store offers: each id once, from the repository with most stars. */
    val found: List<FoundExtension> get() = all.distinctBy { it.id }

    /** The ids that the list kept for all these stores takes out. */
    private var blocked: Set<String> = emptySet()
    private var searchedAtMs = 0L

    /** By the page of a repository: how often its packages were downloaded, and when that was read. */
    private val downloads = ConcurrentHashMap<String, Pair<Long, Long>>()
    private var loaded = false
    private val mutex = Mutex()

    /** Reads what an earlier search found. */
    suspend fun load() = mutex.withLock { withContext(Dispatchers.IO) { loadKept() } }

    /**
     * Reads the repositories of the packages in [installed] again, or searches for all extensions with
     * [everything], unless that was done a short time ago.
     */
    suspend fun refresh(installed: List<OrpheonPackage>, everything: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            loadKept()
            if (everything && abs(clockMs() - searchedAtMs) < SEARCH_AGAIN_MS) return@withContext
            val origins = installed.mapNotNull(PackageOrigin::of)
            if (!everything && origins.isEmpty()) return@withContext
            val before = all
            val candidates = LinkedHashMap<ExtensionRepository, Candidate>()
            if (everything) {
                val answers = coroutineScope { Host.entries.map { host -> async { host to attempt { search(host) } } }.awaitAll() }
                for ((host, answer) in answers) {
                    val ofHost = answer ?: before.filter { it.repository.host == host }.map { it.candidate() }
                    ofHost.forEach { candidates[it.origin.repository] = it }
                }
                if (answers.any { it.second != null }) searchedAtMs = clockMs()
                attempt { readBlocked() }?.let { blocked = it }
            } else {
                before.forEach { candidates[it.repository] = it.candidate() }
            }
            // An installed extension is also followed when its repository does not have the topic.
            val own = origins.map { it.repository }.filter { !everything || it !in candidates }
            val identified = coroutineScope { own.map { async(few) { attempt { identify(it) } } }.awaitAll() }.filterNotNull()
            identified.forEach { candidates[it.origin.repository] = it }
            before.filter { it.repository in own }.forEach { candidates.putIfAbsent(it.repository, it.candidate()) }
            val oldest = LocalDate.now().minusMonths(MONTHS_KEPT).toString()
            all = coroutineScope {
                candidates.values.filter { it.updatedAt >= oldest }.map { candidate ->
                    async(few) {
                        val known = before.firstOrNull { it.origin == candidate.origin }
                        if (!everything && candidate !in identified && known != null) {
                            known
                        } else {
                            runCatching { describe(candidate) }.getOrElse { if (it is CancellationException) throw it else known }
                        }
                    }
                }.awaitAll()
            }.filterNotNull()
                .filter { it.manifest.id !in blocked }
                .sortedWith(compareByDescending<FoundExtension> { it.stars }.thenByDescending { it.updatedAt })
            keep()
            // The address that a listener typed does not hold the numbers yet.
            for (pkg in installed) {
                val origin = PackageOrigin.of(pkg)?.takeIf { it.ids == null } ?: continue
                all.firstOrNull { it.repository == origin.repository && it.manifest.id == pkg.manifest.id }?.origin?.noteFor(pkg)
            }
            Log.i(TAG, "${all.size} extensions in ${candidates.size} repositories")
        }
    }

    /**
     * The newer version of [pkg] in the repository it was installed from, or null. A repository that has
     * passed to another owner, or a new one under the old name, counts as a different one.
     */
    fun updateFor(pkg: OrpheonPackage): FoundExtension? {
        val newer = all.filter { it.manifest.id == pkg.manifest.id && it.manifest.versionCode > pkg.manifest.versionCode }
        if (newer.isEmpty()) return null
        val origin = PackageOrigin.of(pkg) ?: return null
        return newer.firstOrNull { if (origin.ids != null) it.origin.ids == origin.ids else it.repository == origin.repository }
    }

    /** The stars of the repositories, by the address of their page in small letters. */
    fun stars(): Map<String, Int> = all.associate { it.repository.page.lowercase() to it.stars }

    /**
     * How often the packages in the releases of [repository] were downloaded, or null when that is not
     * known. Only GitHub counts it, and answers few such questions an hour, so it is asked for the one
     * extension that the listener looks at, once a day.
     */
    suspend fun downloads(repository: ExtensionRepository): Long? = withContext(Dispatchers.IO) {
        val page = repository.page
        if (repository.host != Host.GITHUB || all.none { it.repository.page.equals(page, ignoreCase = true) }) return@withContext null
        val known = downloads[page]
        if (known != null && abs(clockMs() - known.second) < DOWNLOADS_AGAIN_MS) return@withContext known.first
        val now = attempt { read("https://api.github.com/repos/${repository.path}/releases?per_page=100")?.let(::downloadsIn) }
            ?: return@withContext known?.first
        downloads[page] = now to clockMs()
        mutex.withLock { keep() }
        now
    }

    /** A repository as its host describes it. */
    private class Candidate(val origin: PackageOrigin, val updatedAt: String, val stars: Int)

    private fun FoundExtension.candidate() = Candidate(origin, updatedAt, stars)

    private fun search(host: Host): List<Candidate> {
        val text = read(searchAddress(host)) ?: throw IOException("Nothing at ${host.domain}")
        val list = when (host) {
            Host.GITHUB -> JSONObject(text).getJSONArray("items")
            Host.GITLAB -> JSONArray(text)
            Host.CODEBERG -> JSONObject(text).getJSONArray("data")
        }
        return list.objects().mapNotNull { candidate(host, it) }
    }

    private fun identify(repository: ExtensionRepository): Candidate? {
        val address = when (repository.host) {
            Host.GITHUB -> "https://api.github.com/repos/${repository.path}"
            Host.GITLAB -> "https://gitlab.com/api/v4/projects/" + URLEncoder.encode(repository.path, "UTF-8")
            Host.CODEBERG -> "https://codeberg.org/api/v1/repos/${repository.path}"
        }
        return read(address)?.let { candidate(repository.host, JSONObject(it)) }
    }

    private fun candidate(host: Host, json: JSONObject): Candidate? {
        val gitLab = host == Host.GITLAB
        val repository = ExtensionRepository.at(host, json.optString(if (gitLab) "path_with_namespace" else "full_name")) ?: return null
        val ids = json.optLong("id").toString() + "/" + (json.optJSONObject(if (gitLab) "namespace" else "owner")?.optLong("id") ?: 0L)
        val updatedAt = listOf("pushed_at", "last_activity_at", "updated_at").firstNotNullOfOrNull { key -> json.optString(key).ifBlank { null } }
        val stars = listOf("stargazers_count", "star_count", "stars_count").maxOf(json::optInt)
        return Candidate(PackageOrigin(repository, ids), updatedAt.orEmpty(), stars)
    }

    /** The extension in the repository of [candidate], or null when it holds none. */
    private fun describe(candidate: Candidate): FoundExtension? {
        val repository = candidate.origin.repository
        val tag = redirect(repository.newestRelease)?.let(ExtensionRepository::tagIn)
        return found(candidate, tag, read(repository.file(tag, "manifest.json")) ?: return null)
    }

    private fun found(candidate: Candidate, tag: String?, manifestText: String): FoundExtension? =
        OrpheonManifest.parse(manifestText)
            ?.let { FoundExtension(candidate.origin, tag, candidate.updatedAt, candidate.stars, manifestText, it) }

    private fun readBlocked(): Set<String> {
        val json = JSONObject(read(BLOCKED_ADDRESS) ?: return emptySet())
        // An entry with checksums concerns single versions only.
        val all = json.optJSONArray("blocked").objects().filter { (it.optJSONArray("sha256")?.length() ?: 0) == 0 } +
            json.optJSONArray("flagged").objects()
        return all.mapTo(HashSet()) { it.optString("id") }
    }

    private fun loadKept() {
        if (loaded) return
        loaded = true
        runCatching {
            val json = JSONObject(kept.takeIf { it.isFile }?.readText() ?: return)
            searchedAtMs = json.optLong("at")
            blocked = json.optJSONArray("blocked").let { list -> (0 until (list?.length() ?: 0)).mapTo(HashSet()) { list!!.getString(it) } }
            json.optJSONArray("downloads").objects().forEach { downloads[it.getString("page")] = it.getLong("count") to it.getLong("at") }
            all = json.optJSONArray("found").objects().mapNotNull { item ->
                val repository = ExtensionRepository.of(item.getString("page")) ?: return@mapNotNull null
                val candidate = Candidate(PackageOrigin(repository, item.getString("ids")), item.getString("updated"), item.optInt("stars"))
                found(candidate, item.optString("tag").ifEmpty { null }, item.getString("manifest"))
            }
        }.onFailure { Log.w(TAG, "The kept search result is not readable: ${it.message}") }
    }

    private fun keep() {
        val items = all.map {
            JSONObject().put("page", it.repository.page).put("ids", it.origin.ids).put("tag", it.tag.orEmpty())
                .put("updated", it.updatedAt).put("stars", it.stars).put("manifest", it.manifestText)
        }
        val counts = downloads.map { (page, read) -> JSONObject().put("page", page).put("count", read.first).put("at", read.second) }
        val json = JSONObject().put("at", searchedAtMs).put("blocked", JSONArray(blocked)).put("found", JSONArray(items))
            .put("downloads", JSONArray(counts))
        runCatching { kept.writeText(json.toString()) }.onFailure { Log.w(TAG, "Could not keep the search result: ${it.message}") }
    }

    private companion object {
        const val TAG = "ExtensionFinder"
        const val TOPIC = "myspoti-extension"
        const val SEARCH_AGAIN_MS = 6L * 60L * 60L * 1_000L
        const val DOWNLOADS_AGAIN_MS = 24L * 60L * 60L * 1_000L

        /** Extensions that nobody has worked on for so long are left out, as in the other stores. */
        const val MONTHS_KEPT = 18L

        /** The list of extensions that the maintainers of the topic have taken out. */
        const val BLOCKED_ADDRESS = "https://raw.githubusercontent.com/kota-zo/myspoti-extensions/main/blocked.json"

        const val LONGEST_TEXT = 2L * 1024 * 1024

        /** The requests that run beside each other. */
        val few = Dispatchers.IO.limitedParallelism(8)

        fun searchAddress(host: Host): String = when (host) {
            Host.GITHUB -> "https://api.github.com/search/repositories?q=topic:$TOPIC+fork:true+archived:false&sort=updated&order=desc&per_page=100"
            Host.GITLAB -> "https://gitlab.com/api/v4/projects?topic=$TOPIC&visibility=public&archived=false&order_by=last_activity_at&sort=desc&per_page=100"
            Host.CODEBERG -> "https://codeberg.org/api/v1/repos/search?q=$TOPIC&topic=true&archived=false&sort=updated&order=desc&limit=50"
        }

        /** The downloads of all packages in [releases], without those of other files. */
        fun downloadsIn(releases: String): Long = JSONArray(releases).objects()
            .flatMap { it.optJSONArray("assets").objects() }
            .filter { asset -> asset.optString("name").let { it.endsWith(".zip") || it.endsWith(".sxt") } }
            .sumOf { it.optLong("download_count") }

        fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }

        inline fun <T> attempt(work: () -> T): T? = runCatching(work).getOrElse {
            if (it is CancellationException) throw it
            Log.w(TAG, "$it")
            null
        }

        fun request(address: String) = Request.Builder().url(address).header("User-Agent", "Spoti/${BuildConfig.VERSION_NAME}").build()

        fun readText(address: String): String? = SharedHttp.base.newCall(request(address)).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw IOException("$address answered HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(LONGEST_TEXT)) throw IOException("$address is too long")
            source.readUtf8()
        }

        fun redirectOf(address: String): String? =
            SharedHttp.base.newBuilder().followRedirects(false).build().newCall(request(address)).execute().use { it.header("Location") }
    }
}
