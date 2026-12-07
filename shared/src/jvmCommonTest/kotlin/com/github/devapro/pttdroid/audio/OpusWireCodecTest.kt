package com.github.devapro.pttdroid.audio

import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OpusWireCodecTest {
    @Test
    fun `Opus round trip preserves frame duration and reduces payload`() {
        val codec = assertNotNull(createOpusWireCodec())
        val pcm = ByteArray(AudioConfig.FRAME_BYTES)
        for (i in 0 until pcm.size / 2) {
            val value = (sin(2 * kotlin.math.PI * 440 * i / 16000) * 8000).toInt()
            pcm[2*i] = value.toByte()
            pcm[2*i+1] = (value shr 8).toByte()
        }
        val downlink = OpusDownlink(assertNotNull(createOpusWireCodec()))
        var total = 0
        repeat(25) {
            val packet = codec.encode(pcm)
            total += packet.size
            val decoded = assertNotNull(downlink.decode(byteArrayOf(1, 0, 0, 0, 1) + packet))
            assertEquals(AudioConfig.FRAME_BYTES, decoded.size)
        }
        assertTrue(total < 25 * AudioConfig.FRAME_BYTES / 3)
        assertNull(downlink.decode(byteArrayOf(9, 0, 0, 0, 1, 1)))
        assertNull(downlink.decode(byteArrayOf(0, 0, 0, 0, 1, 1)))
        assertTrue(pcm.contentEquals(assertNotNull(downlink.decode(byteArrayOf(0, 0, 0, 0, 2) + pcm))))
        codec.resetEncoder()
        assertEquals(AudioConfig.FRAME_BYTES, assertNotNull(downlink.decode(byteArrayOf(1, 0, 0, 0, 3) + codec.encode(pcm))).size)
    }
}
