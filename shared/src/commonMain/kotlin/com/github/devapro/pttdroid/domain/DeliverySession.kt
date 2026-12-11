package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.history.VoiceRecord

/** Optional managed-relay delivery service; legacy/custom relays remain unchanged. */
data class DirectTarget(val tenantId: String, val nickname: String)
data class PendingVoiceSummary(val id:String,val tenantId:String,val kind:String,val destination:String,val createdAt:Long,val pcmBytes:Long,val attention:Boolean=false,val interrupted:Boolean=false)

interface LocalVoiceDraft {
    suspend fun append(pcm: ByteArray): Boolean
    suspend fun finish(): Boolean
}

interface DeliverySession {
    val outgoingPending: kotlinx.coroutines.flow.StateFlow<List<PendingVoiceSummary>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    suspend fun sync(settings: AppSettings): List<VoiceRecord>
    val directContacts: kotlinx.coroutines.flow.StateFlow<Map<String,List<DirectTarget>>>
    suspend fun beginDirect(target: DirectTarget): LocalVoiceDraft
    val groupEnabled: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptySet())
    suspend fun beginGroup(tenant: String, channel: Int): LocalVoiceDraft = error("Group delivery unavailable")
    suspend fun beginLiveGroup(tenant: String, channel: Int, id: String, startedAtMs: Long): LocalVoiceDraft = error("Live group delivery unavailable")
    suspend fun withdrawPrimary(tenant: String, sessionId: String) {}
}
