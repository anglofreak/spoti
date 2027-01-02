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
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.music.spotui.stream.DeskSound
import com.music.spotui.stream.DeskTunes
import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvCompanionService
import com.music.spotui.tvsync.TvLanHttp
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvSyncStore
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * The link between this phone and the listener's computers. A computer runs the Spotishit extension
 * for Spicetify inside Spotify's desktop app and connects to the phone's companion server, over the
 * home network or a private network such as Tailscale.
 *
 * Over the link both players show the same song at the same place, play, pause and take playback
 * over from each other, share effects and the look, and read songs that the other one has. See
 * [DeskCrypto] for how a connection is secured and [DeskAnswers] for what a computer can ask.
 */
object DeskLink {
    private const val TAG = "DeskLink"
    const val PATH = "/v1/link"

    /** Spotify's desktop app runs its extensions as this page. Pages of web browsers cannot claim to be it. */
    internal const val ORIGIN = "https://xpui.app.spotify.com"

    private const val HANDSHAKE_MS = 10_000
    private const val DECISION_MS = 125_000

    /** A computer asks for the time every two minutes, more rarely while its window is hidden. */
    private const val SILENCE_MS = 22 * 60_000

    /** A computer that went to sleep does not say so. The system asks it after so many quiet seconds, and gives up after some more. */
    private const val QUIET_S = 20
    private const val ASK_EVERY_S = 5
    private const val ASK_TIMES = 4

    // From the system's netinet/tcp.h; Android's own list does not name them.
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6

    /** Several songs that are saved or sent to Drive one after the other are told once. */
    private const val GATHER_MS = 1_000L

    /** One choice in the editor writes several stores, and a slider writes one of them many times. */
    private const val LOOK_MS = 150L

    private val sessions = ConcurrentHashMap<String, DeskSession>()
    private val names = MutableStateFlow<Set<String>>(emptySet())
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val tellSongs = Runnable { tellAll("index") }
    private val tellDrive = Runnable { tellAll("drive") }
    private val tellExtensions = Runnable { tellAll("extensions") }
    private val tellOrder = Runnable { app?.let { work { tellAll("order", DeskOrder.answer(it)) } } }
    private val tellSetup = Runnable { tellAll("setup") }
    private val tellLook = Runnable { app?.let { tellAll("look", JSONObject().put("look", DeskLook.now(it))) } }
    private val worker = Executors.newCachedThreadPool { work -> Thread(work, "SpotishitDesk").apply { isDaemon = true } }

    /** The names of the links ([LinkedDesk.pairId]) that are connected now. */
    val connected: StateFlow<Set<String>> = names

    @Volatile
    internal var app: Context? = null
        private set

    /** Whether a computer is connected. */
    val active: Boolean get() = sessions.isNotEmpty()

    internal fun session(pairId: String): DeskSession? = sessions[pairId]

    internal fun all(): Collection<DeskSession> = sessions.values

    /** Tells every computer that [event] happened. Any thread. */
    internal fun tellAll(event: String, body: JSONObject = JSONObject()) = all().forEach { it.post(event, body) }

    /** Tells the computers other than [from] what that one said. */
    internal fun passOn(from: DeskSession, event: String, body: JSONObject) =
        all().forEach { if (it !== from) it.post(event, body) }

    internal fun work(task: () -> Unit) = worker.execute { runCatching(task).onFailure { Log.w(TAG, "work failed", it) } }

    /** Whether [request] is one that this object answers instead of the companion server. */
    internal fun takes(request: TvLanHttp.Request): Boolean = request.path == PATH || request.path.startsWith(DeskMedia.PATH)

    /** Answers [request]. Returns when the connection has ended. */
    internal fun serve(context: Context, socket: Socket, request: TvLanHttp.Request, input: InputStream, output: OutputStream) {
        val ownPage = request.header("origin") == ORIGIN
        when {
            request.path != PATH -> DeskMedia.serve(socket, request, output)
            !ownPage || !DeskWire.asked(request) || TvMode.isTv(context) -> TvLanHttp.writeResponse(output, 403, contentType = "text/plain")
            else -> greet(context.applicationContext, socket, DeskWire.accept(request, input, output))
        }
    }

    private fun greet(context: Context, socket: Socket, wire: DeskWire) {
        socket.soTimeout = HANDSHAKE_MS
        val first = JSONObject(wire.read()?.text ?: return)
        when (first.optString("t")) {
            "pair" -> link(context, socket, wire, first)
            "hello" -> connect(context, socket, wire, first)
            else -> refuse(wire, "unknown")
        }
    }

    private fun refuse(wire: DeskWire, why: String) {
        wire.send(JSONObject().put("e", why).toString())
        wire.close()
    }

