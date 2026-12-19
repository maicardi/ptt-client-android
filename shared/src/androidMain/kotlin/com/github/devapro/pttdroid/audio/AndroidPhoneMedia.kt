@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)
package com.github.devapro.pttdroid.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.github.devapro.pttdroid.domain.PhoneMedia
import com.github.devapro.pttdroid.domain.PhoneMediaFactory
import com.github.devapro.pttdroid.domain.PhoneSignal
import io.ktor.client.webrtc.AndroidWebRtc
import io.ktor.client.webrtc.WebRtcClient
import kotlinx.coroutines.flow.MutableStateFlow

internal class AndroidPhoneMediaFactory(context:Context):PhoneMediaFactory {
    private val app=context.applicationContext
    override suspend fun open(config:PhoneSignal):PhoneMedia {
        val route=AndroidPhoneRoute(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
        return KtorPhoneMedia.open(config,route){WebRtcClient(AndroidWebRtc){context=app}}
    }
}
@Suppress("DEPRECATION")
private class AndroidPhoneRoute(private val manager:AudioManager):PhoneAudioRoute {
    override val failed=MutableStateFlow(false)
    private val originalMode=manager.mode
    private val originalSpeaker=manager.isSpeakerphoneOn
    private val originalDevice=if(Build.VERSION.SDK_INT>=31)manager.communicationDevice else null
    private var focus:AudioFocusRequest?=null
    private var focused=false
    private val listener=AudioManager.OnAudioFocusChangeListener { change->
        if(change==AudioManager.AUDIOFOCUS_LOSS || change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)failed.value=true
    }
    init {
        try {
            check(originalMode!=AudioManager.MODE_IN_CALL && originalMode!=AudioManager.MODE_RINGTONE)
            val result=if(Build.VERSION.SDK_INT>=26){
                val req=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setOnAudioFocusChangeListener(listener,Handler(Looper.getMainLooper())).build()
                focus=req;manager.requestAudioFocus(req)
            }else manager.requestAudioFocus(listener,AudioManager.STREAM_VOICE_CALL,AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            focused=result==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            check(focused){"Audio focus unavailable"}
            manager.mode=AudioManager.MODE_IN_COMMUNICATION
            speaker(false)
        }catch(e:Throwable){close();throw e}
    }
    override fun speaker(value:Boolean){
        if(Build.VERSION.SDK_INT>=31){
            val available=manager.availableCommunicationDevices
            val type=if(value)AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            val selected=if(!value && originalDevice!=null && originalDevice.type !in setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
                available.firstOrNull{it.id==originalDevice.id} else available.firstOrNull{it.type==type}
            if(selected!=null)check(manager.setCommunicationDevice(selected)){"Audio route unavailable"}
            else manager.clearCommunicationDevice()
        }else manager.isSpeakerphoneOn=value
    }
    override fun close(){
        if(manager.mode==AudioManager.MODE_IN_COMMUNICATION){
            if(Build.VERSION.SDK_INT>=31){
                runCatching{manager.clearCommunicationDevice()}
                if(originalDevice!=null)runCatching{manager.setCommunicationDevice(originalDevice)}
            }else runCatching{manager.isSpeakerphoneOn=originalSpeaker}
            runCatching{manager.mode=originalMode}
        }
        if(focused)runCatching{
            if(Build.VERSION.SDK_INT>=26)focus?.let{manager.abandonAudioFocusRequest(it)}
            else manager.abandonAudioFocus(listener)
        }
        focused=false
    }
}
