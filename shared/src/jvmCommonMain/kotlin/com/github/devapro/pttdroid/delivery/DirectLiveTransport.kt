package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.domain.DirectLiveEvent
import com.github.devapro.pttdroid.domain.PhoneSignal
import com.github.devapro.pttdroid.network.PttEndpoint
import com.github.devapro.pttdroid.network.TenantCredential
import com.github.devapro.pttdroid.network.createPttHttpClient
import com.github.devapro.pttdroid.network.validTenantId
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID
import java.security.MessageDigest

@Serializable internal data class DirectLivePacket(
    val type:String,val id:String="",val recipient:String="",val createdAt:Long=0,
    val senderId:String="",val senderName:String="",val slot:String="",val pcm:String="",
    val sequence:Int=0,val recipients:Int=0,val codec:String=PCM_CODEC,val recipientId:String?=null,val alerts:Boolean=false,val tone:Int=0,
    val phone:Boolean=false,val sdp:String="",val reason:String="",val iceUrls:List<String> = emptyList(),val iceUser:String="",val icePassword:String="",
)

/** Best-effort live path, independent of durable upload. Never blocks microphone capture. */
class DirectLiveTransport(private val evidence:LiveDirectEvidence) {
    private val json=Json { ignoreUnknownKeys=true;encodeDefaults=true }
    private val desired=MutableStateFlow<Map<String,TenantCredential>>(emptyMap())
    private val peers=mutableMapOf<String,Peer>()
    private val _phoneTenants=MutableStateFlow<Set<String>>(emptySet())
    val phoneTenants=_phoneTenants.asStateFlow()
    private class Peer(val tenant:String,val credential:TenantCredential) {
        val queue=Channel<DirectLivePacket>(64)
        var ready=false
        var opus=false
        var alerts=false
        var phone=false
        var send:LiveSend?=null
    }
    class LiveSend internal constructor(private val enqueue:(DirectLivePacket)->Boolean,val id:String,private val codec:String) {
        private var sequence=0
        private val onAir=MutableStateFlow(false)
        val isLive get()=onAir.value
        private var finished=false
        @Synchronized internal fun audience(count:Int) { onAir.value=!finished && count>0 }
        @Synchronized internal fun lost() { finished=true;onAir.value=false }
        @Synchronized fun frame(pcm:ByteArray) {
            if(finished) return
            if(!enqueue(DirectLivePacket("frame",id,pcm=Base64.getEncoder().encodeToString(pcm),sequence=sequence++,codec=codec))) lost()
        }
        @Synchronized fun finish() {
            if(!finished) enqueue(DirectLivePacket("end",id))
            lost()
        }
    }
    fun configure(tenants:Set<String>,credential:TenantCredential?) {
        desired.value=if(credential==null) emptyMap() else tenants.associateWith { credential }
    }
    @Synchronized fun sendCall(target:com.github.devapro.pttdroid.domain.DirectTarget,tone:Int,owner:String):Boolean {
        val p=peers[target.tenantId]?.takeIf { it.ready && it.alerts && it.credential.deviceId==owner } ?: return false
        return p.queue.trySend(DirectLivePacket("call_alert",UUID.randomUUID().toString(),target.nickname,recipientId=target.recipientId,tone=tone.coerceIn(0,5))).isSuccess
    }
    @Synchronized fun sendPhone(e:PhoneSignal):Boolean {
        val p=peers[e.tenant]?.takeIf { it.ready && it.phone } ?: return false
        if(e.type !in setOf("phone_invite","phone_accept","phone_decline","phone_end","phone_offer","phone_answer"))return false
        if(e.sdp.length>12000)return false
        val ok=p.queue.trySend(DirectLivePacket(e.type,e.id,recipient=e.target?.nickname.orEmpty(),recipientId=e.target?.recipientId,sdp=e.sdp)).isSuccess
        if(!ok)p.queue.cancel()
        return ok
    }
    @Synchronized fun begin(m:OutgoingVoice):LiveSend? {
        val p=peers[m.tenantId]?.takeIf{it.ready && it.credential.deviceId==m.senderDeviceId && it.send==null && (m.codec==PCM_CODEC || it.opus)} ?: return null
        val send=LiveSend({ packet ->
            val ok=p.queue.trySend(packet).isSuccess
            if(!ok) p.queue.cancel()
            ok
        },m.id,m.codec)
        p.send=send
        if(!p.queue.trySend(DirectLivePacket("start",m.id,m.destination,m.createdAtMs,codec=m.codec,recipientId=m.recipientId)).isSuccess) {
            p.send=null;p.queue.cancel();return null
        }
        return send
    }
    @Synchronized private fun attach(p:Peer) {
        peers.put(p.tenant,p)?.let {old->old.send?.lost();old.queue.cancel()}
    }
    @Synchronized private fun detach(p:Peer) {
        if(peers[p.tenant]===p){peers.remove(p.tenant);_phoneTenants.value=_phoneTenants.value-p.tenant}
        p.ready=false;p.send?.lost();p.send=null;p.queue.cancel()
    }
    @Synchronized private fun started(p:Peer,packet:DirectLivePacket) {
        p.send?.takeIf{it.id==packet.id}?.audience(packet.recipients)
    }
    @Synchronized private fun ready(p:Peer,packet:DirectLivePacket) { if(peers[p.tenant]===p){p.ready=true;p.opus=packet.codec==OPUS_CODEC;p.alerts=packet.alerts;p.phone=packet.phone;_phoneTenants.value=if(p.phone)_phoneTenants.value+p.tenant else _phoneTenants.value-p.tenant} }
    @Synchronized private fun ended(p:Peer,id:String) {
        if(p.send?.id==id){p.send?.lost();p.send=null}
    }
    suspend fun run(receive:suspend (DirectLiveEvent)->Boolean): Unit = coroutineScope {
        desired.collectLatest { tenants ->
            coroutineScope {
                for((tenant,credential) in tenants) launch {
                    while(isActive) {
                        try { connect(tenant,credential,receive) }
                        catch(e:CancellationException){
                            // A socket's own job may be cancelled on transport failure. Reconnect
                            // unless the enclosing tenant worker was deliberately stopped.
                            if(!currentCoroutineContext().isActive)throw e
                        }
                        catch(_:Exception){ /* Store-and-forward remains available. */ }
                        delay(3000)
                    }
                }
            }
        }
    }
    private class Preview(val begin:DirectLivePacket) {
        val digest=MessageDigest.getInstance("SHA-256")
        var frames=0
        var bytes=0
        val decoder=if(begin.codec==OPUS_CODEC) DeliveryOpus.Decoder() else null
        var audible=true
    }
    private suspend fun connect(tenant:String,credential:TenantCredential,receive:suspend (DirectLiveEvent)->Boolean) {
        require(validTenantId(tenant))
        val peer=Peer(tenant,credential)
        val http=createPttHttpClient(PttEndpoint("wss://ptt.0lim.it"))
        var preview:Preview?=null
        // Verification outlives the end packet, but is cancelled with this tenant worker.
        val verificationScope=CoroutineScope(currentCoroutineContext())
        try {
            http.webSocket(urlString="wss://ptt.0lim.it/api/v3/tenants/$tenant/delivery/live",
                request={header(PttEndpoint.TOKEN_HEADER,credential.token);header(DELIVERY_OPUS_HEADER,"1");header("X-PTT-Alerts","1");header("X-PTT-Phone","1")}) {
                attach(peer)
                val writer=launch {
                    try {
                        for(p in peer.queue) {
                            outgoing.send(Frame.Text(json.encodeToString(DirectLivePacket.serializer(),p)))
                            if(p.type=="end") ended(peer,p.id)
                        }
                    } finally { this@webSocket.coroutineContext[Job]?.cancel() }
                }
                try {
                    for(frame in incoming) {
                        if(frame !is Frame.Text || frame.data.size>(if(peer.phone)16384 else 4096)) break
                        val p=json.decodeFromString(DirectLivePacket.serializer(),frame.readText())
                        when(p.type) {
                            "ready"->ready(peer,p)
                            "phone_ring","phone_ringing","phone_accepted","phone_offer","phone_answer","phone_end","phone_resumed" -> {
                                if(!peer.phone)break
                                receive(DirectLiveEvent(tenant,p.id,p.type,phoneSignal=PhoneSignal(tenant,p.id,p.type,p.senderName,sdp=p.sdp,reason=p.reason,iceUrls=p.iceUrls,iceUser=p.iceUser,icePassword=p.icePassword)))
                            }
                            "started","audience"->started(peer,p)
                            "call_alert"->receive(DirectLiveEvent(tenant,p.id,"call_alert",p.senderName,tone=p.tone))
                            "call_result"->receive(DirectLiveEvent(tenant,p.id,"call_result",recipients=p.recipients))
                            "begin"->{
                                require(preview==null && UUID.fromString(p.id).toString()==p.id && p.slot in setOf("MOBILE","DESKTOP"))
                                require(p.codec in setOf(PCM_CODEC,OPUS_CODEC))
                                val v=Preview(p)
                                preview=v
                                evidence.begin(tenant,credential.deviceId,p.id,p.slot,p.senderId)
                                v.audible=receive(DirectLiveEvent(tenant,p.id,"begin",p.senderName))
                            }
                            "frame"->{
                                val v=preview ?: break
                                require(p.id==v.begin.id && p.sequence==v.frames && p.pcm.length<=1720 && v.frames<90000)
                                require(p.codec==v.begin.codec)
                                val payload=Base64.getDecoder().decode(p.pcm)
                                val canonical=if(p.codec==OPUS_CODEC) DeliveryOpus.frame(payload) else payload.also { require(it.size==1280) }
                                val pcm=v.decoder?.decode(payload) ?: payload
                                v.digest.update(canonical);v.bytes+=canonical.size;v.frames++
                                if(!receive(DirectLiveEvent(tenant,p.id,"frame",v.begin.senderName,pcm)))v.audible=false
                            }
                            "end"->{
                                val v=preview ?: break
                                require(p.id==v.begin.id)
                                val proof=CompletableDeferred<Boolean>()
                                val completed=receive(DirectLiveEvent(tenant,p.id,"end",v.begin.senderName,verification=proof,complete=v.frames>0 && v.frames==p.sequence))
                                preview=null
                                if(completed && v.audible && v.frames>0 && v.frames==p.sequence) {
                                    val sha=v.digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                                    // Do not block the websocket or a subsequent burst while the native
                                    // buffer drains. Keep the durable inbox gated until the proof settles.
                                    verificationScope.launch(start=CoroutineStart.UNDISPATCHED) {
                                        try {
                                            if(withTimeoutOrNull(6500) { proof.await() }==true) withContext(Dispatchers.IO) {
                                                evidence.remember(tenant,credential.deviceId,p.id,v.begin.slot,v.begin.senderId,sha,v.bytes,v.begin.codec,verifiedPlayback=true)
                                            }
                                        } finally {
                                            evidence.end(tenant,credential.deviceId,p.id,v.begin.slot,v.begin.senderId)
                                        }
                                    }
                                } else {
                                    evidence.end(tenant,credential.deviceId,p.id,v.begin.slot,v.begin.senderId)
                                }
                            }
                            else->break
                        }
                    }
                } finally {writer.cancel()}
            }
        } finally {
            detach(peer)
            http.close()
            if(peer.phone)withContext(NonCancellable){receive(DirectLiveEvent(tenant,"","phone_disconnected",phoneSignal=PhoneSignal(tenant,"","phone_disconnected")))}
            preview?.let { v ->
                evidence.end(tenant,credential.deviceId,v.begin.id,v.begin.slot,v.begin.senderId)
                withContext(NonCancellable) { receive(DirectLiveEvent(tenant,v.begin.id,"end",v.begin.senderName,complete=false)) }
            }
        }
    }
}
