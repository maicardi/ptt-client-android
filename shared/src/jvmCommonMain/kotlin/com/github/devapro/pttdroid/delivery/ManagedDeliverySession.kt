package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.domain.DeliverySession
import com.github.devapro.pttdroid.domain.DirectTarget
import com.github.devapro.pttdroid.domain.LocalVoiceDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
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
    private val outbox: PersistentVoiceOutbox,
    private val contactCache: DirectContactCache,
    private val withdrawals: GroupWithdrawalQueue,
) : DeliverySession {
    private val mutex=Mutex()
    private var nextCapabilityCheck=0L
    private var checkedDevice: String?=null
    private var enabledTenants=emptySet<String>()
    private val _groupEnabled=MutableStateFlow<Set<String>>(emptySet())
    override val groupEnabled=_groupEnabled.asStateFlow()
    private val _directContacts=MutableStateFlow<Map<String,List<DirectTarget>>>(emptyMap())
    override val directContacts=_directContacts.asStateFlow()
    private val captureLimits=MutableStateFlow<Map<String,Int>>(emptyMap())
    private val contactOwner=MutableStateFlow<String?>(null)

    override suspend fun beginDirect(target: DirectTarget): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        check(contactOwner.value==credential.deviceId && target in _directContacts.value[target.tenantId].orEmpty()) { "Unknown direct recipient" }
        val seconds=captureLimits.value[target.tenantId] ?: 300
        val message=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,credential.deviceId,
            target.tenantId,RadioDestination.DIRECT,target.nickname,System.currentTimeMillis())
        localDraft(message,seconds)
    }

    override suspend fun beginGroup(tenant: String, channel: Int): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        check(channel in 1..20 && contactOwner.value==credential.deviceId && tenant in _groupEnabled.value)
        val message=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,credential.deviceId,
            tenant,RadioDestination.GROUP,channel.toString(),System.currentTimeMillis())
        localDraft(message,captureLimits.value[tenant] ?: 300)
    }

    override suspend fun beginLiveGroup(tenant: String, channel: Int, id: String, startedAtMs: Long): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        require(channel in 1..20 && UUID.fromString(id).toString()==id && startedAtMs>=0)
        // The authorized relay grant carries the canonical ID/time, even if a capability
        // refresh is temporarily unavailable. Upload rechecks current tenant/channel rights.
        val message=OutgoingVoice(id,DirectDeliveryApi.SERVER_KEY,credential.deviceId,tenant,
            RadioDestination.GROUP,channel.toString(),startedAtMs)
        localDraft(message,captureLimits.value[tenant] ?: 300)
    }

    private fun localDraft(message: OutgoingVoice, seconds: Int): LocalVoiceDraft {
        outbox.begin(message)
        return object : LocalVoiceDraft {
            private var bytes=0L
            override suspend fun append(pcm: ByteArray): Boolean = withContext(Dispatchers.IO) {
                if(pcm.size.toLong()>seconds*32000L-bytes) false
                else outbox.append(message.id,pcm).also { if(it) bytes+=pcm.size }
            }
            override suspend fun finish(): Boolean = withContext(Dispatchers.IO) { outbox.finish(message.id)!=null }
        }
    }

    override suspend fun withdrawPrimary(tenant:String,sessionId:String) {
        val at=System.currentTimeMillis()
        // Once the user deliberately leaves, a lifecycle cancellation must not erase the command.
        val command=withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO) {
            val credential=credentials.read() ?: return@withContext null
            withdrawals.remember(PendingGroupWithdrawal(credential.deviceId,tenant,sessionId,at)) to credential
        } ?: return
        try {
            kotlinx.coroutines.withTimeoutOrNull(3000) {
                api.withdraw(tenant,command.second,sessionId,command.first.at)
                withContext(Dispatchers.IO) { withdrawals.complete(command.first) }
            }
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { /* Durable retry before the next pending-message fetch. */ }
    }

    override suspend fun sync(settings: AppSettings): List<VoiceRecord> = mutex.withLock {
        if(settings.tenantId==null || settings.serverMode.isCustom || settings.hostServerEnabled) return@withLock emptyList()
        val credential=credentials.read() ?: run {
            _directContacts.value=emptyMap(); captureLimits.value=emptyMap(); contactOwner.value=null
            checkedDevice=null; enabledTenants=emptySet(); _groupEnabled.value=emptySet()
            return@withLock emptyList()
        }
        val now=System.currentTimeMillis()
        if(checkedDevice!=credential.deviceId || now>=nextCapabilityCheck) {
            if(checkedDevice!=credential.deviceId) {
                _directContacts.value=emptyMap()
                _groupEnabled.value=emptySet()
                captureLimits.value=emptyMap()
                contactOwner.value=credential.deviceId
                val cached=withContext(Dispatchers.IO) { contactCache.read(credential.deviceId) }
                if(cached!=null) {
                    _directContacts.value=cached.contacts.mapValues { (tenant,names) -> names.map { DirectTarget(tenant,it) } }
                    captureLimits.value=cached.maxSeconds
                }
            }
            checkedDevice=credential.deviceId
            enabledTenants=emptySet()
            nextCapabilityCheck=now+30_000
            try {
                val memberIds=tenants.memberships(credential.token).map { it.tenant.id }.toSet()
                _groupEnabled.value=_groupEnabled.value.intersect(memberIds)
                _directContacts.value=_directContacts.value.filterKeys { it in memberIds }
                captureLimits.value=captureLimits.value.filterKeys { it in memberIds }
                enabledTenants=memberIds.filter { tenant ->
                    try {
                        val caps=api.capabilities(tenant,credential)
                        if(caps.version==1 && caps.group) _groupEnabled.value=_groupEnabled.value+tenant
                        else _groupEnabled.value=_groupEnabled.value-tenant
                        if(caps.version==1 && caps.direct) {
                            captureLimits.value=captureLimits.value+(tenant to caps.maxSeconds.coerceIn(1,3600))
                            _directContacts.value=_directContacts.value+(tenant to api.contacts(tenant,credential).map { DirectTarget(tenant,it.nickname) })
                            true
                        } else {
                            _directContacts.value=_directContacts.value-tenant
                            captureLimits.value=captureLimits.value-tenant
                            false
                        }
                    }
                    catch(e: CancellationException) { throw e }
                    catch(e: TenantApiException) {
                        if(e.status==403 || e.status==404) {
                            _groupEnabled.value=_groupEnabled.value-tenant
                            _directContacts.value=_directContacts.value-tenant
                            captureLimits.value=captureLimits.value-tenant
                        }
                        false
                    }
                    catch(_: Exception) { false }
                }.toSet()
                withContext(Dispatchers.IO) { contactCache.write(credential.deviceId,_directContacts.value,captureLimits.value) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { return@withLock emptyList() }
        }
        if(enabledTenants.isEmpty()) return@withLock emptyList()
        val blocked=mutableSetOf<String>()
        val departures=withContext(Dispatchers.IO) { withdrawals.pending(credential.deviceId) }
        for(command in departures.filter { it.tenant in enabledTenants }) {
            try {
                api.withdraw(command.tenant,credential,command.sessionId,command.at)
                withContext(Dispatchers.IO) { withdrawals.complete(command) }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { blocked.add(command.tenant) }
        }
        val available=enabledTenants-blocked
        try { outgoing.flush(credential,available,groupTenants=_groupEnabled.value) }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* retry next pass */ }
        for(tenant in available) {
            try { incoming.receive(tenant,credential) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* other tenants still get a chance */ }
        }
        val records=history.records.first().filter { it.tenantId in available && it.delivery?.deviceId==credential.deviceId && it.delivery.direction=="IN" }
        for(record in records.filter { !it.unheard && it.delivery?.listenedConfirmed==false && !it.delivery.livePlaybackUnverified }.take(20)) {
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
