package com.github.devapro.pttdroid.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.AudioOutput
import kotlin.math.roundToInt
import timber.log.Timber

/** Changes only the selected audio stream, and never raises a headset or an unknown route automatically. */
internal class AndroidAudioPriority(
    context:Context,
    private val manager:AudioManager,
    private val track:()->AudioTrack?,
    private val output:()->AudioOutput,
    private val callBlocked:()->Boolean,
    private val onFocusLost:()->Unit,
):AudioPriorityBackend {
    private val journal=context.getSharedPreferences("audio_priority_recovery",Context.MODE_PRIVATE)
    private fun stream()=if(output()==AudioOutput.EARPIECE) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
    @Volatile private var liveJournal=false
    private fun device():AudioDeviceInfo? {
        track()?.routedDevice?.let { return it }
        if(output()!=AudioOutput.SPEAKER)return null
        val outputs=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        // TELEPHONY and the built-in earpiece are commonly enumerated even when
        // nothing is plugged in. They do not make the media loudspeaker unsafe.
        if(outputs.any { it.type !in setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,AudioDeviceInfo.TYPE_TELEPHONY) })return null
        return outputs.firstOrNull { it.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }
    private fun route():Int?=device()?.id
    private fun callMode()=callBlocked() || manager.mode==AudioManager.MODE_IN_CALL || manager.mode==AudioManager.MODE_RINGTONE
    override fun supportsAutomaticVolume()=device()?.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && !manager.isVolumeFixed
    override fun readVolume():Float? {
        if(manager.isVolumeFixed)return null
        val s=stream()
        val maximum=manager.getStreamMaxVolume(s)
        val minimum=if(Build.VERSION.SDK_INT>=28)manager.getStreamMinVolume(s) else 0
        return if(maximum>minimum) ((manager.getStreamVolume(s)-minimum).toFloat()/(maximum-minimum)).coerceIn(0f,1f) else null
    }
    private fun index(s:Int,volume:Float):Int {
        val maximum=manager.getStreamMaxVolume(s)
        val minimum=if(Build.VERSION.SDK_INT>=28)manager.getStreamMinVolume(s) else 0
        return (minimum+(maximum-minimum)*AppSettings.clampVolume(volume)).roundToInt().coerceIn(minimum,maximum)
    }
    @Synchronized fun recover() {
        if(liveJournal||!journal.contains("stream")||callMode())return
        val s=journal.getInt("stream",-1)
        val r=journal.getInt("route",-1)
        val original=journal.getInt("original",-1)
        val applied=journal.getInt("applied",-1)
        val currentRoute=route()?:return
        if(s==stream()&&r==currentRoute&&original>=0&&applied>=0&&manager.getStreamVolume(s)==applied) {
            manager.setStreamVolume(s,original,0)
        }
        journal.edit().clear().apply()
    }
    @Synchronized override fun acquire(settings:AppSettings,target:Float):AudioPriorityLease? {
        recover()
        if(callMode())return null
        val s=stream()
        val currentTrack=track()
        val device=device()
        val listener=AudioManager.OnAudioFocusChangeListener { change ->
            if(change==AudioManager.AUDIOFOCUS_LOSS || change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) onFocusLost()
        }
        val gain=if(settings.resumeOtherMedia)AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN
        var request:AudioFocusRequest?=null
        var focused=false
        var changed=false
        var original=0
        var applied=0
        fun abandon() {
            if(focused) {
                if(Build.VERSION.SDK_INT>=26) request?.let { manager.abandonAudioFocusRequest(it) }
                else { @Suppress("DEPRECATION") manager.abandonAudioFocus(listener) }
            }
        }
        fun restore() {
            // Compare-and-restore: a hardware volume change or route switch wins over our lease.
            if(changed && (s!=AudioManager.STREAM_VOICE_CALL||!callMode()) &&
                route()==device?.id && manager.getStreamVolume(s)==applied) {
                manager.setStreamVolume(s,original,0)
            }
            if(changed && !(s==AudioManager.STREAM_VOICE_CALL&&callMode()))journal.edit().clear().apply()
            liveJournal=false
        }
        try {
            // At this point the drain has no previous live audio pending. Temporarily pause our own
            // idle track, otherwise isMusicActive would report WT itself as a competing player.
            currentTrack?.pause()
            if(settings.pauseOtherMedia) {
                val result=if(Build.VERSION.SDK_INT>=26) {
                    val attributes=AudioAttributes.Builder().setUsage(if(s==AudioManager.STREAM_MUSIC)AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                    val req=AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
                        .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(listener,Handler(Looper.getMainLooper())).build()
                    request=req
                    manager.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION") manager.requestAudioFocus(listener,s,gain)
                }
                focused=result==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            // Focus and volume are independent. If the user enabled automatic volume,
            // set the selected built-in speaker stream even if another player ignores focus.
            val safeRoute=device?.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            if(settings.autoDeviceVolume && !manager.isVolumeFixed && !callMode() && safeRoute) {
                original=manager.getStreamVolume(s)
                val desired=index(s,target)
                if(desired!=original && journal.edit().putInt("stream",s).putInt("route",device!!.id)
                    .putInt("original",original).putInt("applied",desired).commit()) {
                    applied=desired
                    changed=true
                    liveJournal=true
                    manager.setStreamVolume(s,desired,0)
                    applied=manager.getStreamVolume(s)
                    journal.edit().putInt("applied",applied).apply()
                    Timber.i("WT volume: stream=%d before=%d requested=%d actual=%d",s,original,desired,applied)
                    if(applied!=desired)Timber.w("Android did not apply the requested WT volume")
                }
            } else if(settings.autoDeviceVolume) Timber.w("WT automatic volume unavailable: route=%s fixed=%s call=%s",device?.type,manager.isVolumeFixed,callMode())
        } catch(e:Exception) {
            Timber.w(e,"WT audio priority failed")
            runCatching { restore() }
            runCatching { abandon() }
            return null
        } finally {
            if(!callMode())runCatching { currentTrack?.play() }
        }
        return AudioPriorityLease {
            synchronized(this) { try { restore() } finally { liveJournal=false;abandon() } }
        }
    }
}
