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
package com.music.spotui.home

import androidx.compose.runtime.saveable.SaverScope
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.ui.screens.HomeFacet.ALL
import com.music.spotui.ui.screens.HomeFacet.MUSIC
import com.music.spotui.ui.screens.HomeFacet.PODCASTS
import com.music.spotui.ui.screens.HomeFacet.WRAPPED
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which page of Home a tap on a chip leads to, and what of the choice is kept. */
class HomePageTest {
    private val music = HomePage(MUSIC)
    private val followingMusic = HomePage(MUSIC, following = true)

    @Test
    fun aTapOnAChipChoosesItAndASecondOneTheWholeFeed() {
        assertEquals(music, HomePage().tapped(MUSIC))
        assertEquals(HomePage(), music.tapped(MUSIC))
        assertEquals(HomePage(), HomePage().tapped(ALL))
    }

    @Test
    fun followingLeadsThereAndBackToItsFilter() {
        assertEquals(followingMusic, music.tappedFollowing())
        assertEquals(music, followingMusic.tappedFollowing())
    }

    @Test
    fun everyOtherChipLeavesFollowing() {
        assertEquals(HomePage(), followingMusic.tapped(MUSIC))
        assertEquals(HomePage(), followingMusic.tapped(ALL))
        assertEquals(HomePage(PODCASTS), followingMusic.tapped(PODCASTS))
    }

    @Test
    fun aPageThatIsNotThereShowsTheNextOneAndTheChoiceStays() {
        assertEquals(music, followingMusic.shown(emptySet(), wrapped = false))
        assertEquals(music, followingMusic.shown(setOf(PODCASTS), wrapped = false))
        assertEquals(followingMusic, followingMusic.shown(setOf(MUSIC), wrapped = false))
        assertEquals(HomePage(), HomePage(WRAPPED).shown(setOf(MUSIC), wrapped = false))
        assertEquals(HomePage(WRAPPED), HomePage(WRAPPED).shown(emptySet(), wrapped = true))
    }

    @Test
    fun thePageIsKeptWhileTheScreenIsAway() {
        val scope = SaverScope { true }
        for (facet in HomeFacet.entries) for (following in listOf(false, true)) {
            val page = HomePage(facet, following)
            assertEquals(page, HomePage.Kept.restore(with(HomePage.Kept) { scope.save(page) }!!))
        }
        assertEquals(HomePage(), HomePage.Kept.restore("SOMETHING_ELSE+following"))
        assertEquals(HomePage(), HomePage.Kept.restore(""))
    }
}
