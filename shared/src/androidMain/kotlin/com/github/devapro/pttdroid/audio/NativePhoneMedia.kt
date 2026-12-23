package com.github.devapro.pttdroid.audio

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.github.devapro.pttdroid.domain.PhoneMedia
import com.github.devapro.pttdroid.domain.PhoneStat
import com.github.devapro.pttdroid.domain.PhoneMediaStatus
import com.github.devapro.pttdroid.domain.PhoneSignal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule

/** Android uses the native SDK directly to preserve API 24 support. */
internal class NativePhoneMedia private constructor(
    private val factory:PeerConnectionFactory,
    private val peer:PeerConnection,
    private val source:AudioSource,
    private val track:AudioTrack,
    private val device:JavaAudioDeviceModule,
    private val route:PhoneAudioRoute,
    private val observer:Observer,
    private val scope:CoroutineScope,
):PhoneMedia {
    override val status:StateFlow<PhoneMediaStatus> = combine(observer.status,route.failed){ice,failed->
        if(failed)PhoneMediaStatus.FAILED else ice
    }.stateIn(scope,SharingStarted.Eagerly,PhoneMediaStatus.CONNECTING)
    private fun validate(sdp:String){
        require(sdp.length in 1..12000 && sdp.startsWith("v=0"))
        val lines=sdp.lineSequence().filter{it.startsWith("m=")}.toList()
        require(lines.size==1 && lines.single().startsWith("m=audio "))
    }
    private suspend fun create(offer:Boolean):SessionDescription {
        val result=CompletableDeferred<SessionDescription>()
        val callback=object:SdpObserver {
            override fun onCreateSuccess(sdp:SessionDescription){result.complete(sdp)}
            override fun onCreateFailure(error:String){result.completeExceptionally(IllegalStateException("SDP creation failed"))}
            override fun onSetSuccess(){}
            override fun onSetFailure(error:String){}
        }
        if(offer)peer.createOffer(callback,MediaConstraints()) else peer.createAnswer(callback,MediaConstraints())
        return result.await()
    }
    private suspend fun set(description:SessionDescription,local:Boolean){
        val result=CompletableDeferred<Unit>()
        val callback=object:SdpObserver {
            override fun onCreateSuccess(sdp:SessionDescription){}
            override fun onCreateFailure(error:String){}
            override fun onSetSuccess(){result.complete(Unit)}
            override fun onSetFailure(error:String){result.completeExceptionally(IllegalStateException("SDP application failed"))}
        }
        if(local)peer.setLocalDescription(callback,description) else peer.setRemoteDescription(callback,description)
        result.await()
    }
    private suspend fun gather(description:SessionDescription):String {
        set(description,true)
        val complete=withTimeoutOrNull(12_000){observer.gathering.first{it==PeerConnection.IceGatheringState.COMPLETE};true}==true
        val sdp=completePhoneSdp(requireNotNull(peer.localDescription).description,observer.candidates.value)
        Log.i("WTPhone","ICE gathered | complete=$complete | candidates=${sdp.lineSequence().count{it.startsWith("a=candidate:")}}")
        return sdp
    }
    override suspend fun statistics():List<PhoneStat> {
        val result=CompletableDeferred<List<PhoneStat>>()
        peer.getStats { report -> result.complete(report.statsMap.values.map { PhoneStat(it.id,it.type,it.members) }) }
        return result.await()
    }
    override suspend fun offer()=gather(create(true))
    override suspend fun answer(sdp:String):String{
        validate(sdp)
        set(SessionDescription(SessionDescription.Type.OFFER,sdp),false)
        return gather(create(false))
    }
    override suspend fun applyAnswer(sdp:String){
        validate(sdp)
        set(SessionDescription(SessionDescription.Type.ANSWER,sdp),false)
    }
    override fun mute(muted:Boolean){track.setEnabled(!muted)}
    override fun speaker(speaker:Boolean)=route.speaker(speaker)
    override fun close(){
        scope.cancel()
        runCatching{track.setEnabled(false)}
        runCatching{peer.close()}
        runCatching{peer.dispose()}
        runCatching{track.dispose()}
        runCatching{source.dispose()}
        runCatching{factory.dispose()}
        runCatching{device.release()}
        runCatching{route.close()}
    }
    @Keep
    private class Observer:PeerConnection.Observer {
        val status=MutableStateFlow(PhoneMediaStatus.CONNECTING)
        val gathering=MutableStateFlow(PeerConnection.IceGatheringState.NEW)
        val candidates=MutableStateFlow<List<String>>(emptyList())
        override fun onSignalingChange(state:PeerConnection.SignalingState){}
        override fun onIceConnectionChange(state:PeerConnection.IceConnectionState){
            status.value=when(state){
                PeerConnection.IceConnectionState.CONNECTED,PeerConnection.IceConnectionState.COMPLETED->PhoneMediaStatus.CONNECTED
                PeerConnection.IceConnectionState.DISCONNECTED->PhoneMediaStatus.DISCONNECTED
                PeerConnection.IceConnectionState.FAILED,PeerConnection.IceConnectionState.CLOSED->PhoneMediaStatus.FAILED
                else->PhoneMediaStatus.CONNECTING
            }
        }
        override fun onIceConnectionReceivingChange(receiving:Boolean){}
        override fun onIceGatheringChange(state:PeerConnection.IceGatheringState){gathering.value=state}
        override fun onIceCandidate(candidate:IceCandidate){candidates.update{old->if(old.size>=64)old else old+candidate.sdp}}
        override fun onIceCandidatesRemoved(candidates:Array<out IceCandidate>){}
        override fun onAddStream(stream:MediaStream){}
        override fun onRemoveStream(stream:MediaStream){}
        override fun onDataChannel(channel:DataChannel){channel.close()}
        override fun onRenegotiationNeeded(){}
    }
    companion object {
        @Volatile private var initialized=false
        @Synchronized private fun initialize(context:Context){
            if(!initialized){
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
                initialized=true
            }
        }
        fun open(context:Context,config:PhoneSignal,route:PhoneAudioRoute):NativePhoneMedia {
            val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
            var device:JavaAudioDeviceModule?=null
            var factory:PeerConnectionFactory?=null
            var peer:PeerConnection?=null
            var source:AudioSource?=null
            var track:AudioTrack?=null
            try {
                Log.i("WTPhone","Native media: initialize")
                initialize(context)
                Log.i("WTPhone","Native media: audio module")
                val adm=JavaAudioDeviceModule.builder(context).createAudioDeviceModule();device=adm
                Log.i("WTPhone","Native media: factory")
                val f=PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory();factory=f
                val ice=config.iceUrls.take(4).map{url->
                    require(url.length<=512 && url.substringBefore(':') in setOf("stun","stuns","turn","turns"))
                    PeerConnection.IceServer.builder(url).apply{
                        if(url.startsWith("turn")){setUsername(config.iceUser);setPassword(config.icePassword)}
                    }.createIceServer()
                }
                require(ice.isNotEmpty())
                val rtc=PeerConnection.RTCConfiguration(ice).apply{sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN}
                val observer=Observer()
                Log.i("WTPhone","Native media: peer connection")
                val p=requireNotNull(f.createPeerConnection(rtc,observer));peer=p
                val constraints=MediaConstraints().apply{
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation","true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression","true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl","true"))
                }
                Log.i("WTPhone","Native media: audio track")
                val a=f.createAudioSource(constraints);source=a
                val t=f.createAudioTrack("wt-audio",a);track=t
                requireNotNull(p.addTrack(t,listOf("wt")))
                return NativePhoneMedia(f,p,a,t,adm,route,observer,scope)
            }catch(e:Throwable){
                scope.cancel()
                runCatching{peer?.dispose()};runCatching{track?.dispose()};runCatching{source?.dispose()}
                runCatching{factory?.dispose()};runCatching{device?.release()};runCatching{route.close()}
                throw e
            }
        }
    }
}
