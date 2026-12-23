package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.PttLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlin.uuid.ExperimentalUuidApi

enum class PhonePhase { IDLE, DIALING, RINGING, CONNECTING, CONNECTED, RECONNECTING, ENDING }
enum class PhoneMediaStatus { CONNECTING, CONNECTED, DISCONNECTED, FAILED }
data class PhoneState(val phase:PhonePhase=PhonePhase.IDLE,val id:String="",val tenant:String="",val peer:String="",
    val incoming:Boolean=false,val muted:Boolean=false,val speaker:Boolean=false,val connectedAt:Long?=null,val reason:String?=null,val startedAt:Long=0) {
    val busy:Boolean get()=phase!=PhonePhase.IDLE
}
data class PhoneSignal(val tenant:String,val id:String,val type:String,val peer:String="",val target:DirectTarget?=null,
    val sdp:String="",val reason:String="",val iceUrls:List<String> = emptyList(),val iceUser:String="",val icePassword:String="")
interface PhoneMedia {
    val status:StateFlow<PhoneMediaStatus>
    suspend fun statistics():List<PhoneStat> = emptyList()
    suspend fun offer():String
    suspend fun answer(sdp:String):String
    suspend fun applyAnswer(sdp:String)
    fun mute(muted:Boolean)
    fun speaker(speaker:Boolean)
    fun close()
}
fun interface PhoneMediaFactory {
    suspend fun open(config:PhoneSignal):PhoneMedia
}

/** Session-owned, not screen-owned. A microphone is opened only after an explicit acceptance.
 * Signaling and ICE failures terminate the call rather than touching the PTT outbox. */
