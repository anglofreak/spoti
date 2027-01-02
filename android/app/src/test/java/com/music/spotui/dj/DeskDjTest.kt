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

package com.music.spotui.dj

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A computer names the kind of a set by the word it was told. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskDjTest {
    @Test
    fun everyKindOfSetIsFoundByItsName() {
        for (mood in listOf(DjMood.preset("For you"), DjMood.preset("Chill"))) {
            for (lane in 0 until DjPlanner.LANES) assertEquals(lane, DeskDj.laneOf(DjPlanner.laneName(lane, mood), mood))
        }
        assertEquals(DjPlanner.MOOD, DeskDj.laneOf("", DjMood.preset("Chill")))
    }

    @Test
    fun theSlidersOfAMixCountAsOnThePhone() {
        val base = DjMood.preset("Chill")
        val mood = DeskDj.tuned(base, JSONObject().put("energy", 0.8).put("mood", 0.1).put("finds", 1.0))
        assertEquals(0.8f, mood.target[DjFeatures.ENERGY], 0.001f)
        assertEquals(0.1f, mood.target[DjFeatures.VALENCE], 0.001f)
        assertEquals(0.9f, mood.weight[DjFeatures.VALENCE], 0f)
        assertEquals(0f, mood.familiarity, 0f)
        assertEquals("Chill", mood.name)
        // The mood itself stays as it is for other sessions.
        assertEquals(0.28f, base.target[DjFeatures.ENERGY], 0.001f)
    }

    @Test
    fun aComputerReadsAndChangesTheSettings() {
        val context = RuntimeEnvironment.getApplication()
        fun ask(body: String) = DeskDj.answer(context, "computer", JSONObject(body)).getJSONObject("choices")
        val choices = ask("""{"do":"settings","set":{"choices":{"nickname":"Bo","talk":1,"rate":1.2,"explicit":false,"other":1}}}""")
        assertEquals(listOf("Bo", 1, 1.2, false, false), listOf(choices.get("nickname"), choices.get("talk"), choices.get("rate"), choices.get("explicit"), choices.has("other")))
        val settings = DjSettings(context)
        assertEquals(listOf("Bo", 1, 1.2f, false), listOf(settings.nickname(), settings.talk(), settings.speechRate(), settings.explicitOk()))
        // Reading them changes nothing.
        assertEquals("Bo", ask("""{"do":"settings"}""").get("nickname"))
    }
}
