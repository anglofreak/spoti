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

package com.music.spotui.desk

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.music.spotui.connect.ConnectManager
import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.TvSyncStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the code on a computer's screen says: `spotishit://pc-link?v=1&s=<16 random bytes>&name=<its name>`.
 * It holds no address, because the computer looks for the phone and not the other way round.
 */
class DeskCode private constructor(internal val secret: ByteArray, val name: String) {
    companion object {
        private const val SECRET_BYTES = 16

        /** The code in [text], or null when it is something else. */
        fun parse(text: String?): DeskCode? {
            val uri = runCatching { Uri.parse(text.orEmpty().trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("spotishit", ignoreCase = true) || !uri.host.equals("pc-link", ignoreCase = true)) return null
            val secret = DeskCrypto.decode(uri.getQueryParameter("s"), SECRET_BYTES) ?: return null
            return DeskCode(secret, uri.getQueryParameter("name").orEmpty().trim().take(40))
        }
    }
}

/**
 * How a new computer gets linked. Either the listener has read the code on its screen: then the computer
 * with that code is linked as soon as it finds this phone. Or the listener has the page for computers open
 * and compares six digits. No device in the network can make the phone ask at another time.
 */
object DeskPairing {
    /** A computer that wants to be linked. [code] has to be the number it shows. */
    class Request internal constructor(val name: String, val code: String, private val answer: (Boolean) -> Unit) {
        /** Links the computer, or refuses it. Any thread. */
        fun answer(link: Boolean) {
            if (current.compareAndSet(this, null)) answer.invoke(link)
        }
    }

    /** Waits for the computer whose [code] was read. */
    class Invitation internal constructor(val code: DeskCode, internal val untilMs: Long)

    private const val INVITATION_MS = 180_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val invited = MutableStateFlow<Invitation?>(null)
    private val pages = AtomicInteger()
    private val current = MutableStateFlow<Request?>(null)

    /** What the page asks the listener now, or null. */
    val request: StateFlow<Request?> = current

    /** The computer that is waited for, or null. */
    val invitation: StateFlow<Invitation?> = invited

    /** Whether the page is open. */
    val open: Boolean get() = pages.get() > 0

    /** Whether a new computer may come, so the phone has to answer although none is linked. */
    val expects: Boolean get() = open || invited.value != null

    /**
     * The page appeared or went away. A question left open is refused. Without a linked computer or TV
     * the phone answers only while the page is shown.
     */
    fun pageShown(context: Context, shown: Boolean) {
        countPage(shown)
        settle(context)
    }

    /** Starts the server when a computer is expected, and stops it when nothing needs it any more. */
    private fun settle(context: Context) {
        val app = context.applicationContext
        DeskLink.work {
            // One at a time, so a page that closes and opens again at once finds the server running.
            synchronized(pages) {
                if (expects) PhoneCompanionServer.ensureStarted(app)
                else if (DeskStore.all(app).isEmpty() && TvSyncStore.pairedTvs(app).isEmpty()) PhoneCompanionServer.stop()
            }
            ConnectManager.describeAgain()
        }
    }

    /** Lets the computer that shows [code] link itself within the next three minutes, once. A new code takes the place of an earlier one. */
    fun invite(context: Context, code: DeskCode) {
        val invitation = Invitation(code, SystemClock.elapsedRealtime() + INVITATION_MS)
        invited.value = invitation
        main.postDelayed({ if (invited.compareAndSet(invitation, null)) settle(context) }, INVITATION_MS)
        settle(context)
    }

    /** The invitation of the computer that proves it with [scan] over its [commitment], or null. */
    internal fun invitationFor(scan: ByteArray?, commitment: ByteArray): Invitation? =
        invited.value?.takeIf { scan != null && SystemClock.elapsedRealtime() < it.untilMs && DeskCrypto.same(DeskCrypto.scanProof(it.code.secret, commitment), scan) }

    /** Uses [invitation] up. False when another connection was faster or its time is over. */
    internal fun redeem(invitation: Invitation): Boolean = invited.compareAndSet(invitation, null)

    /** The connection broke before the computer had its answer, so it may try again. */
    internal fun giveBack(invitation: Invitation) {
        if (SystemClock.elapsedRealtime() < invitation.untilMs) invited.compareAndSet(null, invitation)
    }

    internal fun countPage(shown: Boolean) {
        if (shown) pages.incrementAndGet()
        else if (pages.decrementAndGet() == 0) current.value?.answer(false)
    }

    /** Shows [request]. An earlier one, of a computer that tried again, is refused. */
    internal fun ask(request: Request) {
        current.value?.answer(false)
        current.value = request
    }

    /** The computer gave up. */
    internal fun withdraw(request: Request) {
        current.compareAndSet(request, null)
    }
}
