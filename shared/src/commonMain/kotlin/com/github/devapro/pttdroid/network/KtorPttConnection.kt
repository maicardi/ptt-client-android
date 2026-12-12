package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.audio.OpusWireCodec
import com.github.devapro.pttdroid.audio.OpusDownlink
import com.github.devapro.pttdroid.audio.createOpusWireCodec
import com.github.devapro.pttdroid.network.protocol.Floor
import com.github.devapro.pttdroid.network.protocol.ClientMessage
import com.github.devapro.pttdroid.network.protocol.ProtocolError
import com.github.devapro.pttdroid.network.protocol.Welcome
import com.github.devapro.pttdroid.network.protocol.ServerMessage
import com.github.devapro.pttdroid.network.protocol.decodeServerMessage
import com.github.devapro.pttdroid.network.protocol.encode
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/**
 * Ktor-based transport. Replaces the old `org.java-websocket` client, which the README had
 * flagged as a TODO and which also drove audio playback directly from its callbacks.
 *
 * Lives in commonMain: the actual HTTP client construction — engine, TLS pinning — sits behind
 * [createPttHttpClient], an `expect` whose only `actual` today is jvmCommonMain's OkHttp-backed
 * one (see `PttHttpClient.jvm.kt`).
 */
class KtorPttConnection : PttConnection {

    private val _events = MutableSharedFlow<ConnectionEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<ConnectionEvent> = _events.asSharedFlow()

    private val diagnostics = MutableStateFlow(AudioDiagnostics())
    override val audioDiagnostics = diagnostics
    private val sessionLock = Mutex()
    private var session: DefaultClientWebSocketSession? = null
    private var wireCodec: OpusWireCodec? = null
    private var version2 = false
    private var txFloor: Floor? = null

    /**
     * The client is rebuilt only when the trust settings change, not per connection.
     *
     * The TLS stack is baked into the engine, so a pin change needs a new client — but a
     * reconnect loop that discarded the connection pool on every attempt would also discard
     * every keep-alive and retry from scratch.
     */
    private val clientLock = Mutex()
    private var client: HttpClient? = null
    private var clientProfile: String? = null

