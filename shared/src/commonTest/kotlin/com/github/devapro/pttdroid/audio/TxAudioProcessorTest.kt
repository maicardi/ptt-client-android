package com.github.devapro.pttdroid.audio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertContentEquals
class TxAudioProcessorTest {
    private fun pcm(value:Int)=ByteArray(1280).also { for(i in it.indices step 2) { it[i]=value.toByte();it[i+1]=(value shr 8).toByte() } }
    @Test fun defaultsAreByteIdentical() { val raw=pcm(-32768);assertContentEquals(raw,TxAudioProcessor(0,false).process(raw)) }
    @Test fun gainAndPeakLimiterNeverWrap() {
        val raw=pcm(1000)
        assertTrue(PcmLevel.rms(TxAudioProcessor(12,false).process(raw))>PcmLevel.rms(raw)*3.9)
        assertTrue(PcmLevel.rms(TxAudioProcessor(24,false).process(pcm(-32000)))<1.0)
        assertTrue(PcmLevel.rms(TxAudioProcessor(-12,false).process(raw))<PcmLevel.rms(raw)*0.3)
    }
    @Test fun automaticGainDoesNotCreateSoundFromSilence() {
        val proc=TxAudioProcessor(0,true)
        repeat(100) { assertEquals(0.0,PcmLevel.rms(proc.process(pcm(0)))) }
        val raw=pcm(300)
        repeat(100) { proc.process(raw) }
        assertTrue(PcmLevel.rms(proc.process(raw))>PcmLevel.rms(raw))
    }
}
