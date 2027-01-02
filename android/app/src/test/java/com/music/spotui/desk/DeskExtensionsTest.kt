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
package com.music.spotui.desk

import android.app.Application
import com.music.spotui.orpheon.OrpheonAuthHost
import com.music.spotui.orpheon.OrpheonEngine
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a linked computer gets of an Orpheon package, so that it can run it by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeskExtensionsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var host: PluginHost? = null

    @After
    fun tearDown() {
        OrpheonRuntime.remove(ID)
        OrpheonRuntime.resetForTest()
        host?.close()
    }

    @Test
    fun aPackageGoesWithItsSettingsAndWhatItStored() {
        val folder = File(app.filesDir, "orpheon/$ID").apply { mkdirs() }
        File(folder, "main.js").writeText(CODE)
        File(folder, "manifest.json").writeText(MANIFEST)
        OrpheonEngine.storageFile(app, ID).run { parentFile!!.mkdirs(); writeText("""{"session":{"token":"x"}}""") }
        host = PluginHost(app).also { OrpheonRuntime.initialize(app, it) }

        val copy = DeskExtensions.copy(app, "orpheon.$ID")
        assertEquals(CODE, copy.getString("code"))
        assertEquals(ID, JSONObject(copy.getString("manifest")).getString("id"))
        assertEquals("", copy.getString("icon"))
        val settings = copy.getJSONObject("settings")
        assertEquals(true, settings.getBoolean("fast"))
        assertEquals("CD", settings.getString("quality"))
        assertTrue("a button has no value", !settings.has("again"))
        assertEquals("x", copy.getJSONObject("storage").getJSONObject("session").getString("token"))
    }

    @Test
    fun whatIsNotAPackageStaysOnThePhone() {
        host = PluginHost(app).also { OrpheonRuntime.initialize(app, it) }
        assertThrows(IllegalArgumentException::class.java) { DeskExtensions.copy(app, "com.music.spotui.plugin.example") }
    }

    @Test
    fun onlySecurePagesWithACallbackOfTheirOwnAreOpened() {
        assertNull(OrpheonAuthHost.refusal("https://example.com/check", "example://done"))
        assertNull(OrpheonAuthHost.refusal("https://example.com/check", "https://example.com/done"))
        assertNotNull(OrpheonAuthHost.refusal("http://example.com/check", "example://done"))
        assertNotNull(OrpheonAuthHost.refusal("https://example.com/check", "javascript:done"))
        assertNotNull(OrpheonAuthHost.refusal("", "example://done"))
        assertNotNull(OrpheonAuthHost.refusal("https://example.com/check", ""))
    }

    private companion object {
        const val ID = "test.copied"
        const val CODE = "myspoti.provide('audio-source', function () { return null; });"
        const val MANIFEST = """{"id":"$ID","name":"Copied","version":"1.0.0","main":"main.js","actions":[{"name":"audio.source"}],
            "settings":[{"key":"fast","type":"toggle","label":"Fast","default":true},{"key":"quality","type":"choice","label":"Quality","default":"CD","options":["CD"]},{"key":"again","type":"button","label":"Again"}]}"""
    }
}
