package com.github.devapro.pttdroid.domain

data class RadioAlertSettings(
    val vibration: Boolean = true,
    val vibrationInDnd: Boolean = true,
    val pattern: Int = 2,
    val tone: Int = 0,
    val toneVolume: Int = 70,
    val toneInDnd: Boolean = false,
    val visual: Boolean = true,
    val muteVibrationInForeground: Boolean = true,
) {
    fun shouldVibrate(call:Boolean, foreground:Boolean, dnd:Boolean):Boolean =
        vibration && (!dnd || vibrationInDnd) && (call || !foreground || !muteVibrationInForeground)
}

object RadioAlertPatterns {
    val vibration = listOf(listOf(150L,150L),listOf(450L,450L),listOf(150L,150L,150L,450L),
        listOf(150L,150L,150L,450L,450L,450L,150L,150L,150L),listOf(150L,450L,150L))
    fun waveform(pattern:Int):LongArray = longArrayOf(0L) + vibration[pattern.coerceIn(0,4)].flatMapIndexed { i,ms ->
        if(i==0) listOf(ms) else listOf(150L,ms)
    }.toLongArray()
    data class Note(val hz:Int,val ms:Int)
    val tones = listOf(
        listOf(Note(660,120),Note(880,120),Note(1100,180)),
        listOf(Note(880,130),Note(880,130)),
        listOf(Note(700,110),Note(1050,110),Note(700,110),Note(1050,110)),
        List(4){Note(1200,80)},
        listOf(Note(850,120),Note(850,120),Note(850,120),Note(850,360)),
        listOf(Note(600,380),Note(600,380))
    )
    fun pcm(tone:Int,volume:Int):ByteArray {
        val notes=tones[tone.coerceIn(0,5)]
        val samples=notes.sumOf { (it.ms+100)*16 }
        val result=ByteArray(samples*2)
        var offset=0
        for(note in notes){
            val n=note.ms*16
            repeat(n){i->
                val fade=minOf(1.0,i/80.0,(n-1-i)/80.0)
                val v=(kotlin.math.sin(2*kotlin.math.PI*note.hz*i/16000)*24000*volume.coerceIn(0,100)/100*fade).toInt()
                result[offset++]=v.toByte();result[offset++]=(v shr 8).toByte()
            }
            offset+=3200
        }
        return result
    }
}

interface RadioAlertOutput {
    val vibrationAvailable:Boolean get()=false
    fun vibrate(pattern:Int) {}
    suspend fun tone(tone:Int,volume:Int) {}
}

object SilentRadioAlertOutput:RadioAlertOutput

data class RadioAlertNotice(val sender:String,val call:Boolean)
