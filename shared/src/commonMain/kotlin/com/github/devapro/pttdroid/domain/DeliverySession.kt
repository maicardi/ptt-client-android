package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.history.VoiceRecord

/** Optional managed-relay delivery service; legacy/custom relays remain unchanged. */
data class DirectTarget(val tenantId: String, val nickname: String, val recipientId: String? = null)
enum class ContactPresence { ONLINE, RECENT, OFFLINE, UNKNOWN }
data class DirectPresence(val status:ContactPresence,val mobileOnline:Boolean=false,val desktopOnline:Boolean=false,val dndState:String?=null,val dndSinceMs:Long?=null,val directUnheardCount:Int?=null)
data class PendingVoiceSummary(val id:String,val tenantId:String,val kind:String,val destination:String,val createdAt:Long,val pcmBytes:Long,val attention:Boolean=false,val interrupted:Boolean=false)

data class DirectLiveEvent(val tenant:String,val id:String,val type:String,val senderName:String="",val pcm:ByteArray?=null,val verification:kotlinx.coroutines.CompletableDeferred<Boolean>?=null,val tone:Int=0,val recipients:Int=0,val complete:Boolean=true,val phoneSignal:PhoneSignal?=null)

interface LocalVoiceDraft {
    val isLive:Boolean get()=false
    suspend fun append(pcm: ByteArray): Boolean
    /** Persist first, then return the exact packet to send on the negotiated live socket. */
    suspend fun appendForLive(pcm: ByteArray): ByteArray? = if(append(pcm)) pcm else null
    suspend fun finish(): Boolean
    /** Preserve an incomplete draft for explicit recovery, not automatic delivery. */
    suspend fun interrupt() { finish() }
}

interface DeliverySession {
    val manualBacklog: kotlinx.coroutines.flow.StateFlow<List<VoiceRecord>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    val outgoingPending: kotlinx.coroutines.flow.StateFlow<List<PendingVoiceSummary>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    suspend fun sync(settings: AppSettings): List<VoiceRecord>
    suspend fun runDirectLive(receive:suspend (DirectLiveEvent)->Boolean) {}
    fun stopDirectLive() {}
    val phoneTenants:kotlinx.coroutines.flow.StateFlow<Set<String>> get()=kotlinx.coroutines.flow.MutableStateFlow(emptySet())
    fun sendPhone(signal:PhoneSignal):Boolean=false
    suspend fun sendCall(target:DirectTarget,tone:Int):Boolean=false
    fun drainIncomingAlerts():List<VoiceRecord> = emptyList()
    val directContacts: kotlinx.coroutines.flow.StateFlow<Map<String,List<DirectTarget>>>
    val directPresence: kotlinx.coroutines.flow.StateFlow<Map<DirectTarget,DirectPresence>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
    suspend fun refreshDirectPresence(settings:AppSettings) {}
    suspend fun refreshOutgoingPending() {}
    suspend fun resolveInterrupted(id:String,send:Boolean):Boolean=false
    suspend fun beginDirect(target: DirectTarget): LocalVoiceDraft
    val groupEnabled: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptySet())
    suspend fun beginGroup(tenant: String, channel: Int): LocalVoiceDraft = error("Group delivery unavailable")
    suspend fun beginLiveGroup(tenant: String, channel: Int, id: String, startedAtMs: Long): LocalVoiceDraft = error("Live group delivery unavailable")
    suspend fun beginLiveGroupEncoded(tenant:String,channel:Int,id:String,startedAtMs:Long,encoding:String):LocalVoiceDraft {
        require(encoding=="pcm16le")
        return beginLiveGroup(tenant,channel,id,startedAtMs)
    }
    suspend fun withdrawPrimary(tenant: String, sessionId: String) {}
}
