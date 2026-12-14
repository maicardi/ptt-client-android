package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.domain.RadioAlertOutput
import com.github.devapro.pttdroid.domain.RadioAlertPatterns
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DesktopRadioAlertOutput:RadioAlertOutput {
    override suspend fun tone(tone:Int,volume:Int)=withContext(Dispatchers.IO) {
        if(volume<=0)return@withContext
        val pcm=RadioAlertPatterns.pcm(tone,volume)
        val clip=AudioSystem.getClip()
        try {
            clip.open(AudioFormat(16000f,16,1,true,false),pcm,0,pcm.size)
            clip.start()
            check(withTimeoutOrNull(pcm.size/32L+2000) {
                while(clip.framePosition<clip.frameLength)delay(20)
                true
            }==true) { "Call tone playback did not reach the last sample" }
        } finally { clip.close() }
    }
}
