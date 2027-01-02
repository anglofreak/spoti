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
package com.music.spotui.extensions

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.orpheon.OrpheonAuthHost
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs the browser checks of sandboxed extensions whose sign-in page only hosts a verification
 * widget (manifest `signInCapture` `turnstile`). Such a check involves no account.
 *
 * The page is opened out of sight through [OrpheonAuthHost]. When the widget finishes, its result
 * reaches the extension as the sign-in done address, as a completed sign-in window would hand it
 * over. A check the listener starts also runs out of sight first, with a short notice that it is
 * running; the page is shown as soon as the widget reports that it waits for the listener, or
 * after [LISTENER_REVEAL_MS] if it has not finished by then, so a check that finishes on its own
 * never shows an empty verification page. A check the app starts on its own, after the extension
 * reported that it needs a new check, stays hidden; when the widget waits for the listener or the
 * check does not finish, a notice offers it, and a tap on the notice opens the page at once. The
 * widget is only ever pressed by the listener.
 *
 * An extension that says when its result expires ([KEY_AUTH_EXPIRES_AT]) gets its next check, out
 * of sight, [RENEW_BEFORE_MS] before that, so the music it plays is not interrupted.
 */
object AutomaticChecks {
    private const val TAG = "SpotishitCheck"

    /** Shortest time between two checks the app starts on its own for one extension. */
    private const val QUIET_INTERVAL_MS = 10L * 60L * 1_000L

    /**
     * Time a check the listener started runs out of sight before its page is shown. A widget
     * that needs an answer reports it at once and is shown then; one that resolves on its own
     * usually finishes within a few seconds.
     */
    private const val LISTENER_REVEAL_MS = 15_000L

    /** How long a passed quiet check keeps its extension's "Run check" problem hidden. */
    private const val STATUS_SETTLE_MS = 5_000L

    /** Time a check the app started on its own has to finish. */
    private const val QUIET_TIMEOUT_MS = 45_000L

    /**
     * Pause after a check the app started on its own needed the listener, so the notice that
     * offers it is not repeated every few minutes.
     */
    private const val NOTICE_PAUSE_MS = 2L * 60L * 60L * 1_000L

    /** Shortest time between two checks the app starts on its own while the last one failed. */
    private const val QUIET_RETRY_MS = 30L * 60L * 1_000L

    /** How long before its end a result is renewed. */
    internal const val RENEW_BEFORE_MS = 2L * 60L * 60L * 1_000L

    /** How long the notice offering the check stays up, so the listener has time to tap it. */
    private const val ACTION_NOTICE_MS = 10_000L

    /** Wait before the notice offering a check, so the player can first move the song on. */
    private const val OFFER_GRACE_MS = 3_000L

    /** How long a check waits for an extension to prepare its runtime start address. */
    private const val RUNTIME_URL_WAIT_MS = 4_000L

    /** Time between two reads of the runtime start address. */
    private const val RUNTIME_URL_RETRY_MS = 150L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lastQuietStart = ConcurrentHashMap<String, Long>()
    private val noticePausedUntil = ConcurrentHashMap<String, Long>()
    private val failedQuietly = ConcurrentHashMap.newKeySet<String>()

    /** Extensions whose check the app runs out of sight now (main thread only). */
    private var quietNow: Set<String> = emptySet()

    private fun setQuiet(id: String, on: Boolean) {
        val next = if (on) quietNow + id else quietNow - id
        if (next == quietNow) return
        quietNow = next
        ExtensionIssues.setQuietChecks(next)
    }

    /**
     * Runs, out of sight, the checks that installed extensions wait for or will need soon; called
     * whenever the store's listings change and when the app comes to the front. An extension that is off is skipped, and so is one that has not run
     * since the app started: it is checked when it is used. [runQuietly] keeps its limits:
     * the app must be in front, and one quiet start per extension per [QUIET_INTERVAL_MS], or per
     * [QUIET_RETRY_MS] after a check that failed, whose "Run check" button is then shown instead.
     */
    fun runDue(context: Context, installed: List<ExtensionListing>) {
        val statuses = SpotishitPlugins.host?.bindingManager?.latestStatuses?.value ?: return
        for (listing in installed) {
            if (!listing.browserCheck || !listing.enabled || listing.id in quietNow || statuses[listing.id] == null) continue
            if (listing.needsAction || endsSoon(expiry(listing.id), System.currentTimeMillis())) runQuietly(context, listing.id)
        }
    }

    /**
     * Records that the listener used a control of [extensionId], such as the one that forgets its
     * session, so the check that follows does not wait for the pauses between automatic checks.
     */
    fun listenerActed(extensionId: String) {
        lastQuietStart.remove(extensionId)
        noticePausedUntil.remove(extensionId)
        failedQuietly.remove(extensionId)
    }

    /** True while a result that ends at [expiry] is still good and is to be renewed at [now]; 0 for an unknown end. */
    internal fun endsSoon(expiry: Long, now: Long): Boolean = expiry > now && expiry - now < RENEW_BEFORE_MS

