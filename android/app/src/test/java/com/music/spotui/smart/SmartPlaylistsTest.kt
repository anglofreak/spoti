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
package com.music.spotui.smart

import android.app.Application
import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.diag.DiagnosticLog
import com.music.spotui.stream.Backup
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** What is kept of smart playlists, and their part of a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPlaylistsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val file = File(context.filesDir, "smart-playlists.json")
    private val rules = ReadyMade.TOP_PLAYED.criteria()

    @Before
    @After
    fun clean() {
        file.delete()
    }

    private fun export() = Backup::class.java.getDeclaredMethod("export", Context::class.java)
        .apply { isAccessible = true }.invoke(null, context) as String

    private fun restore(text: String) {
        Backup::class.java.getDeclaredMethod("restore", Context::class.java, String::class.java).apply { isAccessible = true }.invoke(null, context, text)
    }

    @Test
    fun `the debug log says how many there are, not which`() {
        assertEquals("", DiagnosticLog.smartPlaylists(context))
        SmartPlaylists.create(context, "Private", rules)
        assertEquals(" | smart playlists: 1", DiagnosticLog.smartPlaylists(context))
    }

    @Test
    fun `without a smart playlist there is no file`() {
        assertFalse(SmartPlaylists.exist(context))
        assertTrue(SmartPlaylists.all(context).isEmpty())
        assertNull(SmartPlaylists.collect(context))
        assertNull(SmartPlaylists.delete(context, "smart-none"))
        SmartPlaylists.update(context, "smart-none") { it.copy(name = "x") }
        assertFalse(file.exists())
    }

    @Test
    fun `one is made, changed, deleted and put back`() {
        val before = SmartPlaylists.revision.value
        val made = SmartPlaylists.create(context, " Top Played ", rules, folder = "f1")!!
        assertTrue(SmartPlaylists.isSmart(made.id))
        assertEquals("Top Played", made.name)
        assertEquals(made, SmartPlaylists.find(context, made.id))
        assertEquals(rules, SmartPlaylists.find(context, made.id)?.criteria())
        assertTrue(SmartPlaylists.revision.value > before)

        assertEquals("nobody is signed in", "", HomeCache.accountOwner(context))
        SmartPlaylists.update(context, made.id) { it.copy(name = "Best", folder = "", shuffles = 2, cover = "c") }
        val changed = SmartPlaylists.find(context, made.id)!!
        assertEquals(made.copy(name = "Best", folder = "", shuffles = 2, cover = "c"), changed)

        assertEquals(changed, SmartPlaylists.delete(context, made.id))
        assertFalse("the last one takes the file with it", file.exists())
        SmartPlaylists.restore(context, changed)
        SmartPlaylists.restore(context, changed)
        assertEquals(listOf(changed), SmartPlaylists.all(context))
    }

    @Test
    fun `a ready-made one is made once and opened afterwards`() {
        val made = SmartPlaylists.findOrCreate(context, "Top Played", rules, folder = "f1")!!
        assertEquals("f1", made.folder)
        assertEquals(made, SmartPlaylists.findOrCreate(context, "Top Played", rules))
        // It stays the same one under another name and in the text that another app writes.
        SmartPlaylists.update(context, made.id) { it.copy(name = "Best", rules = JSONObject(it.rules).toString(2)) }
        assertEquals(made.id, SmartPlaylists.findOrCreate(context, "Top Played", rules)?.id)
        assertEquals("another ready-made one is another list", 1, SmartPlaylists.count(context))
        SmartPlaylists.findOrCreate(context, "New Gems", ReadyMade.NEW_GEMS.criteria())
        assertEquals(2, SmartPlaylists.count(context))

        SmartPlaylists.update(context, made.id) { it.copy(rules = CriteriaJson.write(rules.copy(limit = 10))) }
        val second = SmartPlaylists.findOrCreate(context, "Top Played", rules)!!
        assertFalse("its rules were changed", second.id == made.id)
        assertEquals(3, SmartPlaylists.count(context))
    }

    @Test
    fun `rules of one's own always make a new one`() {
        SmartPlaylists.create(context, "A", rules)
        SmartPlaylists.create(context, "A", rules)
        assertEquals(2, SmartPlaylists.count(context))
    }

    @Test
    fun `a change that changes nothing is not announced`() {
        val made = SmartPlaylists.create(context, "A", rules)!!
        val before = SmartPlaylists.revision.value
        SmartPlaylists.update(context, made.id) { it.copy() }
        assertEquals(before, SmartPlaylists.revision.value)
    }

    @Test
    fun `rules of a later version are kept and match nothing`() {
        val made = SmartPlaylists.create(context, "A", rules)!!
        SmartPlaylists.update(context, made.id) { it.copy(rules = """{"all":[{"sounds":{"title":"like"}}]}""") }
        val list = SmartPlaylists.find(context, made.id)!!
        assertNull(list.criteria())
        assertTrue("sounds" in list.rules)
    }

    @Test
    fun `a damaged file is set aside`() {
        file.writeText("{not json")
        assertTrue(SmartPlaylists.all(context).isEmpty())
        assertFalse(file.exists())
        File(file.path + ".damaged").let { assertTrue(it.delete()) }
        assertEquals(1, SmartPlaylists.create(context, "A", rules).let { SmartPlaylists.count(context) })
    }

    @Test
    fun `the backup brings them to another phone`() {
        val nested = CriteriaJson.read("""{"any":[{"is":{"loved":true}},{"all":[{"gt":{"playcount":3}},{"is":{"tag":"gym"}}]}],"sort":"-bpm","limitPercent":5}""")
        val made = SmartPlaylists.create(context, "Nested", nested, folder = "f")!!
        val backup = JSONObject(export())
        file.delete()
        val other = SmartPlaylists.create(context, "Here already", rules)!!
        restore(backup.toString())
        assertEquals(setOf(made, other), SmartPlaylists.all(context).toSet())
        assertEquals(nested, SmartPlaylists.find(context, made.id)?.criteria())
        // Restoring it a second time adds nothing.
        restore(backup.toString())
        assertEquals(2, SmartPlaylists.count(context))
    }

    @Test
    fun `a backup holds no picture, and one that is here stays while the rules are the same`() {
        val made = SmartPlaylists.create(context, "A", rules)!!
        SmartPlaylists.update(context, made.id) { it.copy(cover = "picture") }
        val saved = SmartPlaylists.collect(context)!!
        assertFalse(saved.toString(), "picture" in saved.toString())
        SmartPlaylists.update(context, made.id) { it.copy(name = "B") }
        SmartPlaylists.apply(context, saved)
        assertEquals("A" to "picture", SmartPlaylists.find(context, made.id)!!.let { it.name to it.cover })
        SmartPlaylists.update(context, made.id) { it.copy(rules = CriteriaJson.write(ReadyMade.NEW_GEMS.criteria())) }
        SmartPlaylists.apply(context, saved)
        assertEquals("the picture was that of other rules", "", SmartPlaylists.find(context, made.id)!!.cover)
    }

    /** The id becomes a part of a file name and of an address. */
    @Test
    fun `a backup brings no id that is a path`() {
        fun list(id: String) = """{"id":"$id","name":"A","rules":"{}","created":1}"""
        val ids = listOf("smart-../../files/x", "smart-a/b", "smart-a?b", "smart-", "37i9dQZF1DXcBWIGoYBM5M", "smart-3f2a9c01d4e5")
        SmartPlaylists.apply(context, JSONObject("""{"lists":[${ids.joinToString(transform = ::list)}, 7, {"id":"smart-noname"}]}"""))
        assertEquals(listOf("smart-3f2a9c01d4e5"), SmartPlaylists.all(context).map { it.id })
    }

    @Test
    fun `one that cannot be deleted is not reported as deleted`() {
        val made = SmartPlaylists.create(context, "A", rules)!!
        val other = SmartPlaylists.create(context, "B", rules)!!
        // A folder lies where the new file is written before it takes the place of the old one.
        val inTheWay = File(file.path + ".tmp").apply { mkdir() }
        try {
            assertNull(SmartPlaylists.delete(context, made.id))
        } finally {
            inTheWay.delete()
        }
        assertEquals(setOf(made, other), SmartPlaylists.all(context).toSet())
    }
}
