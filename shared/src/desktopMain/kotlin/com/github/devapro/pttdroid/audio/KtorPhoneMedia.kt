@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)
package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.domain.PhoneMedia
import com.github.devapro.pttdroid.domain.PhoneStat
import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.domain.PhoneMediaStatus
import com.github.devapro.pttdroid.domain.PhoneSignal
import io.ktor.client.webrtc.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal object DesktopPhoneRoute:PhoneAudioRoute {
    override val failed=MutableStateFlow(false)
    override fun speaker(value:Boolean){}
    override fun close(){}
}

/** Audio-only WebRTC. ICE candidates are included in the gathered local SDP.
 * No recording and no reuse of PTT PCM/Opus queues. */
internal class KtorPhoneMedia private constructor(
    private val rtc:WebRtcClient,private val peer:WebRtcPeerConnection,
    private val audio:WebRtcMedia.AudioTrack,private val route:PhoneAudioRoute,
    private val scope:CoroutineScope,
):PhoneMedia {
    override val status:StateFlow<PhoneMediaStatus> = combine(peer.iceConnectionState,route.failed){ice,failed->
        if(failed)PhoneMediaStatus.FAILED else when(ice){
            WebRtc.IceConnectionState.CONNECTED,WebRtc.IceConnectionState.COMPLETED -> PhoneMediaStatus.CONNECTED
            WebRtc.IceConnectionState.DISCONNECTED -> PhoneMediaStatus.DISCONNECTED
            WebRtc.IceConnectionState.FAILED,WebRtc.IceConnectionState.CLOSED -> PhoneMediaStatus.FAILED
            else -> PhoneMediaStatus.CONNECTING
        }
    }.stateIn(scope,SharingStarted.Eagerly,PhoneMediaStatus.CONNECTING)
    private fun validate(sdp:String){
        require(sdp.length in 1..12000 && sdp.startsWith("v=0"))
        val media=sdp.lineSequence().filter{it.startsWith("m=")}.toList()
        require(media.size==1 && media.single().startsWith("m=audio "))
    }
    private suspend fun gather(description:WebRtc.SessionDescription):String = coroutineScope {
        val candidates=MutableStateFlow<List<String>>(emptyList())
        val collector=launch(start=CoroutineStart.UNDISPATCHED){
            peer.iceCandidates.collect{candidate->candidates.update{old->if(old.size>=64)old else old+candidate.candidate}}
        }
        try {
            peer.setLocalDescription(description)
            val complete=withTimeoutOrNull(12_000){peer.awaitIceGatheringComplete();true}==true
            val sdp=completePhoneSdp(requireNotNull(peer.localDescription).sdp,candidates.value)
            PttLog.i { "PHONE ICE | platform=desktop | complete=$complete | candidates=${sdp.lineSequence().count{it.startsWith("a=candidate:")}}" }
            sdp
        }finally{collector.cancelAndJoin()}
    }
    override suspend fun statistics():List<PhoneStat> = peer.getStatistics().map { PhoneStat(it.id,it.type,it.props) }
    override suspend fun offer()=gather(peer.createOffer())
    override suspend fun answer(sdp:String):String {
        validate(sdp)
        peer.setRemoteDescription(WebRtc.SessionDescription(WebRtc.SessionDescriptionType.OFFER,sdp))
        return gather(peer.createAnswer())
    }
    override suspend fun applyAnswer(sdp:String) {
        validate(sdp)
        peer.setRemoteDescription(WebRtc.SessionDescription(WebRtc.SessionDescriptionType.ANSWER,sdp))
    }
    override fun mute(muted:Boolean){audio.enable(!muted)}
    override fun speaker(speaker:Boolean)=route.speaker(speaker)
    override fun close(){
        scope.cancel()
        runCatching { audio.enable(false) }
        runCatching { peer.close() }
        runCatching { audio.close() }
        runCatching { rtc.close() }
        runCatching { route.close() }
    }
    companion object {
        suspend fun open(config:PhoneSignal,route:PhoneAudioRoute,client:()->WebRtcClient):KtorPhoneMedia {
            var rtc:WebRtcClient?=null
            var peer:WebRtcPeerConnection?=null
            var audio:WebRtcMedia.AudioTrack?=null
            val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
            try {
                PttLog.i { "PHONE MEDIA | platform=desktop | stage=client" }
                val r=client();rtc=r
                val ice=config.iceUrls.take(4).map { url->
                    require(url.length<=512 && url.substringBefore(':') in setOf("stun","stuns","turn","turns"))
                    if(url.startsWith("turn"))WebRtc.IceServer(url,config.iceUser,config.icePassword) else WebRtc.IceServer(url)
                }
                require(ice.isNotEmpty())
                val pc=r.createPeerConnection { iceServers=ice };peer=pc
                PttLog.i { "PHONE MEDIA | platform=desktop | stage=track" }
                val mic=r.createAudioTrack { echoCancellation=true;noiseSuppression=true;autoGainControl=true };audio=mic
                pc.addTrack(mic)
                scope.launch(start=CoroutineStart.UNDISPATCHED){
                    pc.trackEvents.collect { e->
                        if(e is TrackEvent.Add && e.track is WebRtcMedia.AudioTrack)e.track.enable(true)
                    }
                }
                return KtorPhoneMedia(r,pc,mic,route,scope)
            }catch(e:Throwable){
                scope.cancel();runCatching{peer?.close()};runCatching{audio?.close()};runCatching{rtc?.close()};runCatching{route.close()};throw e
            }
        }
    }
}
