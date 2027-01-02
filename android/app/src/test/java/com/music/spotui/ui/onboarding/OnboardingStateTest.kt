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

package com.music.spotui.ui.onboarding

import android.app.Application
import com.music.spotui.modes.AppModes
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The setup screen, which saves the play order, runs once and not again when the modes are chosen anew. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OnboardingStateTest {

    private val context = RuntimeEnvironment.getApplication()

    /** The modes stay in memory as long as the process, and an install that has chosen them needs no setup. */
    @Before
    fun nothingIsChosen() {
        AppModes.setModes(context, spotify = true, local = false, chosen = false)
    }

    @Test
    fun setupFollowsTheFirstChoiceOnly() {
        OnboardingState.welcomeFinished(context)
        assertEquals(OnboardingState.SETUP, OnboardingState.state(context))

        OnboardingState.finish(context)
        OnboardingState.saveStep(context, "MODES")
        OnboardingState.welcomeFinished(context)
        assertEquals(OnboardingState.DONE, OnboardingState.state(context))
        assertEquals(null, OnboardingState.resumeStep(context))
    }
}
