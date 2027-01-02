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

package com.music.spotui.karaoke

import androidx.media3.datasource.DataSource
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/** Checks the two-slot LRU memory of extension stream factories in [PlayedSources]. */
class PlayedSourcesTest {
    @Suppress("UNCHECKED_CAST")
    private fun clearSources() {
        val map = PlayedSources::class.java.getDeclaredField("sources").apply { isAccessible = true }.get(PlayedSources) as MutableMap<String, DataSource.Factory>
        synchronized(map) { map.clear() }
    }

    private fun factory(): DataSource.Factory = DataSource.Factory { error("not opened") }

    @Before
    fun setUp() = clearSources()

    @After
    fun tearDown() = clearSources()

    @Test
    fun keepsAtMostTwoMostRecentlyStoredFactories() {
        val f1 = factory()
        val f2 = factory()
        val f3 = factory()

        assertNull(PlayedSources.of("a"))
        PlayedSources.keep("a", f1)
        PlayedSources.keep("b", f2)
        assertSame(f1, PlayedSources.of("a"))
        assertSame(f2, PlayedSources.of("b"))

        // Adding a third drops the oldest ("a").
        PlayedSources.keep("c", f3)
        assertNull(PlayedSources.of("a"))
        assertSame(f2, PlayedSources.of("b"))
        assertSame(f3, PlayedSources.of("c"))
    }

    @Test
    fun rekeepingAKeyUpdatesItsFactoryAndRefreshesItsPlace() {
        val f1 = factory()
        val f2 = factory()
        val f1New = factory()
        val f3 = factory()

        PlayedSources.keep("a", f1)
        PlayedSources.keep("b", f2)
        PlayedSources.keep("a", f1New)
        assertSame(f1New, PlayedSources.of("a"))

        // "b" is now older than "a", so adding "c" drops "b" and keeps "a".
        PlayedSources.keep("c", f3)
        assertNull(PlayedSources.of("b"))
        assertSame(f1New, PlayedSources.of("a"))
        assertSame(f3, PlayedSources.of("c"))
    }
}
