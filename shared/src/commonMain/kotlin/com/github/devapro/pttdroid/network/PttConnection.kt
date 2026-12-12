package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.network.protocol.ClientMessage
import com.github.devapro.pttdroid.network.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Something that happened on the transport, as opposed to a protocol-level message. */
sealed interface ConnectionEvent {
    data object Connected : ConnectionEvent

    data class Disconnected(val reason: String?, val cause: Throwable? = null) : ConnectionEvent

    data class Control(val message: ServerMessage) : ConnectionEvent

    data class Audio(val pcm: ByteArray) : ConnectionEvent {
        // ByteArray needs structural equality spelled out.
        override fun equals(other: Any?): Boolean =
            this === other || (other is Audio && pcm.contentEquals(other.pcm))

        override fun hashCode(): Int = pcm.contentHashCode()
    }
}

/**
 * Transport abstraction over the PTT WebSocket.
 *
 * Exists so the domain layer can be exercised with a fake — the previous concrete
 * `PTTWebSocketConnection` was wired directly into DI and could not be substituted in a test.
 */
data class AudioDiagnostics(val txBytes: Long = 0, val rxBytes: Long = 0, val txPcmBytes: Long = 0, val rxPcmBytes: Long = 0) {
    val averageKbps: Double get() = if (txPcmBytes + rxPcmBytes == 0L) 0.0 else (txBytes + rxBytes) * 256.0 / (txPcmBytes + rxPcmBytes)
    val savings: Double get() = if (txPcmBytes + rxPcmBytes == 0L) 0.0 else 100.0 * (1.0 - (txBytes + rxBytes).toDouble() / (txPcmBytes + rxPcmBytes))
}
private val emptyAudioDiagnostics = MutableStateFlow(AudioDiagnostics())

interface PttConnection {
    val audioDiagnostics: StateFlow<AudioDiagnostics> get() = emptyAudioDiagnostics

    val events: Flow<ConnectionEvent>

    /** Opens a connection to [endpoint]. Suspends until the socket closes. */
    suspend fun connect(endpoint: PttEndpoint)

    suspend fun disconnect()

    /**
     * Sends one control message as a text frame. Returns false if it could not reach the wire
     * — no live session, or the write failed — so callers that changed state in anticipation of
     * the send (a pending floor request) can roll that state back instead of stranding it.
     */
    suspend fun send(message: ClientMessage): Boolean

    /** Sends one audio frame as a binary frame. Returns false if not currently connected. */
    suspend fun sendAudio(pcm: ByteArray): Boolean

    /** Exact already-encoded packet from the reliable outbox. Never encode it a second time. */
    suspend fun sendOpusPacket(packet: ByteArray): Boolean = false
}
