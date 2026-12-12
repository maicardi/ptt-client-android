package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.audio.createOpusWireCodec
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile

internal const val PCM_CODEC = "pcm16le"
internal const val OPUS_CODEC = "opus"
internal const val DELIVERY_OPUS_HEADER = "X-PTT-Delivery-Opus"

/** One canonical length-prefixed 40 ms packet. Encoder/decoder state belongs to one message. */
internal object DeliveryOpus {
    const val FRAME_BYTES = 1280
    const val FRAME_MS = 40
    const val MAX_PACKET = 1275
    class Encoder {
        private val codec = requireNotNull(createOpusWireCodec())
        fun encode(pcm: ByteArray): ByteArray = codec.encode(pcm)
    }
    class Decoder {
        private val codec = requireNotNull(createOpusWireCodec())
        fun decode(packet: ByteArray): ByteArray = codec.decode(packet)
    }
    fun frame(packet: ByteArray): ByteArray {
        require(packet.size in 1..MAX_PACKET)
        return byteArrayOf((packet.size ushr 8).toByte(), packet.size.toByte()) + packet
    }
    fun packets(bytes: ByteArray): Sequence<ByteArray> = sequence {
        require(bytes.isNotEmpty())
        var pos = 0
        var count = 0
        while (pos < bytes.size) {
            require(bytes.size - pos >= 2 && ++count <= 90000)
            val n = ((bytes[pos].toInt() and 255) shl 8) or (bytes[pos + 1].toInt() and 255)
            pos += 2
            require(n in 1..MAX_PACKET && n <= bytes.size - pos)
            yield(bytes.copyOfRange(pos, pos + n))
            pos += n
        }
    }
    fun pcm(bytes: ByteArray, codec: String): ByteArray {
        if(codec == PCM_CODEC) { require(bytes.isNotEmpty() && bytes.size % 2 == 0); return bytes }
        require(codec == OPUS_CODEC)
        val decoder = Decoder()
        val out = ByteArrayOutputStream()
        for(packet in packets(bytes)) out.write(decoder.decode(packet))
        return out.toByteArray()
    }
    /** Called with the file positioned after metadata. Interrupted recovery truncates only an
     * incomplete final frame, not complete packets or a malformed length prefix. */
    fun scan(file: RandomAccessFile, maxDurationMs: Long, recover: Boolean = false): Long {
        var count = 0L
        while(file.filePointer < file.length()) {
            val start = file.filePointer
            if(file.length() - start < 2) {
                check(recover); file.setLength(start); break
            }
            val n = file.readUnsignedShort()
            require(n in 1..MAX_PACKET)
            if(file.length() - file.filePointer < n) {
                check(recover); file.setLength(start); break
            }
            require(++count * FRAME_MS <= maxDurationMs)
            file.seek(file.filePointer + n)
        }
        return count * FRAME_MS
    }
}
