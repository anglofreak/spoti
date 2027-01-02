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

import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.data.preferences.setLibraryCustomOrder
import com.music.spotui.data.preferences.setLibrarySortOrder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskOrderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val playlist = "37i9dQZF1DXcBWIGoYBM5M"
    private val album = "4aawyAB9vmqN3uQ7FjRGTy"
    private val artist = "0TnOYISbd1XYRBk9myaseg"

    @Before
    fun start() {
        HomeCache.library = listOf(
            LibraryEntry(playlist, "Playlist", "", "", true),
            LibraryEntry(album, "Album", "", "", false),
        )
    }

    @After
    fun end() {
        HomeCache.library = null
    }

    private fun told(vararg addresses: String, at: Long) = JSONObject().put("order", JSONArray(addresses.toList())).put("at", at)

    private fun order() = DeskOrder.answer(context).getJSONArray("order").let { list -> List(list.length()) { list.getString(it) } }

    @Test
    fun rowsAreSentAsAddresses() {
        setLibraryCustomOrder(context, listOf("entry:liked-songs", "entry:$album", "folder:ab12", "entry:$playlist", "artist:$artist", "entry:spotishit-dj", "entry:downloaded-offline", "entry:google-drive"))
        assertEquals(
            listOf(
                "spotify:collection:tracks", "spotify:album:$album", "spotify:folder:ab12", "spotify:playlist:$playlist",
                "spotify:artist:$artist", "spotishit:dj", "spotishit:downloaded", "spotishit:drive",
            ),
            order(),
        )
    }

    @Test
    fun whatIsUnknownHereKeepsItsPlaceAndGoesBackUnchanged() {
        val sent = arrayOf("spotify:show:5CfCWKI5pZ28U0uOzXkDHe", "spotify:album:1111111111111111111111", "spotishit:dj", "spotify:playlist:$playlist", "spotify:user:me:collection:your-episodes")
        assertTrue(DeskOrder.take(context, told(*sent, at = 5)))
        assertEquals("entry:$playlist", getLibraryCustomOrder(context)[3])
        assertEquals(sent.toList(), order())
    }

    @Test
    fun rowsOnlyThisPhoneHasStayBehindTheOneBefore() {
        assertEquals(
            listOf("artist:No Id", "entry:$album", "entry:$playlist", "entry:local-1"),
            DeskOrder.withOwn(listOf("entry:$album", "entry:$playlist"), listOf("artist:No Id", "entry:$playlist", "entry:local-1", "entry:$album")),
        )
    }

    @Test
    fun theLaterChangeWinsAndTheSortOrderStays() {
        setLibraryCustomOrder(context, listOf("entry:$playlist", "entry:$album"))
        setLibrarySortOrder(context, "ALPHABETICAL")
        val mine = DeskOrder.answer(context).getLong("at")
        assertFalse(DeskOrder.take(context, told("spotify:album:$album", at = mine - 60_000)))
        assertFalse(DeskOrder.take(context, told("spotify:album:$album", at = mine)))
        assertEquals(listOf("entry:$playlist", "entry:$album"), getLibraryCustomOrder(context))
        val before = DeskOrder.taken.value
        assertTrue(DeskOrder.take(context, told("spotify:album:$album", "spotify:playlist:$playlist", at = mine + 60_000)))
        assertEquals(listOf("entry:$album", "entry:$playlist"), getLibraryCustomOrder(context))
        assertEquals(mine + 60_000, DeskOrder.answer(context).getLong("at"))
        assertEquals("ALPHABETICAL", getLibrarySortOrder(context))
        assertEquals(before + 1, DeskOrder.taken.value)
        // The computer's clock is a minute ahead, and what is changed here now is still later.
        setLibraryCustomOrder(context, listOf("entry:$playlist"))
        assertEquals(mine + 60_001, DeskOrder.answer(context).getLong("at"))
    }

    @Test
    fun anOrderThatWasNeverChangedIsOlderThanEveryOther() {
        assertEquals(0L, DeskOrder.answer(context).getLong("at"))
        assertFalse(DeskOrder.take(context, JSONObject().put("order", JSONArray(listOf("spotishit:dj")))))
        assertTrue(DeskOrder.take(context, told("spotify:playlist:$playlist", at = 1)))
    }

    @Test
    fun smartPlaylistsKeepTheirPlaceOnBothDevices() {
        setLibraryCustomOrder(context, listOf("entry:smart-0a1b2c3d4e5f", "entry:$playlist", "entry:smart-../x"))
        assertEquals(listOf("spotishit:smart-0a1b2c3d4e5f", "spotify:playlist:$playlist"), order())
        assertTrue(DeskOrder.take(context, told("spotify:playlist:$playlist", "spotishit:smart-0a1b2c3d4e5f", "spotishit:smart-Ab9", at = System.currentTimeMillis() + 1_000)))
        assertEquals(listOf("entry:$playlist", "entry:smart-../x", "entry:smart-0a1b2c3d4e5f", "entry:smart-Ab9"), getLibraryCustomOrder(context))
        assertEquals(listOf("spotify:playlist:$playlist", "spotishit:smart-0a1b2c3d4e5f", "spotishit:smart-Ab9"), order())
    }

    @Test
    fun showsAreSentAsAddressesAndTakenBackAsShowRows() {
        val show = "5CfCWKI5pZ28U0uOzXkDHe"
        setLibraryCustomOrder(context, listOf("show:$show", "entry:$playlist", "show:local-short"))
        assertEquals(listOf("spotify:show:$show", "spotify:playlist:$playlist"), order())
        assertTrue(DeskOrder.take(context, told("spotify:playlist:$playlist", "spotify:show:$show", at = System.currentTimeMillis() + 1_000)))
        assertEquals(listOf("entry:$playlist", "show:local-short", "show:$show"), getLibraryCustomOrder(context))
        assertEquals(listOf("spotify:playlist:$playlist", "spotify:show:$show"), order())
    }
}
