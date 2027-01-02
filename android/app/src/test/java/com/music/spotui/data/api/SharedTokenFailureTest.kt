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
package com.music.spotui.data.api

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import com.metrolist.spotify.models.SpotifyInternalToken
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A page asks for its token from many places at once; without a connection one request answers all of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SharedTokenFailureTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultPublicToken = SpotifyTokenProvider.publicTokenSource
    private val requests = AtomicInteger()
    private val publicRequests = AtomicInteger()

    @Before
    fun setUp() {
        SpotifyTokenProvider.tokenSource = { _, _ -> noConnection(requests) }
        SpotifyTokenProvider.publicTokenSource = { noConnection(publicRequests) }
        SpotifySession.changeSession(context, "invented-session", "")
        SpotifyTokenProvider.invalidateReadToken()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifyTokenProvider.publicTokenSource = defaultPublicToken
    }

    private suspend fun <T> noConnection(count: AtomicInteger): Result<T> {
        count.incrementAndGet()
        delay(300L)
        return Result.failure(IOException("no connection in this test"))
    }

    @Test
    fun callsThatWaitForAFailedRequestShareItsResult() {
        runBlocking(Dispatchers.Default) {
            val answers = List(20) { async { SpotifyTokenProvider.ensureReadToken(context) } }.awaitAll()
            assertEquals(List(20) { null }, answers)
        }
        assertEquals(1, requests.get())
        assertEquals(1, publicRequests.get())
    }

    /** The app says that Spotify signed the listener out, and only then. */
    @Test
    fun aRefusedLoginIsToldUntilAnotherOneWorks() = runBlocking {
        SpotifyTokenProvider.ensureToken(context)
        assertEquals("no connection is no refusal", false, SpotifyTokenProvider.sessionRefused.value)
        SpotifySession.changeSession(context, "refused-session", "")
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(com.metrolist.spotify.Spotify.SpotifyException(401, "refused")) }
        SpotifyTokenProvider.ensureToken(context)
        assertEquals(true, SpotifyTokenProvider.sessionRefused.value)
        SpotifySession.changeSession(context, "new-session", "")
        assertEquals("a new login is not refused yet", false, SpotifyTokenProvider.sessionRefused.value)
    }

    /** With the app closed a notification says it, once for each login, until Spotify accepts one again. */
    @Test
    fun aRefusedLoginPostsOneNotification() = runBlocking {
        org.junit.Assume.assumeFalse("a TV says it on its pages", com.music.spotui.BuildConfig.IS_TV)
        val manager = context.getSystemService(NotificationManager::class.java)
        fun shown(): Int {
            shadowOf(Looper.getMainLooper()).idle()
            return manager.activeNotifications.size
        }
        SpotifyTokenProvider.ensureToken(context)
        assertEquals("no connection is no refusal", 0, shown())
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(com.metrolist.spotify.Spotify.SpotifyException(401, "refused")) }
        SpotifySession.changeSession(context, "another-refused-session", "")
        SpotifyTokenProvider.ensureToken(context)
        assertEquals(1, shown())
        manager.cancelAll()
        SpotifySession.changeSession(context, "", "")
        SpotifySession.changeSession(context, "another-refused-session", "")
        SpotifyTokenProvider.ensureToken(context)
        assertEquals("the same login is named once", 0, shown())
        SpotifySession.changeSession(context, "third-session", "")
        SpotifyTokenProvider.ensureToken(context)
        assertEquals(1, shown())
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.success(SpotifyInternalToken("token", Long.MAX_VALUE, false)) }
        SpotifySession.changeSession(context, "good-session", "")
        SpotifyTokenProvider.ensureToken(context)
        assertEquals(0, shown())
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(com.metrolist.spotify.Spotify.SpotifyException(401, "refused")) }
        SpotifySession.changeSession(context, "third-session", "")
        SpotifyTokenProvider.ensureToken(context)
        assertEquals("a login that worked in between is named again", 1, shown())
    }

    @Test
    fun theNextCallAsksAgain() = runBlocking {
        SpotifyTokenProvider.ensureReadToken(context)
        SpotifyTokenProvider.ensureReadToken(context)
        assertEquals(2, requests.get())
        assertEquals(2, publicRequests.get())
    }
}
