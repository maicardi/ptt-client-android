package com.github.devapro.pttdroid.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.github.devapro.pttdroid.domain.RadioAlertOutput
import com.github.devapro.pttdroid.domain.RadioAlertPatterns
import kotlinx.coroutines.delay

/** Local notifications deliberately independent of the radio's voice playback. */
class AndroidRadioAlertOutput(context:Context):RadioAlertOutput {
    @Suppress("DEPRECATION")
    private val vibrator:Vibrator? = if(Build.VERSION.SDK_INT>=31)
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    override val vibrationAvailable get()=vibrator?.hasVibrator()==true
    @Suppress("DEPRECATION")
    override fun vibrate(pattern:Int) {
        if(!vibrationAvailable)return
        runCatching {
            val waveform=RadioAlertPatterns.waveform(pattern)
            if(Build.VERSION.SDK_INT>=26)vibrator?.vibrate(VibrationEffect.createWaveform(waveform,-1),AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
            else vibrator?.vibrate(waveform,-1,AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }
    override suspend fun tone(tone:Int,volume:Int) {
        if(volume<=0)return
        val pcm=RadioAlertPatterns.pcm(tone,volume)
        val track=runCatching { AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size).setTransferMode(AudioTrack.MODE_STATIC).build() }.getOrNull() ?: return
        try {
            if(track.state==AudioTrack.STATE_INITIALIZED && track.write(pcm,0,pcm.size)==pcm.size){
                track.play();delay(pcm.size/32L+100)
            }
        } finally { runCatching { track.stop() };track.release() }
    }
}
