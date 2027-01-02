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

package com.music.spotui.ui.podcast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which podcast feed card is wholly in view for auto-preview and when it scrolls away. */
class PodcastFeedTest {
    @Test
    fun cardInViewPicksTheTopmostCardWhollyInsideTheWindow() {
        val cards = listOf(
            CardPlace("partially-above", top = 50, bottom = 250),
            CardPlace("second-in", top = 480, bottom = 680),
            CardPlace("first-in", top = 260, bottom = 460),
            CardPlace("partially-below", top = 700, bottom = 920),
        )
        assertEquals("first-in", cardInView(cards, from = 100, to = 800))
        // Exact boundary fit counts as wholly in view.
        assertEquals("exact", cardInView(listOf(CardPlace("exact", top = 100, bottom = 800)), from = 100, to = 800))
        // Cards taller than the window or partially clipped are skipped.
        assertNull(cardInView(listOf(CardPlace("too-tall", top = 90, bottom = 810), CardPlace("clipped", top = 50, bottom = 250)), from = 100, to = 800))
        assertNull(cardInView(emptyList(), from = 100, to = 800))
    }

    @Test
    fun halfSeenChecksWhetherAtLeastHalfTheCardRemainsVisible() {
        val card = CardPlace("c", top = 100, bottom = 300)
        assertTrue(card.halfSeen(from = 100, to = 500))
        assertTrue("exactly half visible at top", card.halfSeen(from = 200, to = 500))
        assertFalse("less than half visible at top", card.halfSeen(from = 201, to = 500))
        assertTrue("exactly half visible at bottom", card.halfSeen(from = 0, to = 200))
        assertFalse("less than half visible at bottom", card.halfSeen(from = 0, to = 199))
        assertFalse("completely outside", card.halfSeen(from = 400, to = 600))
    }
}
