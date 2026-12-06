package com.github.devapro.pttdroid.audio
import kotlin.math.*
import kotlin.test.*
class FeedbackGuardTest {
    @Test fun stable_tone_is_detected_and_attenuated() {
        val tone=ByteArray(AudioConfig.FRAME_BYTES)
        for (i in 0 until tone.size/2) {
            val v=(12000*sin(2*PI*1000*i/16000)).roundToInt()
            tone[2*i]=v.toByte(); tone[2*i+1]=(v shr 8).toByte()
        }
        val guard=FeedbackGuard()
        assertTrue(guard.inspect(tone).tonal)
        assertFalse(guard.inspect(tone).confirmed)
        var out=tone
        repeat(5) { val found=guard.inspect(tone); assertTrue(found.confirmed); out=guard.suppress(tone,found) }
        assertTrue(PcmLevel.rms(out) < PcmLevel.rms(tone)*0.25)
    }
    @Test fun threshold_and_meter_use_same_scale() {
        for (s in 0..100) assertEquals(s,VoxActivity.sensitivityForDb(VoxActivity.thresholdDb(s).toFloat()))
    }
}
