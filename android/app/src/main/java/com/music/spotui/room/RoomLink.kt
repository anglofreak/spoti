/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Transport lifecycle and capability handshake adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/listentogether/ListenTogetherManager.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Decoded wire message delivered by [RoomLink]. */
data class RoomMessage(
    val type: String,
    val payload: Any?,
    val requestId: Long = 0L,
)

/** Callbacks invoked by [RoomLink] for connection and message events. */
interface RoomLinkCallbacks {
    fun onMessage(message: RoomMessage)
    fun onLost()
    suspend fun onReconnected(): Boolean
    fun onFatalClose(code: String)
    fun onMissedFrame()
    fun buildPingExtras(): PingExtras
    fun onPong(pong: PongPayload)
}

/** Optional drift and desync canary fields attached to outbound pings. */
data class PingExtras(
    val hasPosition: Boolean = false,
    val trackId: String? = null,
    val position: Long = 0L,
    val capturedAtServerTime: Long = 0L,
    val hasStateHash: Boolean = false,
    val stateHash: Long = 0L,
)

/** Default WebSocket transport backed by OkHttp (no extra dependency, binary frames only). */
class OkHttpRoomTransport(
    private val client: OkHttpClient = defaultClient(),
) : RoomTransport {
    @Volatile
    private var socket: WebSocket? = null

    override fun connect(url: String, listener: RoomTransport.Listener) {
        close(1000, "")
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (socket === webSocket) listener.onOpen()
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (socket === webSocket) listener.onMessage(bytes.toByteArray())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (socket === webSocket) listener.onClosing(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (socket === webSocket) listener.onClosed(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (socket === webSocket) listener.onFailure(t, response?.code)
                }
            },
        )
    }

    override fun send(bytes: ByteArray): Boolean = socket?.send(bytes.toByteString()) == true

    override fun close(code: Int, reason: String) {
        val current = socket
        socket = null
        try {
            current?.close(code, reason)
        } catch (_: Exception) {
        }
    }

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * Manages the WebSocket connection to the Listen together server: binary framing, capability
 * negotiation, ping/pong clock sync, request correlation, and reconnect backoff.
 * What the socket's thread reports is handled in [scope], one after the other: the room changes the
 * player, which belongs to the main thread.
 * Never logs room codes, display names, or session tokens.
 */
