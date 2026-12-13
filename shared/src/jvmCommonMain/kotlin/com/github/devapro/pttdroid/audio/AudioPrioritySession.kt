package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One lease for a burst of playback, including the hardware buffer tail.
 * Native calls occur on the drain worker, never on the network collector.
 * Backend operations must be bounded and exception-safe; a failed lease is not retried per frame.
 */
interface AudioPriorityBackend {
    fun readVolume(): Float?
    fun supportsAutomaticVolume():Boolean = true
    fun setManualVolume(volume: Float): Boolean
    fun acquire(settings: AppSettings, target: Float): AudioPriorityLease?
}
fun interface AudioPriorityLease { fun release() }

class AudioPrioritySession(
    private val scope: CoroutineScope,
    private val backend: AudioPriorityBackend,
    private val pending: () -> Boolean,
    private val nowMs: () -> Long = { System.nanoTime()/1_000_000 },
) {
    private val current = MutableStateFlow<Float?>(null)
    val deviceVolume = current.asStateFlow()
    private val available=MutableStateFlow(false)
    val automaticVolumeAvailable=available.asStateFlow()
    @Volatile private var settings = AppSettings()
    @Volatile private var target = settings.playbackVolume
    @Volatile private var blocked = false
    private var active = false
    private var lease: AudioPriorityLease? = null
    private var last = 0L
    private var idleSince: Long? = null
    private var timer: Job? = null

    fun configure(value: AppSettings) {
        val old=settings
        settings=value
        target=AppSettings.clampVolume(value.playbackVolume)
        if(old.autoDeviceVolume!=value.autoDeviceVolume || old.pauseOtherMedia!=value.pauseOtherMedia ||
            old.resumeOtherMedia!=value.resumeOtherMedia) interrupt()
    }
    fun setTarget(value:Float) { target=AppSettings.clampVolume(value) }
    fun refreshVolume() {
        current.value=runCatching { backend.readVolume() }.getOrNull()
        available.value=current.value!=null&&runCatching { backend.supportsAutomaticVolume() }.getOrDefault(false)
    }
    fun commitManual(value:Float) {
        setTarget(value)
        if((!settings.autoDeviceVolume||!available.value) && !blocked) scope.launch {
            synchronized(this@AudioPrioritySession) {
                if((!settings.autoDeviceVolume||!available.value) && !blocked) runCatching { backend.setManualVolume(target) }
            }
            refreshVolume()
        }
    }
    /** Null volume is the explicit unsupported-device fallback, not a system mute. */
    fun gain():Float = if(current.value==null) target else 1f
    @Synchronized fun beforeWrite():Boolean {
        if(blocked) return false
        last=nowMs()
        idleSince=null
        if(!active && (settings.autoDeviceVolume || settings.pauseOtherMedia)) {
            active=true
            lease=runCatching { backend.acquire(settings,target) }.getOrNull()
            scope.launch { refreshVolume() }
            timer=scope.launch {
                while(true) {
                    delay(100)
                    if(!checkIdle()) break
                }
            }
        }
        return !blocked
    }
    @Synchronized fun checkIdle():Boolean {
        if(!active) return false
        val now=nowMs()
        if(pending()) { idleSince=null; return true }
        val idle=idleSince ?: maxOf(last,now).also { idleSince=it }
        if(now-idle < settings.audioReleaseSeconds.coerceIn(0,30)*1000L) return true
        finish()
        return false
    }
    /** Focus taken by another app: do not reclaim it on the next 40 ms frame. */
    @Synchronized fun yieldFocus() {
        val held=lease
        lease=null
        runCatching { held?.release() }
        scope.launch { refreshVolume() }
    }
    fun setBlocked(value:Boolean) {
        blocked=value
        if(value) interrupt()
    }
    @Synchronized fun interrupt() {
        timer?.cancel()
        timer=null
        finish()
    }
    private fun finish() {
        if(!active) return
        active=false
        idleSince=null
        val held=lease
        lease=null
        runCatching { held?.release() }
        refreshVolume()
    }
}
