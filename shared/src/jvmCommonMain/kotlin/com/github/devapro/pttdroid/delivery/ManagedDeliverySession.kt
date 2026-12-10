package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.domain.DeliverySession
import com.github.devapro.pttdroid.history.HistoryStore
import com.github.devapro.pttdroid.history.VoiceRecord
import com.github.devapro.pttdroid.network.TenantApi
import com.github.devapro.pttdroid.network.TenantApiException
import com.github.devapro.pttdroid.network.TenantCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs in the radio session, independently of the primary WebSocket and selected channel.
 * A capability check gates the new protocol. Credentials stay in the existing vault.
 * Polling is the reliable fallback; live direct audio is not part of this transport yet.
 */
class ManagedDeliverySession(
    private val credentials: TenantCredentials,
    private val tenants: TenantApi,
    private val api: DirectDeliveryApi,
    private val history: HistoryStore,
    private val outgoing: OutgoingDeliveryPump,
    private val incoming: IncomingDeliveryPump,
) : DeliverySession {
    private val mutex=Mutex()
    private var nextCapabilityCheck=0L
    private var checkedDevice: String?=null
    private var enabledTenants=emptySet<String>()

    override suspend fun sync(settings: AppSettings): List<VoiceRecord> = mutex.withLock {
        if(settings.tenantId==null || settings.serverMode.isCustom || settings.hostServerEnabled) return@withLock emptyList()
        val credential=credentials.read() ?: return@withLock emptyList()
        val now=System.currentTimeMillis()
        if(checkedDevice!=credential.deviceId || now>=nextCapabilityCheck) {
            checkedDevice=credential.deviceId
            enabledTenants=emptySet()
            nextCapabilityCheck=now+30_000
            try {
                enabledTenants=tenants.memberships(credential.token).map { it.tenant.id }.filter { tenant ->
                    try { api.capabilities(tenant,credential).let { it.version==1 && it.direct } }
                    catch(e: CancellationException) { throw e }
                    catch(_: Exception) { false }
                }.toSet()
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { return@withLock emptyList() }
        }
        if(enabledTenants.isEmpty()) return@withLock emptyList()
        try { outgoing.flush(credential,enabledTenants) }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* retry next pass */ }
        for(tenant in enabledTenants) {
            try { incoming.receive(tenant,credential) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* other tenants still get a chance */ }
        }
        val records=history.records.first().filter { it.tenantId in enabledTenants && it.delivery?.deviceId==credential.deviceId && it.delivery.direction=="IN" }
        for(record in records.filter { !it.unheard && it.delivery?.listenedConfirmed==false }.take(20)) {
            val d=record.delivery ?: continue
            val slot=d.slot ?: continue
            val tenant=record.tenantId ?: continue
            try {
                api.listened(tenant,credential,IncomingDelivery(d.messageId,slot,record.startedAtMs,d.sha256,
                    (record.durationMs*32).toInt(),d.senderDeviceId.orEmpty(),d.destination,d.kind,record.senderName))
                history.markDeliveryListenedConfirmed(record.id)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* retry a lost response */ }
        }
        if(settings.doNotDisturb) emptyList() else records.filter {
            it.unheard && (settings.replayDirectAlreadyListened || it.delivery?.otherClassListened!=true)
        }.sortedWith(compareBy({ it.startedAtMs },{ it.id }))
    }
}
