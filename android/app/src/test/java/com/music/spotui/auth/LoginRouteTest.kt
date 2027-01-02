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

package com.music.spotui.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A password that was not accepted is followed by one through the other client; codes keep theirs. */
class LoginRouteTest {
    private val password = "https://accounts.spotify.com/login/password?continue=x"
    private val code = "https://accounts.spotify.com/login/code/verify"

    @Test
    fun aRefusedPasswordChangesTheClientForTheNextPassword() {
        val route = LoginRoute()
        assertFalse(route.usesOkHttp(password))
        route.answered(password, 400)
        assertTrue(route.usesOkHttp(password))
        assertFalse(route.usesOkHttp(code))
        route.answered(password, 0)
        assertFalse(route.usesOkHttp(password))
    }

    @Test
    fun anAcceptedPasswordAndCodesKeepTheClient() {
        val route = LoginRoute()
        route.answered(password, 200)
        route.answered(code, 400)
        assertFalse(route.usesOkHttp(password))
    }
}
