package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.history.VoiceRecord

/** Optional managed-relay delivery service; legacy/custom relays remain unchanged. */
data class DirectTarget(val tenantId: String, val nickname: String)

interface LocalVoiceDraft {
    suspend fun append(pcm: ByteArray): Boolean
    suspend fun finish(): Boolean
}

interface DeliverySession {
    suspend fun sync(settings: AppSettings): List<VoiceRecord>
    val directContacts: kotlinx.coroutines.flow.StateFlow<Map<String,List<DirectTarget>>>
    suspend fun beginDirect(target: DirectTarget): LocalVoiceDraft
    val groupEnabled: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptySet())
    suspend fun beginGroup(tenant: String, channel: Int): LocalVoiceDraft = error("Group delivery unavailable")
    suspend fun beginLiveGroup(tenant: String, channel: Int, id: String, startedAtMs: Long): LocalVoiceDraft = error("Live group delivery unavailable")
    suspend fun withdrawPrimary(tenant: String, sessionId: String) {}
}
