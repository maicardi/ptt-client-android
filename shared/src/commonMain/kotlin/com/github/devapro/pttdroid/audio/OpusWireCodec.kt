package com.github.devapro.pttdroid.audio

/** Only the network boundary uses this codec; all controller and history buffers remain PCM. */
internal interface OpusWireCodec {
    fun encode(pcm: ByteArray): ByteArray
    fun decode(packet: ByteArray): ByteArray
    fun resetEncoder()
    fun resetDecoder()
}

/** Null on platforms without an Opus implementation; those connections remain protocol v1. */
internal expect fun createOpusWireCodec(): OpusWireCodec?

/** Decoder state belongs to this socket, and is reset at every new server talk burst. */
internal class OpusDownlink(private val codec: OpusWireCodec) {
    private var streamId: Int? = null

    fun decode(frame: ByteArray): ByteArray? {
        if (frame.size <= 5) return null
        val id = (1..4).fold(0) { n, i -> (n shl 8) or (frame[i].toInt() and 255) }
        val payload = frame.copyOfRange(5, frame.size)
        return when (frame[0].toInt()) {
            0 -> payload.takeIf { it.size <= AudioConfig.MAX_FRAME_BYTES && it.size % 2 == 0 }
            1 -> {
                if (payload.size > 1275) return null
                if (streamId != id) {
                    codec.resetDecoder()
                    streamId = id
                }
                codec.decode(payload).takeIf { it.size == AudioConfig.FRAME_BYTES }
            }
            else -> null
        }
    }
}