    /**
     * Links a new computer: at once when the listener has read its code, else after the listener compared the
     * numbers. A computer that shows a code tries the phones it finds by itself, so without a match it is
     * refused quietly, unless its listener chose this phone ("ask").
     */
    private fun link(context: Context, socket: Socket, wire: DeskWire, first: JSONObject) {
        val commitment = DeskCrypto.decode(first.optString("commit"), 32)
        val scan = first.optString("scan")
        val invitation = commitment?.let { DeskPairing.invitationFor(DeskCrypto.decode(scan, 32), it) }
        val mayAsk = DeskPairing.open && (scan.isEmpty() || first.optBoolean("ask"))
        if (invitation == null && !mayAsk) return refuse(wire, "closed")
        if (commitment == null) return refuse(wire, "mismatch")
        val offer = DeskCrypto.Offer()
        val answer = JSONObject().put("pub", DeskCrypto.encode(offer.publicKey)).put("nonce", DeskCrypto.encode(offer.nonce))
            .put("name", TvMode.deviceName(context)).put("id", TvSyncStore.deviceId(context))
        if (invitation != null) answer.put("scan", DeskCrypto.encode(DeskCrypto.offerProof(invitation.code.secret, commitment, offer.publicKey, offer.nonce)))
        wire.send(answer.toString())
        val reveal = JSONObject(wire.read()?.text ?: return)
        val key = DeskCrypto.decode(reveal.optString("pub"), DeskCrypto.KEY_BYTES) ?: return refuse(wire, "mismatch")
        val nonce = DeskCrypto.decode(reveal.optString("nonce"), DeskCrypto.NONCE_BYTES) ?: return refuse(wire, "mismatch")
        if (!DeskCrypto.same(DeskCrypto.sha256(key, nonce), commitment)) return refuse(wire, "mismatch")
        val pairKey = runCatching { offer.pairKey(key, nonce) }.getOrNull() ?: return refuse(wire, "mismatch")
        val name = first.optString("name").trim().take(40).ifEmpty { "Desktop" }
        val desk = LinkedDesk(UUID.randomUUID().toString(), first.optString("id").take(64), name, DeskCrypto.encode(pairKey), linkedAtMs = System.currentTimeMillis())
        val proof = DeskCrypto.proof(pairKey, "phone", nonce, offer.nonce)
        if (invitation == null) return ask(context, socket, wire, desk, DeskCrypto.code(key, offer.publicKey, nonce, offer.nonce), proof)
        // The computer can find this phone at two addresses at once. The first one is linked.
        if (!DeskPairing.redeem(invitation)) return refuse(wire, "closed")
        try {
            accept(context, wire, desk, proof)
        } catch (broken: IOException) {
            DeskStore.remove(context, desk.pairId)
            DeskPairing.giveBack(invitation)
            throw broken
        }
        awaitEnd(socket, wire)
    }

    /** Shows the [code] on the page for computers and links [desk] when the listener agrees. */
    private fun ask(context: Context, socket: Socket, wire: DeskWire, desk: LinkedDesk, code: String, proof: ByteArray) {
        val request = DeskPairing.Request(desk.name, code) { yes -> work { if (yes) accept(context, wire, desk, proof) else refuse(wire, "refused") } }
        DeskPairing.ask(request)
        try {
            awaitEnd(socket, wire)
        } finally {
            DeskPairing.withdraw(request)
        }
    }

    private fun accept(context: Context, wire: DeskWire, desk: LinkedDesk, proof: ByteArray) {
        DeskStore.put(context, desk)
        TvCompanionService.syncServiceState(context)
        wire.send(JSONObject().put("pairId", desk.pairId).put("mac", DeskCrypto.encode(proof)).toString())
        Log.i(TAG, "linked with a computer")
    }

    /** Nothing more is expected; this returns when the computer closes the connection. */
    private fun awaitEnd(socket: Socket, wire: DeskWire) {
        socket.soTimeout = DECISION_MS
        wire.read()
    }

