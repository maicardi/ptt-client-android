package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.domain.DirectLiveEvent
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
    val sequence:Int=0,val recipients:Int=0,
)

/** Only exact complete audible previews suppress automatic replay, never confirm listening.
 * A restart forgets these short-lived fingerprints, preferring replay over lost audio. */
class LiveDirectEvidence {
    private data class Key(val tenant:String,val owner:String,val id:String,val slot:String,val sender:String)
    private data class Proof(val sha:String,val bytes:Int,val at:Long)
    private val entries=LinkedHashMap<Key,Proof>()
    @Synchronized fun remember(tenant:String,owner:String,id:String,slot:String,sender:String,sha:String,bytes:Int) {
        val now=System.currentTimeMillis()
        entries.entries.removeIf { now-it.value.at>600_000 }
        entries[Key(tenant,owner,id,slot,sender)]=Proof(sha,bytes,now)
        while(entries.size>256) entries.remove(entries.keys.first())
    }
    @Synchronized fun matches(m:StagedDelivery):Boolean {
        val d=m.delivery
        val proof=entries[Key(m.tenant,m.deviceId,d.id,d.slot,d.senderId)] ?: return false
        return System.currentTimeMillis()-proof.at in 0..600_000 && d.bytes==proof.bytes && d.sha256==proof.sha
    }
}

/** Best-effort live path, independent of durable upload. Never blocks microphone capture. */
class DirectLiveTransport(private val evidence:LiveDirectEvidence) {
    private val json=Json { ignoreUnknownKeys=true;encodeDefaults=true }
    private val desired=MutableStateFlow<Map<String,TenantCredential>>(emptyMap())
    private val peers=mutableMapOf<String,Peer>()
    private class Peer(val tenant:String,val credential:TenantCredential) {
        val queue=Channel<DirectLivePacket>(64)
        var ready=false
        var send:LiveSend?=null
    }
    class LiveSend internal constructor(private val enqueue:(DirectLivePacket)->Boolean,val id:String) {
        private var sequence=0
        private val onAir=MutableStateFlow(false)
        val isLive get()=onAir.value
        private var finished=false
        @Synchronized internal fun audience(count:Int) { onAir.value=!finished && count>0 }
        @Synchronized internal fun lost() { finished=true;onAir.value=false }
        @Synchronized fun frame(pcm:ByteArray) {
            if(finished) return
            if(!enqueue(DirectLivePacket("frame",id,pcm=Base64.getEncoder().encodeToString(pcm),sequence=sequence++))) lost()
        }
        @Synchronized fun finish() {
            if(!finished) enqueue(DirectLivePacket("end",id))
            lost()
        }
    }
    fun configure(tenants:Set<String>,credential:TenantCredential?) {
        desired.value=if(credential==null) emptyMap() else tenants.associateWith { credential }
    }
    @Synchronized fun begin(m:OutgoingVoice):LiveSend? {
        val p=peers[m.tenantId]?.takeIf{it.ready && it.credential.deviceId==m.senderDeviceId && it.send==null} ?: return null
        val send=LiveSend({ packet ->
            val ok=p.queue.trySend(packet).isSuccess
            if(!ok) p.queue.cancel()
            ok
        },m.id)
        p.send=send
        if(!p.queue.trySend(DirectLivePacket("start",m.id,m.destination,m.createdAtMs)).isSuccess) {
            p.send=null;p.queue.cancel();return null
        }
        return send
    }
    @Synchronized private fun attach(p:Peer) {
        peers.put(p.tenant,p)?.let {old->old.send?.lost();old.queue.cancel()}
    }
    @Synchronized private fun detach(p:Peer) {
        if(peers[p.tenant]===p) peers.remove(p.tenant)
        p.ready=false;p.send?.lost();p.send=null;p.queue.cancel()
    }
    @Synchronized private fun started(p:Peer,packet:DirectLivePacket) {
        p.send?.takeIf{it.id==packet.id}?.audience(packet.recipients)
    }
    @Synchronized private fun ready(p:Peer) { if(peers[p.tenant]===p)p.ready=true }
    @Synchronized private fun ended(p:Peer,id:String) {
        if(p.send?.id==id){p.send?.lost();p.send=null}
    }
    suspend fun run(receive:suspend (DirectLiveEvent)->Boolean): Unit = coroutineScope {
        desired.collectLatest { tenants ->
            coroutineScope {
                for((tenant,credential) in tenants) launch {
                    while(isActive) {
                        try { connect(tenant,credential,receive) }
                        catch(e:CancellationException){throw e}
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
        var audible=true
    }
    private suspend fun connect(tenant:String,credential:TenantCredential,receive:suspend (DirectLiveEvent)->Boolean) {
        require(validTenantId(tenant))
        val peer=Peer(tenant,credential)
        val http=createPttHttpClient(PttEndpoint("wss://ptt.0lim.it"))
        var preview:Preview?=null
        try {
            http.webSocket(urlString="wss://ptt.0lim.it/api/v3/tenants/$tenant/delivery/live",
                request={header(PttEndpoint.TOKEN_HEADER,credential.token)}) {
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
                        if(frame !is Frame.Text || frame.data.size>4096) break
                        val p=json.decodeFromString(DirectLivePacket.serializer(),frame.readText())
                        when(p.type) {
                            "ready"->ready(peer)
                            "started","audience"->started(peer,p)
                            "begin"->{
                                require(preview==null && UUID.fromString(p.id).toString()==p.id && p.slot in setOf("MOBILE","DESKTOP"))
                                preview=Preview(p)
                                receive(DirectLiveEvent(tenant,p.id,"begin",p.senderName))
                            }
                            "frame"->{
                                val v=preview ?: break
                                require(p.id==v.begin.id && p.sequence==v.frames && p.pcm.length<=1720 && v.frames<90000)
                                val pcm=Base64.getDecoder().decode(p.pcm)
                                require(pcm.size==1280)
                                v.digest.update(pcm);v.frames++
                                if(!receive(DirectLiveEvent(tenant,p.id,"frame",v.begin.senderName,pcm)))v.audible=false
                            }
                            "end"->{
                                val v=preview ?: break
                                require(p.id==v.begin.id)
                                if(v.audible && v.frames>0 && v.frames==p.sequence) {
                                    val sha=v.digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                                    evidence.remember(tenant,credential.deviceId,p.id,v.begin.slot,v.begin.senderId,sha,v.frames*1280)
                                }
                                preview=null
                                receive(DirectLiveEvent(tenant,p.id,"end",v.begin.senderName))
                            }
                            else->break
                        }
                    }
                } finally {writer.cancel()}
            }
        } finally {
            detach(peer)
            http.close()
            preview?.let { v -> withContext(NonCancellable) { receive(DirectLiveEvent(tenant,v.begin.id,"end",v.begin.senderName)) } }
        }
    }
}
