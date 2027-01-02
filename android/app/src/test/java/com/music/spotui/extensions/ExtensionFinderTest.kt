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

import android.app.Application
import com.music.spotui.orpheon.OrpheonManifest
import com.music.spotui.orpheon.OrpheonPackage
import com.music.spotui.orpheon.OrpheonPackageStore
import com.music.spotui.ui.extensions.storeListings
import com.music.spotui.ui.extensions.toDiscover
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Extensions of other developers: how they are found, kept and followed to newer versions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionFinderTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val packages = OrpheonPackageStore(app)
    private val kept = File(app.cacheDir, "found-${System.nanoTime()}.json")
    private val today = LocalDate.now().toString()
    private val web = ConcurrentHashMap<String, String>()
    private var nowMs = 1_000_000_000L

    @After
    fun tearDown() = packages.remove(ID)

    private fun finder() = ExtensionFinder(
        kept, { nowMs },
        read = { address -> web[address].also { if (it == DOWN) throw IOException("down") } },
        redirect = { address -> web["to:$address"] },
    )

    @Test
    fun `the three hosts are searched and a release is preferred to the present files`() = runBlocking {
        web[GITHUB] = """{"items":[${repo("one/a", 1, 5)},${repo("two/none", 2, 9)},${repo("three/copy", 3, 1)}]}"""
        web[GITLAB] = """[{"path_with_namespace":"group/sub/b","id":4,"namespace":{"id":40},"last_activity_at":"$today","star_count":2}]"""
        web[CODEBERG] = DOWN
        web["to:https://github.com/one/a/releases/latest"] = "https://github.com/one/a/releases/tag/v1.2"
        web["https://raw.githubusercontent.com/one/a/v1.2/manifest.json"] = manifest(2, "1.2.0")
        web["https://raw.githubusercontent.com/three/copy/HEAD/manifest.json"] = manifest(9, "9.0.0")
        web["https://gitlab.com/group/sub/b/-/raw/HEAD/manifest.json"] = manifest(1, "1.0.0", id = "org.example.b")

        val finder = finder()
        finder.refresh(emptyList(), everything = true)

        // One without a manifest is left out, and so is a copy under the same id with fewer stars.
        assertEquals(listOf("orpheon.$ID", "orpheon.org.example.b"), finder.found.map { it.id })
        val first = finder.found.first()
        assertEquals("v1.2", first.tag)
        assertEquals("address:https://github.com/one/a 1/10", first.origin.source)
        assertEquals("https://codeload.github.com/one/a/zip/refs/tags/v1.2", first.repository.archive(first.tag))

        // Kept for the next start; a host that is down leaves its extensions as they were.
        web[GITLAB] = DOWN
        nowMs += 7 * 3_600_000L
        val next = finder()
        next.load()
        assertEquals(2, next.found.size)
        next.refresh(emptyList(), everything = true)
        assertEquals(2, next.found.size)

        web[BLOCKED] = """{"blocked":[{"id":"$ID"},{"id":"org.example.b","sha256":["ab"]}],"flagged":[]}"""
        nowMs += 7 * 3_600_000L
        next.refresh(emptyList(), everything = true)
        assertEquals(listOf("orpheon.org.example.b"), next.found.map { it.id })
    }

    @Test
    fun `an installed extension is followed in its own repository only`() = runBlocking {
        val installed = install("address:https://github.com/one/a")
        web["https://api.github.com/repos/one/a"] = repo("one/a", 1, 5)
        web["https://raw.githubusercontent.com/one/a/HEAD/manifest.json"] = manifest(1, "1.0.0")
        val finder = finder()

        finder.refresh(listOf(installed), everything = false)
        assertNull("nothing newer yet", finder.updateFor(installed))
        assertEquals("the numbers are noted", "1/10", PackageOrigin.of(installed)?.ids)

        web["https://raw.githubusercontent.com/one/a/HEAD/manifest.json"] = manifest(2, "1.1.0")
        finder.refresh(listOf(installed), everything = false)
        assertEquals("1.1.0", finder.updateFor(installed)?.manifest?.version)

        // The same address, but the repository of somebody else.
        web["https://api.github.com/repos/one/a"] = repo("one/a", 77, 5)
        finder.refresh(listOf(installed), everything = false)
        assertNull(finder.updateFor(installed))

        // The repository has a new name.
        web["https://api.github.com/repos/one/a"] = repo("one/renamed", 1, 5)
        web["https://raw.githubusercontent.com/one/renamed/HEAD/manifest.json"] = manifest(3, "1.2.0")
        finder.refresh(listOf(installed), everything = false)
        assertEquals("1.2.0", finder.updateFor(installed)?.manifest?.version)

        assertNull("one from the catalog is not followed here", finder.updateFor(install("catalog:orpheon.$ID")))
    }

    @Test
    fun `the downloads of a repository are asked for once a day`() = runBlocking {
        web[GITHUB] = """{"items":[${repo("one/a", 1, 5)}]}"""
        web[GITLAB] = "[]"
        web[CODEBERG] = """{"data":[]}"""
        web["https://raw.githubusercontent.com/one/a/HEAD/manifest.json"] = manifest(1, "1.0.0")
        val finder = finder()
        finder.refresh(emptyList(), everything = true)
        val repository = ExtensionRepository.namedIn("Orpheon extension (https://github.com/One/a, GPL-3.0)")!!
        assertEquals(5, finder.stars()[repository.page.lowercase()])

        val asked = "https://api.github.com/repos/One/a/releases?per_page=100"
        fun releases(count: Int) = """[{"assets":[{"name":"extension.zip","download_count":$count},{"name":"notes.txt","download_count":90}]},""" +
            """{"assets":[{"name":"a.sxt","download_count":3}]},{}]"""
        web[asked] = DOWN
        assertNull("nothing is known yet", finder.downloads(repository))
        web[asked] = releases(4)
        assertEquals(7L, finder.downloads(repository))
        web[asked] = releases(10)
        assertEquals("not asked again so soon", 7L, finder.downloads(repository))
        assertEquals("kept for the next start", 7L, finder().run { load(); downloads(repository) })
        nowMs += 25 * 3_600_000L
        assertEquals(13L, finder.downloads(repository))
        assertNull("one that offers no extension", finder.downloads(ExtensionRepository.of("github.com/other/app")!!))
        assertNull(ExtensionRepository.namedIn("Your own WebDAV server"))
    }

    @Test
    fun `a version that wants more is recognized`() {
        val now = OrpheonManifest.parse(manifest(1, "1.0.0"))!!
        assertFalse(OrpheonManifest.parse(manifest(2, "1.1.0"))!!.asksMoreThan(now))
        assertTrue(OrpheonManifest.parse(manifest(2, "1.1.0", hosts = "\"a.example\",\"b.example\""))!!.asksMoreThan(now))
        assertTrue(OrpheonManifest.parse(manifest(2, "1.1.0", more = ",{\"name\":\"library.read\"}"))!!.asksMoreThan(now))
    }

    @Test
    fun `addresses of repositories`() {
        fun page(address: String) = ExtensionRepository.of(address)?.page
        assertEquals("https://github.com/o/r", page("github.com/o/r.git"))
        assertEquals("https://github.com/o/r", page("https://www.github.com/o/r/tree/main?x=1"))
        assertEquals("https://gitlab.com/a/b/c", page("https://gitlab.com/a/b/c/-/tree/main"))
        assertEquals("https://codeberg.org/o/r", page("https://codeberg.org/o/r 12/3"))
        assertNull(page("https://github.com/o/r/releases/download/v1/x.zip"))
        assertNull(page("https://github.com/o/.."))
        assertNull(page("https://example.com/github.com/o/r"))
    }

    @Test
    fun `Discover shows what is not installed`() {
        val base = PREVIEW_CATALOG.first()
        val state = ExtensionsState(
            installed = listOf(base.copy(id = "own", phase = ExtensionPhase.Installed), base.copy(id = "new", phase = ExtensionPhase.Installed)),
            discover = listOf("free", "own", "new").map { id ->
                base.copy(id = id, phase = if (id == "free") ExtensionPhase.NotInstalled(true) else ExtensionPhase.Installed)
            },
            found = listOf(base.copy(id = "other", phase = ExtensionPhase.NotInstalled(true))),
        )
        assertEquals(listOf("free", "new", "other"), toDiscover(storeListings(state), tapped = setOf("new")).map { it.id })
    }

    private fun repo(path: String, id: Int, stars: Int) =
        """{"full_name":"$path","id":$id,"owner":{"id":${id * 10}},"pushed_at":"${today}T10:00:00Z","stargazers_count":$stars}"""

    private fun manifest(code: Int, version: String, id: String = ID, hosts: String = "\"a.example\"", more: String = "") =
        """{"id":"$id","name":"Sample","version":"$version","versionCode":$code,"main":"main.js","actions":[{"name":"network","hosts":[$hosts]}$more]}"""

    private fun install(source: String): OrpheonPackage {
        val zip = File(app.cacheDir, "found-test.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, text) in listOf("manifest.json" to manifest(1, "1.0.0"), "main.js" to "//")) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return packages.installZip(zip, source).getOrThrow()
    }

    private companion object {
        const val ID = "org.example.a"
        const val DOWN = "down"
        const val GITHUB = "https://api.github.com/search/repositories?q=topic:myspoti-extension+fork:true+archived:false&sort=updated&order=desc&per_page=100"
        const val GITLAB = "https://gitlab.com/api/v4/projects?topic=myspoti-extension&visibility=public&archived=false&order_by=last_activity_at&sort=desc&per_page=100"
        const val CODEBERG = "https://codeberg.org/api/v1/repos/search?q=myspoti-extension&topic=true&archived=false&sort=updated&order=desc&limit=50"
        const val BLOCKED = "https://raw.githubusercontent.com/kota-zo/myspoti-extensions/main/blocked.json"
    }
}