    private fun expiry(id: String): Long = runCatching {
        SpotishitPlugins.host?.bundleRepository?.storageBrokerFor(id)?.getString(KEY_AUTH_EXPIRES_AT, null)?.toLongOrNull()
    }.getOrNull() ?: 0L

    /** Storage key an extension writes its prepared start address to (see `signInRuntimeUrl`). */
    internal const val KEY_AUTH_START_URL = "spotishit.auth.start_url"

    /** Storage key an extension writes the end of its check's result to, as epoch milliseconds in a text. */
    internal const val KEY_AUTH_EXPIRES_AT = "spotishit.auth.expires_at"

    /** True when [plugin]'s sign-in is a browser check that needs no account. */
    @JvmStatic
    fun applies(plugin: DiscoveredPlugin?): Boolean =
        plugin != null && plugin.isSandboxedBundle &&
            ExtensionSignInActivity.isAutomaticCheck(plugin.signInCapture) &&
            (!plugin.signInUrl.isNullOrBlank() || plugin.signInRuntimeUrl) &&
            !plugin.signInDoneUrlPrefix.isNullOrBlank()

    /**
     * Runs [extensionId]'s check at the listener's request. [visible] shows its page at once, for
     * a check that is known to need them. Returns false when the extension has no such check or
     * another verification page is open.
     */
    fun run(context: Context, extensionId: String, visible: Boolean = false): Boolean {
        val plugin = pluginFor(extensionId) ?: return false
        if (OrpheonAuthHost.busy()) return false
        val app = context.applicationContext
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return open(app, plugin, quiet = false, visible = visible)
        }
        main.post { open(app, plugin, quiet = false, visible = visible) }
        return true
    }

    /**
     * Runs [extensionId]'s check without showing it, when the app is in front, no other page is
     * open and no quiet check for this extension started within [QUIET_INTERVAL_MS], or within
     * [QUIET_RETRY_MS] when that one failed.
     */
    fun runQuietly(context: Context, extensionId: String) {
        val plugin = pluginFor(extensionId) ?: return
        val app = context.applicationContext
        val start = Runnable {
            if (!appInFront()) return@Runnable
            if (OrpheonAuthHost.busy()) return@Runnable
            val now = SystemClock.elapsedRealtime()
            val last = lastQuietStart[extensionId]
            val pause = if (extensionId in failedQuietly) QUIET_RETRY_MS else QUIET_INTERVAL_MS
            if (last != null && now - last < pause) return@Runnable
            lastQuietStart[extensionId] = now
            open(app, plugin, quiet = true)
        }
        // On the main thread the check starts at once, so the problem it hides is never drawn.
        if (Looper.myLooper() == Looper.getMainLooper()) start.run() else main.post(start)
    }

    private fun pluginFor(extensionId: String): DiscoveredPlugin? {
        val host = SpotishitPlugins.host ?: return null
        val plugin = runCatching { host.catalog.findById(extensionId) }.getOrNull()
        return plugin?.takeIf { applies(it) }
    }

    private fun open(
        app: Context,
        plugin: DiscoveredPlugin,
        quiet: Boolean,
        visible: Boolean = false,
        waitedMs: Long = 0L,
    ): Boolean {
        if (OrpheonAuthHost.busy()) return false
        val url = startUrlFor(plugin)
        if (url == null) {
            // Some extensions prepare a short-lived verification address off the main thread, so
            // it can be missing for a moment after the check is requested.
            if (plugin.signInRuntimeUrl && plugin.signInUrl.isNullOrBlank() && waitedMs < RUNTIME_URL_WAIT_MS) {
                main.postDelayed({
                    if (OrpheonAuthHost.busy()) return@postDelayed
                    if (!open(app, plugin, quiet, visible, waitedMs + RUNTIME_URL_RETRY_MS)) {
                        onStartUnavailable(app, plugin, quiet)
                    }
                }, RUNTIME_URL_RETRY_MS)
                return true
            }
            onStartUnavailable(app, plugin, quiet)
            return false
        }
        val done = plugin.signInDoneUrlPrefix ?: return false
        val bridge = ExtensionSignInActivity.isBridgeCheck(plugin.signInCapture)
        val script = if (bridge) {
            null
        } else {
            ExtensionSignInActivity.captureScript(plugin.signInCapture, done) ?: return false
        }
        val id = plugin.pluginId
        val name = plugin.displayName
        Log.i(TAG, "$id: starting the browser check (quiet=$quiet)")
        val request = OrpheonAuthHost.Request(
            extensionId = id,
            extensionName = name,
            requestId = UUID.randomUUID().toString(),
            url = url,
            callback = done,
            // A check opens out of sight unless it is known to need the listener. One they start
            // is shown when the widget waits for them or after LISTENER_REVEAL_MS; one the app
            // starts on its own stays out of sight until it finishes, waits or times out.
            hidden = !visible,
            documentStartScript = script,
            onResult = { payload -> onResult(app, id, name, quiet, payload) },
            revealAfterMs = if (quiet) null else LISTENER_REVEAL_MS,
            timeoutMs = if (quiet) QUIET_TIMEOUT_MS else OrpheonAuthHost.TIMEOUT_MS,
        )
        val opened = OrpheonAuthHost.open(app, request)
        if (opened && quiet) setQuiet(id, true)
        if (opened && !quiet && !visible) {
            // The notice stays while most checks run; a newer notice, such as the result, replaces it
            // after the shortest time a notice is shown.
            AppNotice.show(Lang.format("Running {}'s browser check…", name), AppNoticeKind.INFO, ACTION_NOTICE_MS)
        }
        return opened
    }

    /** The page to open for [plugin]: its runtime address when it prepares one, else its fixed one. */
    private fun startUrlFor(plugin: DiscoveredPlugin): String? {
        if (plugin.signInRuntimeUrl) {
            val host = SpotishitPlugins.host
            val runtime = host?.let { h ->
                runCatching {
                    h.bundleRepository.storageBrokerFor(plugin.pluginId)
                        .getString(KEY_AUTH_START_URL, null)
                }.getOrNull()
            }?.trim()?.takeIf { it.startsWith("https://") }
            if (runtime != null) return runtime
        }
        return plugin.signInUrl?.trim()?.takeIf { it.startsWith("https://") }
    }

    /** Called when the check's address could not be prepared, so no page could be opened. */
    private fun onStartUnavailable(app: Context, plugin: DiscoveredPlugin, quiet: Boolean) {
        val id = plugin.pluginId
        Log.i(TAG, "$id: browser check address is not ready")
        if (quiet && appInFront()) {
            offerCheck(app, id, plugin.displayName)
        } else if (!quiet) {
            AppNotice.warning(Lang.t("Browser check didn't finish"))
        }
    }

    private fun onResult(app: Context, id: String, name: String, quiet: Boolean, payload: Map<String, Any?>) {
        val url = (payload["url"] as? String)?.takeIf { it.isNotBlank() }
        if (quiet) {
            // After a passed check the extension's status takes a moment to say so; until then
            // its "Run check" problem stays hidden, so it does not flash up.
            main.postDelayed({ setQuiet(id, false) }, if (url != null) STATUS_SETTLE_MS else 0L)
        }
        if (url != null) {
            Log.i(TAG, "$id: browser check finished")
            noticePausedUntil.remove(id)
            failedQuietly.remove(id)
            if (!quiet) AppNotice.success(Lang.format("{}'s browser check passed", name))
            val cookies = payload["cookies"] as? String
            val userAgent = payload["userAgent"] as? String
            hand(id, url, cookies, userAgent)
            return
        }
        val error = payload["error"]?.toString().orEmpty()
        Log.i(TAG, "$id: browser check ended without a result: $error")
        if (error == "closed") return
        if (quiet) failedQuietly.add(id)
        // A result that is only being renewed is still good, so nothing is asked of the listener yet.
        if (quiet && endsSoon(expiry(id), System.currentTimeMillis())) return
        if (quiet && appInFront()) {
            offerCheck(app, id, name)
        } else if (!quiet) {
            AppNotice.warning(Lang.t("Browser check didn't finish"))
        }
    }

    /**
     * Offers the listener a check that could not finish out of sight. The notice appears only
     * while the extension is in use ([ExtensionAttention.allowsWarning]); an extension that only
     * works in the background keeps the note in its debug journal and is not offered. The
     * extension's own page has a "Run check" button, so no notice covers its rows.
     */
    private fun offerCheck(app: Context, id: String, name: String) {
        val now = SystemClock.elapsedRealtime()
        if (now < (noticePausedUntil[id] ?: 0L)) return
        noticePausedUntil[id] = now + NOTICE_PAUSE_MS
        val text = Lang.format("{} needs a quick browser check", name)
        // The check often ends while the player moves the song on to another source. The notice
        // waits a moment, so it is not shown when that other source has started the song.
        main.postDelayed({
            if (ExtensionAttention.pageOpen(id)) return@postDelayed
            ExtensionAttention.warn(id, text) {
                AppNotice.show(text, AppNoticeKind.WARNING, ACTION_NOTICE_MS, Lang.t("Run check")) { run(app, id, visible = true) }
            }
        }, OFFER_GRACE_MS)
    }

    /** Passes the check's result to the extension the way the sign-in window does. */
    private fun hand(id: String, doneUrl: String, cookies: String?, userAgent: String?) {
        val host = SpotishitPlugins.host ?: return
        scope.launch {
            runCatching {
                val broker = host.bundleRepository.storageBrokerFor(id)
                if (!cookies.isNullOrBlank()) broker.putString(ExtensionStorage.KEY_AUTH_COOKIES, cookies)
                if (!userAgent.isNullOrBlank()) broker.putString("spotishit.auth.user_agent", userAgent)
                broker.putString(ExtensionStorage.KEY_AUTH_DONE_URL, doneUrl)
                broker.reloadFromDisk()
                host.bindingManager.clearStatus(id)
                ExtensionSignInActivity.deliverSignIn(host, id)
            }.onFailure { Log.w(TAG, "$id: could not pass the check's result on", it) }
        }
    }

    private fun appInFront(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}
