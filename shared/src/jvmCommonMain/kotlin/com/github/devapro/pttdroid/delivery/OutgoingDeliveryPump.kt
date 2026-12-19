package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.TenantCredential
import com.github.devapro.pttdroid.network.TenantApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class OutgoingAttempt(val id: String, val state: OutgoingAttemptState, val httpStatus: Int? = null)
enum class OutgoingAttemptState { ACKNOWLEDGED, RETRY_PENDING, REQUIRES_ATTENTION }

/**
 * One bounded pass over the direct outbox. The application will own the scheduling and provide
 * the current credential/memberships, so an outbox never follows a changed server or identity.
 * persistAccepted must idempotently save the outgoing history record and its audio before
 * returning true. A lost ACK or a failed history write leaves the original message retryable.
 */
class OutgoingDeliveryPump(
    private val outbox: PersistentVoiceOutbox,
    private val upload: suspend (QueuedVoice, TenantCredential, ByteArray) -> DeliveryUploadAck,
    private val persistAccepted: suspend (QueuedVoice, ByteArray) -> Boolean,
) {
    private val lock = Mutex()

    suspend fun flush(credential: TenantCredential, authorizedTenants: Set<String>, limit: Int = 10, groupTenants: Set<String> = emptySet()): List<OutgoingAttempt> =
        lock.withLock {
            withContext(Dispatchers.IO) {
                val results = mutableListOf<OutgoingAttempt>()
                val pending = outbox.pending().filter {
                    it.message.serverKey == DirectDeliveryApi.SERVER_KEY &&
                        it.message.senderDeviceId == credential.deviceId &&
                        (it.message.kind == RadioDestination.DIRECT || it.message.tenantId in groupTenants) &&
                        it.message.tenantId in authorizedTenants
                }.take(limit.coerceIn(1,50))
                for (queued in pending) {
                    currentCoroutineContext().ensureActive()
                    val id = queued.message.id
                    try {
                        val pcm = outbox.readPcm(id)
                        check(pcm.size.toLong() == queued.pcmBytes && deliveryDigest(pcm) == queued.sha256)
                        val ack = upload(queued,credential,pcm)
                        check(ack.id==id && ack.sha256==queued.sha256)
                        val complete = persistAccepted(queued,pcm) && outbox.acknowledged(id,ack.sha256)
                        com.github.devapro.pttdroid.PttLog.i { "DELIVERY UPLOAD | id=$id | kind=${queued.message.kind} | acknowledged=$complete | bytes=${pcm.size}" }
                        results.add(OutgoingAttempt(id,if(complete) OutgoingAttemptState.ACKNOWLEDGED else OutgoingAttemptState.RETRY_PENDING))
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        com.github.devapro.pttdroid.PttLog.w { "DELIVERY UPLOAD RETRY | id=$id | timeout" }
                        results.add(OutgoingAttempt(id,OutgoingAttemptState.RETRY_PENDING))
                    } catch (e: TenantApiException) {
                        val state = if(e.status in setOf(400,403,404,409,413)) OutgoingAttemptState.REQUIRES_ATTENTION else OutgoingAttemptState.RETRY_PENDING
                        com.github.devapro.pttdroid.PttLog.w { "DELIVERY UPLOAD FAILED | id=$id | HTTP=${e.status} | state=$state" }
                        results.add(OutgoingAttempt(id,state,e.status))
                    } catch (e: Exception) {
                        com.github.devapro.pttdroid.PttLog.w { "DELIVERY UPLOAD RETRY | id=$id | error=${e::class.simpleName}" }
                        results.add(OutgoingAttempt(id,OutgoingAttemptState.RETRY_PENDING))
                    }
                }
                results
            }
        }
}
