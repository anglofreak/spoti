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

import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a linked computer is told about an extension of the store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskShopTest {
    @Test
    fun anExtensionThatIsNotInstalledHasNoVersionOnThePhone() {
        val row = DeskShop.row(listing(ExtensionPhase.NotInstalled(available = true)))
        assertEquals("", row.getString("has"))
        assertEquals("1.0.9", row.getString("version"))
        assertEquals("#2BB3A3", row.getString("brandColor"))
        assertEquals("""["play","lyrics"]""", row.getJSONArray("features").toString())
        assertFalse(row.getBoolean("soon"))
        assertTrue(DeskShop.row(listing(ExtensionPhase.NotInstalled(available = false))).getBoolean("soon"))
    }

    @Test
    fun aNewerVersionStandsBesideTheOneThatIsThere() {
        val row = DeskShop.row(listing(ExtensionPhase.UpdateAvailable("1.0.9"), version = "1.0.7"))
        assertEquals("1.0.7", row.getString("has"))
        assertEquals("1.0.9", row.getString("version"))
        assertTrue(row.getBoolean("newer"))
        // While it is being replaced, the old version is still there.
        assertEquals("1.0.7", DeskShop.row(listing(ExtensionPhase.Updating(0.5f), version = "1.0.7")).getString("has"))
    }

    @Test
    fun onlyPicturesThatTheComputerCanReadAreNamed() {
        assertEquals("", DeskShop.row(listing(ExtensionPhase.Installed, icon = "file:///data/icon.png")).getString("icon"))
        assertEquals("https://example.org/icon.png", DeskShop.row(listing(ExtensionPhase.Installed, icon = "https://example.org/icon.png")).getString("icon"))
    }

    private fun listing(phase: ExtensionPhase, version: String? = null, icon: String? = null) = ExtensionListing(
        id = "com.example.source",
        name = "Source",
        tagline = "Lossless sound",
        description = "Plays songs.",
        author = "Example",
        iconUrl = icon,
        brandColor = 0xFF2BB3A3,
        version = version,
        latestVersion = "1.0.9",
        sizeBytes = 100_000,
        features = linkedSetOf(ExtensionFeature.Play, ExtensionFeature.Lyrics),
        sites = listOf("example.org"),
        kind = ExtensionKind.Sandboxed,
        phase = phase,
        enabled = true,
        account = ExtensionAccount.NotNeeded,
        statusText = null,
        hasSettings = false,
    )
}