internal class PhoneCallController(
    private val scope:CoroutineScope,
    private val mediaFactory:PhoneMediaFactory?,
    private val send:(PhoneSignal)->Boolean,
    private val canStart:()->Boolean,
    private val prepare:suspend ()->Boolean,
    private val restored:suspend ()->Unit,
    private val onState:(PhoneState)->Unit,
    private val ring:suspend ()->Unit,
    private val onEnded:suspend (PhoneState,String)->Unit={_,_->},
) {
    private val lock=Mutex()
    private var current=PhoneState()
    private var config:PhoneSignal?=null
    private var media:PhoneMedia?=null
    private var work:Job?=null
    private var timeout:Job?=null
    private var ringing:Job?=null
    private var monitor:Job?=null
    private var signalingLost=false
    private val _diagnostics=MutableStateFlow(PhoneDiagnostics())
    val diagnostics=_diagnostics.asStateFlow()
    private var statsJob:Job?=null
    private fun update(s:PhoneState){
        if(current.phase!=s.phase)PttLog.i { "PHONE STATE | id=${s.id} | ${current.phase}->${s.phase} | reason=${s.reason.orEmpty()}" }
        current=s;onState(s)
    }
    private fun signal(type:String,sdp:String="")=PhoneSignal(current.tenant,current.id,type,sdp=sdp)
    private fun arm(ms:Long,id:String=current.id) {
        timeout?.cancel()
        timeout=scope.launch {
            delay(ms)
            lock.withLock {
                if(current.id==id && current.busy && current.phase!=PhonePhase.CONNECTED)finish("timeout",true)
            }
        }
    }
    @OptIn(ExperimentalUuidApi::class)
    fun dial(target:DirectTarget){scope.launch {
        lock.withLock {
            if(current.busy)return@withLock
            if(mediaFactory==null || !canStart()){update(PhoneState(reason="busy"));return@withLock}
            update(PhoneState(PhonePhase.DIALING,Uuid.random().toString(),target.tenantId,target.nickname,startedAt=Clock.System.now().toEpochMilliseconds()))
            if(!send(signal("phone_invite").copy(target=target)))finish("unavailable",false) else arm(35_000)
        }
    }}
    fun accept(id:String){scope.launch {
        lock.withLock {
            if(id!=current.id || current.phase!=PhonePhase.RINGING)return@withLock
            if(!canStart()){finish("busy",true);return@withLock}
            // Keep the cancelled job until negotiation joins it; no ringtone/audio overlap.
            ringing?.cancel()
            update(current.copy(phase=PhonePhase.CONNECTING))
            if(!send(signal("phone_accept")))finish("disconnected",false) else arm(50_000)
        }
    }}
    fun end(id:String){scope.launch {lock.withLock {
        if(id==current.id && current.busy)finish(if(current.phase==PhonePhase.RINGING)"declined" else "ended",true)
    }}}
    fun stop(){scope.launch(start=CoroutineStart.UNDISPATCHED){lock.withLock{if(current.busy)finish("disconnected",true)}}}
    fun clear(){scope.launch{lock.withLock{if(!current.busy)update(PhoneState())}}}
    fun toggleMute(){scope.launch {lock.withLock{
        if(current.phase==PhonePhase.CONNECTED || current.phase==PhonePhase.RECONNECTING){
            val next=!current.muted
            try{media?.mute(next);update(current.copy(muted=next))}catch(_:Exception){finish("media",true)}
        }
    }}}
    fun toggleSpeaker(){scope.launch{lock.withLock{
        if(current.phase==PhonePhase.CONNECTED || current.phase==PhonePhase.RECONNECTING){
            val next=!current.speaker
            try{media?.speaker(next);update(current.copy(speaker=next))}catch(_:Exception){finish("media",true)}
        }
    }}}
    suspend fun event(e:PhoneSignal)=lock.withLock {
        if(e.type=="phone_disconnected"){
            if(current.busy && current.tenant==e.tenant && current.phase!=PhonePhase.ENDING){
                if(current.connectedAt!=null){
                    signalingLost=true
                    update(current.copy(phase=PhonePhase.RECONNECTING))
                    arm(18_000)
                }else finish("disconnected",false)
            }
            return@withLock
        }
        if(e.type=="phone_resumed"){
            if(!current.busy || current.id!=e.id || current.tenant!=e.tenant || current.phase==PhonePhase.ENDING){
                send(e.copy(type="phone_end"));return@withLock
            }
            signalingLost=false
            if(media?.status?.value==PhoneMediaStatus.CONNECTED){
                timeout?.cancel();timeout=null;update(current.copy(phase=PhonePhase.CONNECTED))
            }else arm(15_000)
            return@withLock
        }
        if(e.type=="phone_ring"){
            if(mediaFactory==null || current.busy || !canStart()) {
                send(e.copy(type="phone_decline",sdp="",iceUrls=emptyList(),iceUser="",icePassword=""));return@withLock
            }
            update(PhoneState(PhonePhase.RINGING,e.id,e.tenant,e.peer,incoming=true,startedAt=Clock.System.now().toEpochMilliseconds()))
            ringing=scope.launch {while(isActive){try{ring()}catch(ex:CancellationException){throw ex}catch(ex:Exception){PttLog.w { "PHONE RING AUDIO | error=${ex::class.simpleName}" }};delay(2500)}}
            arm(35_000)
            return@withLock
        }
        if(!current.busy || current.id!=e.id || current.tenant!=e.tenant || current.phase==PhonePhase.ENDING)return@withLock
        when(e.type){
            "phone_ringing" -> Unit
            "phone_end" -> finish(e.reason.ifBlank{"ended"},false)
            "phone_accepted" -> {
                if(current.phase !in setOf(PhonePhase.DIALING,PhonePhase.CONNECTING) || config!=null)return@withLock
                config=e
                update(current.copy(phase=PhonePhase.CONNECTING))
                arm(50_000)
                if(!current.incoming)negotiate(e,null)
            }
            "phone_offer" -> if(current.incoming && current.phase==PhonePhase.CONNECTING && config!=null && work==null)negotiate(requireNotNull(config),e.sdp)
            "phone_answer" -> if(!current.incoming && current.phase==PhonePhase.CONNECTING && media!=null){
                val m=requireNotNull(media)
                val id=current.id
                // Keep the signaling reader responsive during native SDP application.
                work=scope.launch {
                    try{withTimeout(15_000){m.applyAnswer(e.sdp)}}
                    catch(ex:CancellationException){if(!isActive)throw ex;fail(id,"timeout")}
                    catch(ex:Exception){PttLog.e { "PHONE ANSWER FAILED | id=$id | type=${ex::class.simpleName}" };fail(id,"media")}
                    catch(ex:LinkageError){PttLog.e { "PHONE ANSWER FAILED | id=$id | type=${ex::class.simpleName}" };fail(id,"media")}
                }
            }
        }
    }
    private suspend fun fail(id:String,reason:String){lock.withLock{if(current.id==id && current.busy)finish(reason,true)}}
    private fun negotiate(c:PhoneSignal,offer:String?){
        val id=current.id
        val ringJob=ringing
        work=scope.launch {
            var opened:PhoneMedia?=null
            var stage="radio_release"
            try {
                withTimeout(25_000) {
                    ringJob?.cancelAndJoin()
                    PttLog.i { "PHONE NEGOTIATION | id=$id | stage=$stage" }
                    check(prepare()){"Radio audio unavailable"}
                    stage="media_open"
                    PttLog.i { "PHONE NEGOTIATION | id=$id | stage=$stage" }
                    val m=requireNotNull(mediaFactory).open(c)
                    opened=m
                    val valid=lock.withLock {
                        if(current.id!=id || current.phase!=PhonePhase.CONNECTING)false
                        else {media=m;opened=null;true}
                    }
                    if(!valid)return@withTimeout
                    stage=if(offer==null)"create_offer" else "create_answer"
                    PttLog.i { "PHONE NEGOTIATION | id=$id | stage=$stage" }
                    val sdp=if(offer==null)m.offer() else m.answer(offer)
                    check(sdp.length in 1..12000)
                    lock.withLock {
                        if(current.id!=id || current.phase!=PhonePhase.CONNECTING)return@withLock
                        if(!send(signal(if(offer==null)"phone_offer" else "phone_answer",sdp))){finish("disconnected",false);return@withLock}
                        monitor=scope.launch {m.status.collect{status->mediaStatus(id,status)}}
                        statsJob=scope.launch {
                            var previous=emptyList<PhoneStat>()
                            while(isActive){
                                delay(1000)
                                if(m.status.value!=PhoneMediaStatus.CONNECTED)continue
                                try {
                                    val rows=withTimeoutOrNull(900){m.statistics()} ?: emptyList()
                                    val sample=phoneDiagnostics(rows,previous);previous=rows
                                    lock.withLock {if(current.id==id && current.phase!=PhonePhase.ENDING)_diagnostics.value=sample}
                                }catch(e:CancellationException){throw e}catch(_:Exception){}
                            }
                        }
                    }
                }
            }catch(ex:CancellationException){if(!isActive)throw ex;PttLog.w { "PHONE NEGOTIATION FAILED | id=$id | stage=$stage | timeout" };fail(id,"timeout")}
            catch(ex:Exception){PttLog.e { "PHONE NEGOTIATION FAILED | id=$id | stage=$stage | type=${ex::class.simpleName}" };fail(id,"media")}
            catch(ex:LinkageError){PttLog.e { "PHONE NEGOTIATION FAILED | id=$id | stage=$stage | type=${ex::class.simpleName}" };fail(id,"media")}
            finally{opened?.let{runCatching{it.close()}}}
        }
    }
    private suspend fun mediaStatus(id:String,status:PhoneMediaStatus)=lock.withLock{
        if(id!=current.id || !current.busy || current.phase==PhonePhase.ENDING)return@withLock
        when(status){
            PhoneMediaStatus.CONNECTED -> if(!signalingLost){
                timeout?.cancel();timeout=null
                update(current.copy(phase=PhonePhase.CONNECTED,connectedAt=current.connectedAt ?: Clock.System.now().toEpochMilliseconds()))
            }
            PhoneMediaStatus.DISCONNECTED -> if(current.connectedAt!=null && !signalingLost && current.phase!=PhonePhase.RECONNECTING){
                update(current.copy(phase=PhonePhase.RECONNECTING));arm(15_000)
            }
            PhoneMediaStatus.FAILED -> finish("media",true)
            PhoneMediaStatus.CONNECTING -> Unit
        }
    }
    private fun finish(reason:String,notify:Boolean){
        val ended=current
        if(!ended.busy || ended.phase==PhonePhase.ENDING)return
        if(notify)send(signal(if(ended.phase==PhonePhase.RINGING)"phone_decline" else "phone_end"))
        update(ended.copy(phase=PhonePhase.ENDING))
        val oldStats=statsJob;statsJob=null;oldStats?.cancel();_diagnostics.value=PhoneDiagnostics()
        val oldWork=work;val oldMonitor=monitor;val oldRing=ringing;val oldTimeout=timeout;val oldMedia=media
        work=null;monitor=null;ringing=null;timeout=null;media=null;config=null;signalingLost=false
        // Cancel immediately; do not join the calling coroutine while holding the state mutex.
        oldWork?.cancel();oldMonitor?.cancel();oldRing?.cancel();oldTimeout?.cancel()
        scope.launch {
            oldStats?.join();oldWork?.join();oldMonitor?.join();oldRing?.join()
            runCatching { oldMedia?.close() }
            runCatching { restored() }
            runCatching { onEnded(ended,reason) }
            lock.withLock {if(current.id==ended.id && current.phase==PhonePhase.ENDING)update(ended.copy(phase=PhonePhase.IDLE,reason=reason))}
        }
    }
}
