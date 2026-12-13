package com.github.devapro.pttdroid.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * No caller identity is read or stored. Telecom's aggregate state includes ringing, dialing,
 * holding and active calls. Audio mode is a best-effort fallback for non-Telecom VoIP apps.
 * The receiver is application-lifetime, so it also operates while the foreground radio service
 * is running without an Activity.
 */
internal class AndroidCallMonitor(context:Context,private val audio:AudioManager,
    private val ownsCommunicationRoute:()->Boolean) {
    private val app=context.applicationContext
    private val telecom=app.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
    private val handler=Handler(Looper.getMainLooper())
    private val active=MutableStateFlow(false)
    val state=active.asStateFlow()
    @Volatile private var ringingHint=false
    private val receiver=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            if(intent.action!=TelephonyManager.ACTION_PHONE_STATE_CHANGED)return
            when(intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                TelephonyManager.EXTRA_STATE_RINGING,TelephonyManager.EXTRA_STATE_OFFHOOK -> ringingHint=true
                TelephonyManager.EXTRA_STATE_IDLE -> ringingHint=false
            }
            refresh()
            // Telecom may update just after the broadcast. Recheck once, not every audio frame.
            handler.postDelayed({refresh()},250)
        }
    }
    init {
        runCatching { ContextCompat.registerReceiver(app,receiver,IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),ContextCompat.RECEIVER_EXPORTED) }
        if(Build.VERSION.SDK_INT>=31) {
            runCatching { audio.addOnModeChangedListener(app.mainExecutor,AudioManager.OnModeChangedListener { refresh() }) }
        }
        refresh()
    }
    @SuppressLint("MissingPermission")
    fun refresh() {
        val hasPermission=ContextCompat.checkSelfPermission(app,Manifest.permission.READ_PHONE_STATE)==PackageManager.PERMISSION_GRANTED
        val inTelecom=if(hasPermission)runCatching { telecom?.isInCall==true }.getOrDefault(false) else false
        val mode=runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val externalMode=mode==AudioManager.MODE_RINGTONE||mode==AudioManager.MODE_IN_CALL||
            (mode==AudioManager.MODE_IN_COMMUNICATION&&!ownsCommunicationRoute())
        active.value=inTelecom||ringingHint||externalMode
    }
}