    private fun connect(context: Context, socket: Socket, wire: DeskWire, first: JSONObject) {
        val desk = DeskStore.find(context, first.optString("pairId")) ?: return refuse(wire, "unknown")
        val key = DeskCrypto.decode(desk.key, 32) ?: return refuse(wire, "unknown")
        val computer = DeskCrypto.decode(first.optString("nonce"), DeskCrypto.NONCE_BYTES) ?: return refuse(wire, "mismatch")
        val phone = DeskCrypto.random(DeskCrypto.NONCE_BYTES)
        wire.send(
            JSONObject().put("nonce", DeskCrypto.encode(phone))
                .put("mac", DeskCrypto.encode(DeskCrypto.proof(key, "phone", computer, phone))).toString(),
        )
        val proof = DeskCrypto.decode(JSONObject(wire.read()?.text ?: return).optString("mac"), 32)
        if (proof == null || !DeskCrypto.same(proof, DeskCrypto.proof(key, "computer", computer, phone))) return refuse(wire, "mismatch")
        app = context
        socket.soTimeout = SILENCE_MS
        noticeSilence(socket)
        val session = DeskSession(desk.pairId, wire, key, computer, phone) { socket.close() }
        sessions.put(desk.pairId, session)?.close()
        publish()
        DeskSound.watch(context)
        TvCompanionService.serveComputer(context)
        Log.i(TAG, "a computer connected")
        work { DeskSongs.refresh(session) }
        try {
            session.run(DeskAnswers(context, desk.pairId))
        } catch (ended: IOException) {
            Log.d(TAG, "the connection broke: ${ended.message}")
        } finally {
            if (sessions.remove(desk.pairId, session)) {
                DeskSongs.forget(desk.pairId)
                publish()
                DeskPlayer.gone(desk.pairId)
                Log.i(TAG, "a computer disconnected")
            }
        }
    }

    /** Has the system find out within a minute that the other end of [socket] is gone, without any work of the app. */
    private fun noticeSilence(socket: Socket) {
        socket.keepAlive = true
        runCatching {
            ParcelFileDescriptor.fromSocket(socket).use { handle ->
                val tcp = OsConstants.IPPROTO_TCP
                Os.setsockoptInt(handle.fileDescriptor, tcp, TCP_KEEPIDLE, QUIET_S)
                Os.setsockoptInt(handle.fileDescriptor, tcp, TCP_KEEPINTVL, ASK_EVERY_S)
                Os.setsockoptInt(handle.fileDescriptor, tcp, TCP_KEEPCNT, ASK_TIMES)
                Os.setsockoptInt(handle.fileDescriptor, tcp, OsConstants.TCP_USER_TIMEOUT, (QUIET_S + ASK_EVERY_S * ASK_TIMES) * 1_000)
            }
        }.onFailure { Log.d(TAG, "the connection keeps the system's own limits", it) }
    }

    @Synchronized
    private fun publish() {
        names.value = sessions.keys.toSet()
        val context = app ?: return
        DeskLook.watch(context, active)
        DeskTunes.watch(context, active)
        DeskSetup.watch(context, active)
    }

    /** Ends the link with [desk] on both sides. [told] when the computer itself asked for it. */
    fun unlink(context: Context, desk: LinkedDesk, told: Boolean = false) {
        DeskStore.remove(context, desk.pairId)
        DeskMedia.forget(desk.pairId)
        val session = sessions[desk.pairId]
        TvCast.endComputer(desk.pairId)
        work {
            if (!told) session?.tell("unlinked")
            session?.close()
            TvCompanionService.syncServiceState(context)
        }
    }

    /** What this phone plays changed. Any thread; does nothing without a linked computer. */
    @JvmStatic
    fun playbackChanged() {
        if (DeskStore.flow.value.isNullOrEmpty()) return
        DeskPlayer.changed()
        // The next song can have an effect of its own.
        DeskSound.changed()
    }

    /** The look of the app changed. */
    fun lookChanged() = gather(tellLook, LOOK_MS)

    /** The extensions, their order or their switches changed. */
    fun extensionsChanged() = gather(tellExtensions, LOOK_MS)

    /** The icon, the saved colours or the lyrics settings changed. */
    fun setupChanged() = gather(tellSetup, LOOK_MS)

    /** The listener changed the order of the library. */
    fun orderChanged() = gather(tellOrder, LOOK_MS)

    /** The songs saved on this phone changed. */
    @JvmStatic
    fun songsChanged() = gather(tellSongs)

    /** The listener's songs in Google Drive changed. */
    @JvmStatic
    fun driveChanged() = gather(tellDrive)

    private fun gather(news: Runnable, afterMs: Long = GATHER_MS) {
        if (!active) return
        main.removeCallbacks(news)
        main.postDelayed(news, afterMs)
    }

    /** What the phone's Connect device adds to its version, so the account's computers find it; empty while nothing listens. */
    fun hint(context: Context): String {
        if (!PhoneCompanionServer.isRunning() || TvMode.isTv(context)) return ""
        if (!DeskPairing.expects && DeskStore.all(context).isEmpty()) return ""
        val port = PhoneCompanionServer.boundPort
        val hosts = DeskAddresses.now()
        return if (hosts.isEmpty()) "" else hosts.joinToString(" ", " (link ", ")") { "$it:$port" }
    }
}
