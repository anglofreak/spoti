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

package com.music.spotui.stream

import android.app.Application
import android.content.Context
import com.music.spotui.data.preferences.getDownloadedEntries
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The tags of saved songs are read once, and not again at every start of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedTagsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val song = File(context.filesDir, "downloads/song.flac")

    /** What the process holds is gone, as after a restart. */
    @Before
    fun restart() {
        field("tagsLoaded").set(null, false)
        (field("TAG_CACHE").get(null) as ConcurrentHashMap<*, *>).clear()
    }

    private fun field(name: String) = DownloadRecognition::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun write(title: String, modified: Long) {
        fun text(value: String) = value.toByteArray().let { ByteBuffer.allocate(4 + it.size).order(ByteOrder.LITTLE_ENDIAN).putInt(it.size).put(it).array() }
        val comments = text("test") + byteArrayOf(1, 0, 0, 0) + text("TITLE=$title")
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        out.write(byteArrayOf(0x84.toByte(), 0, 0, comments.size.toByte()))
        out.write(comments)
        song.parentFile!!.mkdirs()
        song.writeBytes(out.toByteArray())
        song.setLastModified(modified)
    }

    private fun title() = DownloadRecognition.refresh(context).single().title

    @Test
    fun aStartReadsOnlyWhatChanged() {
        write("First", 1_000_000)
        assertEquals("First", title())
        restart()
        // The file looks untouched, so it is not opened.
        write("Other", 1_000_000)
        assertEquals("First", title())
        write("Other", 2_000_000)
        assertEquals("Other", title())
        restart()
        File(context.filesDir, "download-tags").writeBytes(byteArrayOf(0, 0, 0, 1, 0))
        assertEquals("Other", title())
    }

    @Test
    fun theDownloadListIsThereWithoutAScan() {
        write("Found", 1_000_000)
        assertTrue(getDownloadedEntries(context, recognized = false).isEmpty())
        DownloadRecognition.refresh(context)
        assertEquals(listOf("Found"), getDownloadedEntries(context).map { it.first.title })
    }
}
