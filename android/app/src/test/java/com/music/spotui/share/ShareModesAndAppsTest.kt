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
package com.music.spotui.share

import com.music.spotui.lyrics.studio.StudioLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests share-sheet mode visibility, consecutive lyric selection, and the row of apps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ShareModesAndAppsTest {

    @Test
    fun modesShownDependOnItemKindAndLyricTiming() {
        val timed = listOf(StudioLine(10_000L, "First line"), StudioLine(14_000L, "Second line"))
        val unsynced = listOf(StudioLine(0L, "First line"), StudioLine(0L, "Second line"))
        val onlyGaps = listOf(StudioLine(10_000L, ""))

        // Non-songs (albums, artists, playlists, shows, episodes) never show a switch.
        assertEquals(listOf(ShareMode.SONG), availableShareModes(isSong = false, lines = timed))
        // Songs without lyrics or with only gaps show only Song.
        assertEquals(listOf(ShareMode.SONG), availableShareModes(isSong = true, lines = emptyList()))
        assertEquals(listOf(ShareMode.SONG), availableShareModes(isSong = true, lines = onlyGaps))
        // Songs with unsynced lyrics show Song and Lyrics (no Video).
        assertEquals(listOf(ShareMode.SONG, ShareMode.LYRICS), availableShareModes(isSong = true, lines = unsynced))
        // Songs with timed lyrics show Song, Lyrics, and Video.
        assertEquals(listOf(ShareMode.SONG, ShareMode.LYRICS, ShareMode.VIDEO), availableShareModes(isSong = true, lines = timed))
    }

    @Test
    fun lyricSelectionKeepsOneToFiveConsecutiveLines() {
        val lines = (0 until 10).map { StudioLine((it + 1) * 3_000L, "Line $it") }
        // Default range starts at the currently sung line and takes the next one with it.
        assertEquals(2..3, LyricSelection.defaultRange(lines, positionMs = 9_500L))
        // Expanding by one adjacent line reaches five lines (the maximum).
        val expanded = LyricSelection.toggle(2..5, index = 6, totalLines = lines.size)
        assertEquals(2..6, expanded)
        // Trying to expand past five starts a new single-line selection at the tapped line.
        val overCap = LyricSelection.toggle(2..6, index = 7, totalLines = lines.size)
        assertEquals(7..7, overCap)
        // Tapping the first or last line of a multi-line range trims it by one.
        assertEquals(3..5, LyricSelection.toggle(2..5, index = 2, totalLines = lines.size))
        assertEquals(2..4, LyricSelection.toggle(2..5, index = 5, totalLines = lines.size))
        // A single selected line never collapses to empty.
        assertEquals(4..4, LyricSelection.toggle(4..4, index = 4, totalLines = lines.size))
    }

    @Test
    fun theRowShowsTheInstalledAppsByTheScreensThatTakeWhatIsShared() {
        val sms = ShareDoor("com.google.android.apps.messaging", "com.google.android.apps.messaging.ShareIntentActivity")
        val whatsapp = ShareDoor("com.whatsapp", "com.whatsapp.ContactPicker")
        val stories = ShareDoor("com.instagram.android", "com.instagram.share.handleractivity.StoryShareHandlerActivity")
        val direct = ShareDoor("com.instagram.android", "com.instagram.direct.share.handler.DirectExternalPhotoShareActivity")
        val directText = ShareDoor("com.instagram.android", "com.instagram.direct.share.handler.DirectShareHandlerActivity")
        // Discord under a package name of its own, as its changed versions have it.
        val discord = ShareDoor("app.valenced", "com.discord.share.ShareActivity")
        val notes = ShareDoor("org.example.notes", "org.example.notes.Share")
        val row = ShareApps.arrange(
            mapOf(
                ShareMime.TEXT to listOf(notes, discord, sms, whatsapp, directText),
                ShareMime.IMAGE to listOf(notes, discord, sms, whatsapp, direct, stories),
                ShareMime.VIDEO to listOf(notes, discord, whatsapp, direct, stories),
            ),
        )
        assertEquals(listOf("stories", "sms", "messages", "whatsapp", "discord"), row.map { it.place.id })
        fun app(id: String) = row.first { it.place.id == id }
        assertEquals("app.valenced", app("discord").packageName)
        assertFalse(app("stories").takes(ShareMime.TEXT))
        assertTrue(app("stories").takes(ShareMime.VIDEO))
        assertFalse(app("sms").takes(ShareMime.VIDEO))
        // One part of an app has a screen of its own for each type of content.
        assertEquals(directText.screen, app("messages").component(ShareMime.TEXT).className)
        assertEquals(direct.screen, app("messages").component(ShareMime.VIDEO).className)
    }

    @Test
    fun theListenersOwnAppForTextMessagesComesFirst() {
        val google = ShareDoor("com.google.android.apps.messaging", "Share")
        val own = ShareDoor("org.example.sms", "Compose")
        val row = ShareApps.arrange(mapOf(ShareMime.TEXT to listOf(own, google)), sms = own.packageName)
        assertEquals(listOf(own.packageName), row.map { it.packageName })
    }
}
