package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.domain.RadioAlertOutput
import com.github.devapro.pttdroid.domain.RadioAlertPatterns
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class DesktopRadioAlertOutput:RadioAlertOutput {
    override suspend fun tone(tone:Int,volume:Int)=withContext(Dispatchers.IO) {
        if(volume<=0)return@withContext
        val pcm=RadioAlertPatterns.pcm(tone,volume)
        val clip=runCatching { AudioSystem.getClip() }.getOrNull() ?: return@withContext
        try {
            clip.open(AudioFormat(16000f,16,1,true,false),pcm,0,pcm.size)
            clip.start();delay(pcm.size/32L+100)
        } finally { clip.close() }
    }
}