    override suspend fun connect(endpoint: PttEndpoint) {
        val http = try {
            clientFor(endpoint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PttLog.w(e) { "Could not build the TLS client" }
            _events.emit(ConnectionEvent.Disconnected(reason = e.message, cause = e))
            return
        }

        var denied: String? = null
        val codec = createOpusWireCodec()
        val downlink = codec?.let { OpusDownlink(it) }
        var negotiatedV2 = false
        try {
            http.webSocket(
                urlString = endpoint.url,
                request = {
                    if (codec != null) { header("X-PTT-Protocol", "2"); header("X-PTT-Reliable-Opus","1") }
                    if(endpoint.url.startsWith("wss://ptt.0lim.it/") && !endpoint.receiveOnly)
                        header("X-PTT-Reliable-Group","1")
                    if (endpoint.ignoreSameName) header("X-PTT-Ignore-Same-Name", "1")
                    if (endpoint.receiveOnly) header("X-PTT-Receive-Only", "1")
                    if (endpoint.accessToken.isNotEmpty()) {
                        header(PttEndpoint.TOKEN_HEADER, endpoint.accessToken)
                    }
                    if (endpoint.isSecure && endpoint.channelPin.isNotEmpty()) header("X-PTT-Channel-Pin", endpoint.channelPin)
                },
            ) {
                sessionLock.withLock {
                    session = this
                    wireCodec = codec
                    version2 = false
                    txFloor = null
                }
                var welcomed = false
                var mutedFloor = false
                try {
                    for (frame in incoming) {
                        when (frame) {
                            is Frame.Binary -> if (welcomed) {
                                if (mutedFloor) continue
                                val bytes = frame.readBytes()
                                val pcm = if (!negotiatedV2) bytes else try {
                                    downlink?.decode(bytes)
                                } catch (e: Exception) {
                                    PttLog.d { "Invalid v2 audio packet" }
                                    null
                                }
                                if (pcm != null) {
                                    diagnostics.update { it.copy(rxBytes = it.rxBytes + bytes.size - if (negotiatedV2) 5 else 0, rxPcmBytes = it.rxPcmBytes + pcm.size) }
                                    _events.emit(ConnectionEvent.Audio(pcm))
                                }
                            } else Unit
                            is Frame.Text -> {
                                val message = parseControl(frame.readText()) ?: continue
                                if (message is ProtocolError && (message.code.startsWith("channel_pin_") || message.code == "channel_disabled" || message.code == "unauthorized")) {
                                    denied = message.code
                                }
                                if (message is Welcome && !welcomed) {
                                    negotiatedV2 = message.protocolVersion == 2 && codec != null
                                    sessionLock.withLock {
                                        if (session === this@webSocket) version2 = negotiatedV2
                                    }
                                    welcomed = true
                                    _events.emit(ConnectionEvent.Connected)
                                }
                                if (message is Floor) mutedFloor = endpoint.ignoreSameName && !message.isSelf && message.holderId != null && message.holderName?.trim()?.equals(endpoint.displayName, ignoreCase = true) == true
                                if (message is Floor && negotiatedV2) {
                                    sessionLock.withLock {
                                        if (session === this@webSocket) {
                                            val previous = txFloor
                                            txFloor = message.takeIf { it.isSelf }
                                            if (message.isSelf && (previous?.streamId != message.streamId || previous?.encoding != message.encoding)) {
                                                codec?.resetEncoder()
                                            }
                                        }
                                    }
                                }
                                _events.emit(ConnectionEvent.Control(message))
                            }
                            else -> Unit
                        }
                    }
                } finally {
                    clearSession(this)
                }
            }
            _events.emit(ConnectionEvent.Disconnected(reason = denied ?: "closed"))
            denied?.let { throw ChannelAccessException(it) }
        } catch (e: ChannelAccessException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The old client logged errors and did nothing — the reconnect call was commented
            // out — so a refused connection never recovered. Surface it instead.
            denied?.let {
                _events.emit(ConnectionEvent.Disconnected(reason = it))
                throw ChannelAccessException(it)
            }
            PttLog.w(e) { "WebSocket connect failed" }
            _events.emit(ConnectionEvent.Disconnected(reason = describe(e), cause = e))
        }
    }

    /**
     * Forgets the current session, cancellation or not.
     *
     * [Mutex.withLock] suspends, and suspending in an already-cancelled coroutine throws before
     * the body runs — which is exactly the path a torn-down session takes. Without
     * [NonCancellable] the reference would survive its own socket, and the next [sendAudio]
     * would write into a dead one instead of reporting that there is nowhere to write.
     */
    private suspend fun clearSession(expected: DefaultClientWebSocketSession) = withContext(NonCancellable) {
        // A previous connection's finally may run after a new socket has been installed.
        sessionLock.withLock {
            if (session === expected) {
                session = null
                wireCodec = null
                txFloor = null
                version2 = false
            }
        }
    }

    /**
     * A failed handshake reaches the user as a banner, so it has to say what to do about it.
     * "Certificate fingerprint does not match" is actionable; the SSLHandshakeException that
     * wraps it is not. [describePlatformCause] recognizes the platform's own exception types
     * (`CertificateException` on the JVM); this walk of the cause chain is itself
     * platform-independent.
     */
    private fun describe(e: Throwable): String? {
        var cause: Throwable? = e
        while (cause != null) {
            val platform = describePlatformCause(cause)
            if (platform != null) return platform
            cause = cause.cause.takeIf { it !== cause }
        }
        return e.message
    }

    private suspend fun clientFor(endpoint: PttEndpoint): HttpClient = clientLock.withLock {
        val existing = client
        if (existing != null && clientProfile == endpoint.trustProfile) return@withLock existing

        existing?.close()
        val created = createPttHttpClient(endpoint)
        client = created
        clientProfile = endpoint.trustProfile
        created
    }

    private fun parseControl(text: String): ServerMessage? {
        val message = try {
            decodeServerMessage(text)
        } catch (e: SerializationException) {
            PttLog.w(e) { "Unparseable control message: ${text.take(200)}" }
            return null
        }
        return message
    }

    override suspend fun disconnect() {
        val active = sessionLock.withLock {
            session.also { session = null; wireCodec = null; txFloor = null; version2 = false }
        }
        runCatching { active?.close() }
            .onFailure { PttLog.d { "Close failed: $it" } }
    }

    override suspend fun send(message: ClientMessage): Boolean {
        val active = sessionLock.withLock { session } ?: return false
        return runCatching { active.send(Frame.Text(message.encode())); true }
            .getOrElse {
                PttLog.d { "Control send failed: $it" }
                false
            }
    }

    override suspend fun sendAudio(pcm: ByteArray): Boolean {
        val (active, payload) = try {
            sessionLock.withLock {
                val socket = session ?: return false
                val bytes = if (!version2) pcm else when (txFloor?.encoding) {
                    "opus" -> wireCodec?.encode(pcm) ?: return false
                    "pcm16le" -> pcm
                    else -> return false
                }
                socket to bytes
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PttLog.w(e) { "Opus encoding failed" }
            return false
        }
        return runCatching { active.send(Frame.Binary(true, payload)); diagnostics.update { it.copy(txBytes = it.txBytes + payload.size, txPcmBytes = it.txPcmBytes + pcm.size) }; true }
            .getOrElse {
                if (it !is ClosedReceiveChannelException) {
                    PttLog.d { "Audio send failed: $it" }
                }
                false
            }
    }

    override suspend fun sendOpusPacket(packet: ByteArray): Boolean {
        require(packet.size in 1..1275)
        val active=sessionLock.withLock {
            if(version2 && txFloor?.encoding=="opus") session else null
        } ?: return false
        return try {
            active.send(Frame.Binary(true,packet))
            diagnostics.update { it.copy(txBytes=it.txBytes+packet.size,txPcmBytes=it.txPcmBytes+1280) }
            true
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { PttLog.d { "Opus packet send failed" }; false }
    }

    fun shutdown() {
        client?.close()
        client = null
        clientProfile = null
    }
}
