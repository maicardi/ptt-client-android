package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.TenantApiException
import com.github.devapro.pttdroid.network.TenantCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Durable receive -> server ACK -> history handoff. No audio is played before the server selects
 * this device as the winner. The persisted staged file covers a lost ACK response or crash.
 * History handoff is idempotent; callers schedule audio only from the committed history record.
 */
class IncomingDeliveryPump(
    private val inbox: PersistentDeliveryInbox,
    private val pending: suspend (String,TenantCredential)->List<IncomingDelivery>,
    private val download: suspend (String,TenantCredential,IncomingDelivery)->ByteArray,
    private val acknowledge: suspend (String,TenantCredential,IncomingDelivery)->Unit,
    private val persistReceived: suspend (StagedDelivery,ByteArray)->Boolean,
    private val liveInProgress:(StagedDelivery)->Boolean={false},
) {
    private val mutex=Mutex()

    suspend fun receive(tenant: String, credential: TenantCredential, limit: Int = 10): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            var committed=0
            val bound=limit.coerceIn(1,50)
            suspend fun complete(entry: InboxEntry) {
                val m=entry.metadata
                if(liveInProgress(m))return
                try {
                    // Verify the durable bytes before acknowledging, even on restart.
                    val pcm=inbox.pcm(entry)
                    val confirmed=if(entry.confirmed) entry else {
                        try { acknowledge(tenant,credential,m.delivery) }
                        catch(e: TenantApiException) {
                            // 409: expired or a different device won. Keep no playable copy.
                            if(e.status==409) inbox.remove(entry)
                            return
                        }
                        if(!inbox.confirm(m)) return
                        InboxEntry(m,true)
                    }
                    if(persistReceived(m,pcm) && inbox.remove(confirmed)) committed++
                } catch(e: CancellationException) { currentCoroutineContext().ensureActive() }
                catch(_: Exception) { /* Staged copy remains retryable. */ }
            }
            val existing=inbox.entries().filter { it.metadata.tenant==tenant && it.metadata.deviceId==credential.deviceId }.take(bound)
            for(entry in existing) complete(entry)
            val remaining=bound-existing.size
            if(remaining>0) {
                val held=inbox.entries().filter { it.metadata.tenant==tenant && it.metadata.deviceId==credential.deviceId }.map { it.metadata.delivery.id to it.metadata.delivery.slot }.toSet()
                for(d in pending(tenant,credential).filter { (it.id to it.slot) !in held }.take(remaining)) {
                    try {
                        val m=StagedDelivery(tenant,credential.deviceId,d)
                        if(liveInProgress(m))continue
                        val pcm=download(tenant,credential,d)
                        if(inbox.stage(m,pcm)) complete(InboxEntry(m,false))
                    } catch(e: CancellationException) { currentCoroutineContext().ensureActive() }
                    catch(_: Exception) { /* Never ACK a failed download or disk write. */ }
                }
            }
            committed
        }
    }
}
