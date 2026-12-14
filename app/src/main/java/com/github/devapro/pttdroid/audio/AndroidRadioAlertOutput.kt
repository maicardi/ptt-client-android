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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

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
    override suspend fun tone(tone:Int,volume:Int):Unit=withContext(Dispatchers.IO) {
        if(volume<=0)return@withContext
        val pcm=RadioAlertPatterns.pcm(tone,volume)
        val track=AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size).setTransferMode(AudioTrack.MODE_STATIC).build()
        try {
            // Static tracks start in STATE_NO_STATIC_DATA until the first successful write.
            check(track.state==AudioTrack.STATE_NO_STATIC_DATA || track.state==AudioTrack.STATE_INITIALIZED) { "Call tone track unavailable: ${track.state}" }
            val written=track.write(pcm,0,pcm.size)
            check(written==pcm.size && track.state==AudioTrack.STATE_INITIALIZED) { "Call tone write failed: $written / ${pcm.size}, state=${track.state}" }
            check(track.setVolume(1f)==AudioTrack.SUCCESS)
            track.play()
            check(withTimeoutOrNull(pcm.size/32L+2000) {
                while(track.playbackHeadPosition.toLong()<pcm.size/2L) delay(20)
                true
            }==true) { "Call tone playback did not reach the last sample" }
            Timber.d("Call tone %d played %d frames",tone,track.playbackHeadPosition)
        } finally { runCatching { track.stop() };track.release() }
    }
}
