package com.github.devapro.pttdroid.audio

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Bounded PCM16LE TX gain; the default is byte-identical to native capture.
 * AGC adapts gradually and never boosts near-silence. Peak limiting is applied
 * before conversion, avoiding integer wrap and hard clipping.
 */
class TxAudioProcessor(db:Int, private val agc:Boolean) {
    private val manual=10.0.pow(db.coerceIn(-12,24)/20.0)
    private var adaptive=1.0
    fun process(pcm:ByteArray):ByteArray {
        if(manual==1.0 && !agc) return pcm
        val rms=PcmLevel.rms(pcm)*manual
        if(agc) {
            val target=if(rms<0.003) 1.0 else (0.13/rms).coerceIn(0.5,4.0)
            adaptive+=(target-adaptive)*if(target<adaptive) 0.35 else 0.035
        }
        var peak=0
        for(i in 0 until pcm.size-1 step 2) peak=maxOf(peak,abs(sample(pcm,i)))
        val desired=manual*adaptive
        val gain=if(peak==0) desired else minOf(desired,32112.0/peak)
        if(gain==1.0) return pcm
        val result=pcm.copyOf()
        for(i in 0 until pcm.size-1 step 2) {
            val value=(sample(pcm,i)*gain).roundToInt().coerceIn(-32768,32767)
            result[i]=value.toByte();result[i+1]=(value shr 8).toByte()
        }
        return result
    }
    private fun sample(pcm:ByteArray,i:Int):Int = ((pcm[i+1].toInt() shl 8) or (pcm[i].toInt() and 255)).toShort().toInt()
}
