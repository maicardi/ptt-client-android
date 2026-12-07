package com.github.devapro.pttdroid.audio

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder

internal actual fun createOpusWireCodec(): OpusWireCodec? = JvmOpusWireCodec()

private class JvmOpusWireCodec : OpusWireCodec {
    private var encoder: OpusEncoder? = null
    private var decoder: OpusDecoder? = null
    private val samples = AudioConfig.FRAME_BYTES / AudioConfig.BYTES_PER_SAMPLE

    override fun resetEncoder() { encoder = null }
    override fun resetDecoder() { decoder = null }

    override fun encode(pcm: ByteArray): ByteArray {
        require(pcm.size == AudioConfig.FRAME_BYTES)
        val enc = encoder ?: OpusEncoder(AudioConfig.SAMPLE_RATE_HZ, 1, OpusApplication.OPUS_APPLICATION_VOIP).apply {
            setBitrate(24_000)
            setUseVBR(true)
            setUseConstrainedVBR(false)
            setUseDTX(false)
            setUseInbandFEC(false)
        }.also { encoder = it }
        val input = ShortArray(samples) { i ->
            ((pcm[2*i].toInt() and 255) or (pcm[2*i+1].toInt() shl 8)).toShort()
        }
        val packet = ByteArray(1275)
        val count = enc.encode(input, 0, samples, packet, 0, packet.size)
        require(count in 1..packet.size)
        return packet.copyOf(count)
    }

    override fun decode(packet: ByteArray): ByteArray {
        require(packet.size in 1..1275)
        val dec = decoder ?: OpusDecoder(AudioConfig.SAMPLE_RATE_HZ, 1).also { decoder = it }
        val output = ShortArray(samples)
        val count = dec.decode(packet, 0, packet.size, output, 0, samples, false)
        require(count == samples)
        return ByteArray(count * 2).also { pcm ->
            for (i in 0 until count) {
                val value = output[i].toInt()
                pcm[2*i] = value.toByte()
                pcm[2*i+1] = (value ushr 8).toByte()
            }
        }
    }
}