class RoomLink(
    private val address: String,
    private val scope: CoroutineScope,
    private val callbacks: RoomLinkCallbacks,
    private val transportFactory: () -> RoomTransport = { OkHttpRoomTransport() },
    private val clientVersion: String = "spotishit",
    private val guestOnly: Boolean = false,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val random: () -> Double = { Math.random() },
) {
    val clock = RoomClock(nowMs)
    val codec = RoomCodec(compressionEnabled = false)

    @Volatile
    var features: Set<String> = emptySet()
        private set

    @Volatile
    var canHost: Boolean = true
        private set

    @Volatile
    var keepAlive: Boolean = false

    @Volatile
    var isOpen: Boolean = false
        private set

    private val lock = Any()
    private var transport: RoomTransport? = null
    private var generation = 0L
    private var closed = false
    private val nextRequestId = AtomicLong(0L)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<RoomMessage>>()
    private var pingJob: Job? = null
    private var pongTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var pingSequence = 0L
    private var lastPingSentAt = 0L
    private var fastPingsRemaining = 0
    private var lostAtMs: Long? = null
    private var reconnectAttempt = 0
    private var restartDelayMs: Long? = null
    private var lastErrorCode: String? = null

    /** Opens the WebSocket and completes the capability handshake. Returns "" on success or an error code. */
    suspend fun connect(): String {
        val gen: Long
        val ws: RoomTransport
        synchronized(lock) {
            if (closed) return "closed"
            if (isOpen) return ""
            dropLocked()
            gen = ++generation
            lastErrorCode = null
            ws = transportFactory()
            transport = ws
        }
        val opened = CompletableDeferred<String>()
        ws.connect(
            address,
            object : RoomTransport.Listener {
                override fun onOpen() {
                    if (isCurrent(gen)) opened.complete("")
                }

                override fun onMessage(bytes: ByteArray) {
                    if (!isCurrent(gen)) return
                    val receivedAt = nowMs()
                    val message = decode(bytes)
                    scope.launch { if (message == null) callbacks.onMissedFrame() else handleMessage(gen, message, receivedAt) }
                }

                override fun onClosing(code: Int, reason: String) {
                    if (isCurrent(gen)) {
                        ws.close(code, reason)
                    }
                }

                override fun onClosed(code: Int, reason: String) {
                    scope.launch { handleDisconnect(gen, code, opened) }
                }

                override fun onFailure(error: Throwable, httpCode: Int?) {
                    val code = when (httpCode) {
                        429 -> "rate_limited"
                        503 -> "unavailable"
                        else -> "unreachable"
                    }
                    synchronized(lock) {
                        if (lastErrorCode == null) lastErrorCode = code
                    }
                    scope.launch { handleDisconnect(gen, 0, opened) }
                }
            },
        )
        val openResult = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { opened.await() } ?: "unreachable"
        if (openResult.isNotEmpty() || !isCurrent(gen)) {
            synchronized(lock) { if (isCurrent(gen)) dropLocked() }
            return openResult.ifEmpty { "unreachable" }
        }
        val hello = askRaw(
            gen,
            MessageTypes.CLIENT_CAPABILITIES,
            ClientCapabilities(
                supportsProtobuf = true,
                supportsCompression = true,
                clientVersion = clientVersion,
                features = ProtocolFeatures.supported,
                protocol = RoomRules.PROTOCOL_VERSION,
                guestOnly = guestOnly,
            ),
        )
        if (!isCurrent(gen)) return "unreachable"
        if (hello.type != MessageTypes.SERVER_CAPABILITIES || hello.payload !is ServerCapabilities) {
            val code = errorCodeOf(hello).ifEmpty { "unreachable" }
            synchronized(lock) { if (isCurrent(gen)) dropLocked() }
            return code
        }
        val serverCaps = hello.payload
        features = serverCaps.features.toSet()
        canHost = serverCaps.canHost
        codec.compressionEnabled = serverCaps.supportsCompression
        isOpen = true
        clock.renew()
        startPings(gen)
        return ""
    }

    /** Sends a fire-and-forget message (requestId 0). */
    fun send(msgType: String, payload: Any? = null, requestId: Long = 0L): Boolean {
        val ws = synchronized(lock) { if (!isOpen) return false else transport } ?: return false
        return try {
            val frame = codec.encode(msgType, payload, requestId)
            ws.send(frame)
        } catch (_: Exception) {
            false
        }
    }

    /** Sends a correlated request and awaits its direct response or error. */
    suspend fun ask(msgType: String, payload: Any? = null): RoomMessage {
        val gen = synchronized(lock) {
            if (!isOpen) return RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
            generation
        }
        return askRaw(gen, msgType, payload)
    }

    /** Triggers an immediate reconnect attempt or fast clock refresh when network returns. */
    fun checkNow() {
        val gen = synchronized(lock) {
            if (closed) return
            if (isOpen) {
                fastPingsRemaining = RoomRules.PING_FAST_COUNT
                generation
            } else {
                if (keepAlive && transport == null) {
                    reconnectJob?.cancel()
                    reconnectJob = scope.launch { retryConnect() }
                }
                return
            }
        }
        sendPing(gen)
    }

    /** Permanently closes this link without reconnecting. */
    fun close() {
        synchronized(lock) {
            closed = true
            keepAlive = false
            reconnectJob?.cancel()
            reconnectJob = null
            dropLocked()
        }
    }

    private suspend fun askRaw(gen: Long, msgType: String, payload: Any?): RoomMessage {
        val ws = synchronized(lock) {
            if (!isCurrent(gen)) return RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
            transport
        } ?: return RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
        val reqId = nextRequestId.incrementAndGet()
        val deferred = CompletableDeferred<RoomMessage>()
        pending[reqId] = deferred
        val sent = try {
            ws.send(codec.encode(msgType, payload, reqId))
        } catch (_: Exception) {
            false
        }
        if (!sent) {
            pending.remove(reqId)
            return RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
        }
        val answer = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { deferred.await() }
        if (answer != null) return answer
        pending.remove(reqId)
        return RoomMessage(MessageTypes.ERROR, ErrorPayload("no_answer", ""))
    }

    /** The message in [bytes], or null when it is damaged. */
    private fun decode(bytes: ByteArray): RoomMessage? = try {
        val env = codec.decodeEnvelope(bytes)
        RoomMessage(env.type, codec.decodePayload(env.type, env.payload), env.requestId)
    } catch (_: Exception) {
        safeLog("ignored malformed room frame")
        null
    }

    private fun handleMessage(gen: Long, message: RoomMessage, receivedAt: Long) {
        if (!isCurrent(gen)) return
        val (type, payload, requestId) = message
        if (type !in knownMessageTypes) return
        if (type == MessageTypes.PONG && payload is PongPayload) {
            handlePong(payload, receivedAt)
            return
        }
        if (type == MessageTypes.SERVER_RESTARTING && payload is ServerRestartingPayload) {
            val eta = payload.etaMs.coerceIn(0L, RoomRules.RECONNECT_MAX_DELAY_MS)
            val jitter = (random().coerceIn(0.0, 1.0) * RESTART_JITTER_MS).toLong()
            synchronized(lock) { restartDelayMs = eta + jitter }
        }
        if (type == MessageTypes.ERROR && payload is ErrorPayload) {
            synchronized(lock) { lastErrorCode = payload.code }
        }
        if (type != MessageTypes.ACK && type != MessageTypes.SERVER_CAPABILITIES) {
            callbacks.onMessage(message)
        }
        if (requestId != 0L) {
            pending.remove(requestId)?.complete(message)
        }
    }

    private fun handleDisconnect(gen: Long, closeCode: Int, opened: CompletableDeferred<String>) {
        val wasOpen: Boolean
        val errCode: String?
        val shouldKeep: Boolean
        synchronized(lock) {
            if (!isCurrent(gen)) return
            wasOpen = isOpen
            errCode = lastErrorCode
            shouldKeep = keepAlive && !closed
            dropLocked()
        }
        if (!opened.isCompleted) {
            opened.complete(errCode ?: "unreachable")
        }
        if (!wasOpen) return
        if (closeCode == CLOSE_BLOCKED || closeCode == CLOSE_REPLACED) {
            synchronized(lock) {
                closed = true
                keepAlive = false
            }
            val fatalCode = if (closeCode == CLOSE_REPLACED) "replaced" else (errCode ?: "blocked_client")
            callbacks.onFatalClose(fatalCode)
            return
        }
        synchronized(lock) {
            if (lostAtMs == null) lostAtMs = nowMs()
        }
        callbacks.onLost()
        if (shouldKeep) scheduleReconnect()
    }

    private fun scheduleReconnect() {
        val delayMs = synchronized(lock) {
            if (closed || !keepAlive) return
            val planned = restartDelayMs
            restartDelayMs = null
            if (planned != null) {
                planned
            } else {
                reconnectAttempt++
                val disconnectedFor = nowMs() - (lostAtMs ?: nowMs())
                RoomRules.reconnectDelayMs(reconnectAttempt, disconnectedFor, random())
            }
        }
        synchronized(lock) {
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(delayMs.coerceAtLeast(1L))
                retryConnect()
            }
        }
    }

    private suspend fun retryConnect() {
        synchronized(lock) {
            if (closed || !keepAlive || isOpen) return
        }
        val why = connect()
        if (synchronized(lock) { closed }) return
        if (why == "client_too_old" || why == "blocked_client") {
            synchronized(lock) {
                closed = true
                keepAlive = false
            }
            callbacks.onFatalClose(why)
            return
        }
        val restored = why.isEmpty() && callbacks.onReconnected()
        synchronized(lock) {
            if (closed || !keepAlive) return
            if (restored) {
                lostAtMs = null
                reconnectAttempt = 0
                return
            }
            if (why.isEmpty()) dropLocked()
        }
        scheduleReconnect()
    }

    private fun startPings(gen: Long) {
        synchronized(lock) {
            fastPingsRemaining = RoomRules.PING_FAST_COUNT
            pingJob?.cancel()
            pingJob = scope.launch {
                while (isCurrent(gen) && isOpen) {
                    sendPing(gen)
                    val waitMs = synchronized(lock) {
                        if (fastPingsRemaining > 0) {
                            fastPingsRemaining--
                            RoomRules.PING_FAST_INTERVAL_MS
                        } else {
                            RoomRules.PING_NORMAL_INTERVAL_MS
                        }
                    }
                    delay(waitMs)
                }
            }
        }
    }

    private fun sendPing(gen: Long) {
        if (!isCurrent(gen) || !isOpen) return
        val seq = synchronized(lock) { ++pingSequence }
        val sentAt = nowMs()
        synchronized(lock) { lastPingSentAt = sentAt }
        val extras = callbacks.buildPingExtras()
        val payload = PingPayload(
            clientTime = sentAt,
            sequence = seq,
            hasPosition = extras.hasPosition,
            trackId = extras.trackId,
            position = extras.position,
            positionCapturedAtServerTime = extras.capturedAtServerTime,
            hasStateHash = extras.hasStateHash,
            stateHash = extras.stateHash,
        )
        send(MessageTypes.PING, payload)
        synchronized(lock) {
            if (pongTimeoutJob == null || pongTimeoutJob?.isActive != true) {
                pongTimeoutJob = scope.launch {
                    delay(REQUEST_TIMEOUT_MS)
                    val stale = synchronized(lock) { isCurrent(gen) && isOpen }
                    if (stale) {
                        handleDisconnect(gen, 0, CompletableDeferred(""))
                    }
                }
            }
        }
    }

    private fun handlePong(pong: PongPayload, receivedAt: Long) {
        val matchesSeq = synchronized(lock) {
            pongTimeoutJob?.cancel()
            pongTimeoutJob = null
            pong.sequence == pingSequence
        }
        if (matchesSeq) {
            clock.recordSample(lastPingSentAt, pong.serverReceiveTime, pong.serverSendTime, receivedAt)
        }
        callbacks.onPong(pong)
    }

    private fun dropLocked() {
        isOpen = false
        pingJob?.cancel()
        pingJob = null
        pongTimeoutJob?.cancel()
        pongTimeoutJob = null
        val ws = transport
        transport = null
        val error = RoomMessage(MessageTypes.ERROR, ErrorPayload("not_connected", ""))
        for (key in pending.keys().toList()) {
            pending.remove(key)?.complete(error)
        }
        ws?.close(1000, "")
    }

    private fun isCurrent(gen: Long): Boolean = synchronized(lock) { !closed && generation == gen }

    private fun safeLog(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: Throwable) {
            // Plain JVM unit tests have no android.util.Log implementation.
        }
    }

    companion object {
        private const val TAG = "RoomLink"
        private const val REQUEST_TIMEOUT_MS = 10_000L
        private const val RESTART_JITTER_MS = 3_000L
        private const val CLOSE_BLOCKED = 1008
        private const val CLOSE_REPLACED = 4001

        fun errorCodeOf(message: RoomMessage): String =
            if (message.type == MessageTypes.ERROR && message.payload is ErrorPayload) {
                message.payload.code.ifEmpty { "failed" }
            } else {
                ""
            }

        fun retryAfterOf(message: RoomMessage): Long =
            if (message.type == MessageTypes.ERROR && message.payload is ErrorPayload) {
                message.payload.retryAfterMs.coerceIn(0L, RoomRules.MAX_RETRY_AFTER_MS)
            } else {
                0L
            }
    }
}
