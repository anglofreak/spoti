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
package com.music.spotui.orpheon

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.music.spotui.extensions.AutomaticChecks
import com.music.spotui.extensions.ExtensionSignInActivity
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.javascript.Context as RhinoContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the listener sees of a browser check that needs them, runs or fails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CheckPageTest {
    private val app = RuntimeEnvironment.getApplication()
    private var result: Map<String, Any?>? = null

    init {
        // Every test has an application of its own, whose screens are followed anew.
        OrpheonAuthHost::class.java.getDeclaredField("watching").apply { isAccessible = true }.setBoolean(null, false)
        OrpheonAuthHost.install(app)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()

    @After
    fun close() {
        OrpheonAuthHost.cancel(ID)
        idle(0)
        screen.pause().stop().destroy()
    }

    @Test
    fun aCheckThatShowsNothingRunsAndThenOffersAnotherTry() {
        open(hidden = false)
        assertTrue("the page is covered while the check runs", covered())
        assertFalse(shows("Try again"))
        assertFalse(shows(COMPLETE))

        idle(31)

        assertTrue(shows(FAILED))
        press("Try again")
        assertTrue(covered())
        assertFalse(shows(FAILED))
        assertNull(result)
    }

    @Test
    fun aWidgetThatWaitsIsShown() {
        open(hidden = false)
        report("spotishit:interactive")
        assertFalse(covered())
        assertTrue(shows(COMPLETE))
        idle(60)
        assertFalse(shows(FAILED))

        report("$CALLBACK?token=abc")
        idle(5)
        assertEquals("$CALLBACK?token=abc", result?.get("url"))
    }

    @Test
    fun aWidgetThatFailsTwiceIsNamedWithItsCode() {
        open(hidden = true)
        report("spotishit:error:600010")
        assertFalse("the widget tries again by itself", shows(FAILED))
        report("spotishit:error:600010")
        assertTrue(shows(FAILED))
        assertTrue(shows("600010"))

        // The widget's own next try can still succeed.
        report("$CALLBACK?token=abc")
        idle(5)
        assertEquals("$CALLBACK?token=abc", result?.get("url"))
    }

    @Test
    fun aScriptThatDoesNotLoadFailsAtOnce() {
        open(hidden = false)
        report("spotishit:error:script")
        assertTrue(shows(FAILED))
    }

    @Test
    fun aCheckTheAppStartedEndsOutOfSight() {
        open(hidden = true, revealAfterMs = null)
        repeat(2) { report("spotishit:error:300030") }
        assertEquals("widget: 300030", result?.get("error"))
        assertFalse(shows(FAILED))
    }

    @Test
    fun theWidgetsCallbacksReachTheAppAndThePage() {
        val context = RhinoContext.enter()
        try {
            context.optimizationLevel = -1
            context.languageVersion = RhinoContext.VERSION_ES6
            val scope = context.initStandardObjects()
            val page = """
                var sent = [], options, own = [], onError;
                var window = {
                  addEventListener: function (type, call) { if (type === 'error') onError = call; },
                  SpotiflacGrant: { postMessage: function (text) { sent.push(text); } }
                };
                var document = { title: '', readyState: 'loading', body: null, addEventListener: function () {},
                  querySelector: function () { return null; }, querySelectorAll: function () { return []; } };
                function setInterval() { return 1; } function clearInterval() {} function setTimeout() {}
            """
            context.evaluateString(scope, page, "page", 1, null)
            context.evaluateString(scope, ExtensionSignInActivity.captureScript("turnstile", CALLBACK), "script", 1, null)
            val widget = """
                window.turnstile = { render: function (el, given) { options = given; return 'w'; } };
                window.onTurnstile = function () {
                  window.turnstile.render('#w', { callback: function (t) { own.push('done ' + t); },
                    'error-callback': function (code) { own.push('error ' + code); return true; } });
                };
                window.onTurnstile();
                onError({ target: { tagName: 'SCRIPT', src: 'https://example.org/other.js' } });
                onError({ target: { tagName: 'SCRIPT', src: 'https://challenges.cloudflare.com/turnstile/v0/api.js' } });
                options['before-interactive-callback']();
                options['after-interactive-callback']();
                own.push(options['error-callback']('600010'));
                options.callback('abc');
                options['error-callback']('late');
                var all = sent.join(' ') + ' | ' + own.join(' ');
            """
            context.evaluateString(scope, widget, "widget", 1, null)
            assertEquals(
                "spotishit:error:script spotishit:interactive spotishit:idle spotishit:error:600010 $CALLBACK?token=abc" +
                    " | error 600010 true done abc error late",
                RhinoContext.toString(scope.get("all", scope)),
            )
        } finally {
            RhinoContext.exit()
        }
    }

    @Test
    fun aResultIsRenewedWhileItIsStillGood() {
        val hour = 3_600_000L
        assertFalse("no end is known", AutomaticChecks.endsSoon(0L, 10 * hour))
        assertFalse(AutomaticChecks.endsSoon(20 * hour, 10 * hour))
        assertTrue(AutomaticChecks.endsSoon(11 * hour, 10 * hour))
        assertFalse("it ended", AutomaticChecks.endsSoon(9 * hour, 10 * hour))
    }

    private fun open(hidden: Boolean, revealAfterMs: Long? = 15_000L) {
        val request = OrpheonAuthHost.Request(
            extensionId = ID, extensionName = "Check", requestId = "r", url = "https://example.org/challenge", callback = CALLBACK,
            hidden = hidden, documentStartScript = "", onResult = { result = it }, revealAfterMs = revealAfterMs,
        )
        assertTrue(OrpheonAuthHost.open(app, request))
        idle(0)
    }

    /** Sends [message] the way a page does. */
    private fun report(message: String) {
        val bridge = shadowOf(views().filterIsInstance<WebView>().single()).getJavascriptInterface("SpotiflacGrant")
        bridge.javaClass.getMethod("postMessage", String::class.java).apply { isAccessible = true }.invoke(bridge, message)
        idle(0)
    }

    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun covered() = views().filterIsInstance<CheckCover>().any { it.visibility == View.VISIBLE }

    private fun shows(text: String) = views().any { it is TextView && it.text.toString() == text && it.isShown }

    private fun press(text: String) {
        views().first { it is TextView && it.text.toString() == text }.performClick()
        idle(0)
    }

    private fun views(): List<View> = below(screen.get().window.decorView)

    private fun below(view: View): List<View> =
        listOf(view) + (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { below(group.getChildAt(it)) } }.orEmpty()

    private companion object {
        const val ID = "test.check"
        const val CALLBACK = "test-check://done"
        const val FAILED = "Browser check didn't finish"
        const val COMPLETE = "Complete this page to continue"
    }
}
