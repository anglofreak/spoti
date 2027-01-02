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

import com.music.spotui.additions.Additions
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.stream.DownloadRecognition
import kotlinx.coroutines.runBlocking
import org.robolectric.util.ReflectionHelpers

/**
 * Forgets the plays, the downloads, the added songs and the music files that the test classes before this one left in memory.
 * Objects of the app live as long as the test process, and a smart playlist reads all of them.
 */
internal fun forgetMusicOfOtherTests() {
    Class.forName("com.music.spotui.data.preferences.DownloadCacheKt").getDeclaredField("cachedIndex").apply { isAccessible = true }.set(null, null)
    ReflectionHelpers.setStaticField(DownloadRecognition::class.java, "lastScanAtMs", 0L)
    ReflectionHelpers.setField(LocalLibraryStore, "read", false)
    runBlocking { Additions.resetForTest() }
    ListeningStats.clear()
}
