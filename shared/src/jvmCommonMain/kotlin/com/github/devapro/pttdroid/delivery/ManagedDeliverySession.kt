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
import kotlinx.coroutines.flow.update
import com.github.devapro.pttdroid.domain.DirectPresence
import com.github.devapro.pttdroid.domain.ContactPresence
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
    private val liveTransport:DirectLiveTransport,
) : DeliverySession {
    private val mutex=Mutex()
    private val newIncoming=MutableStateFlow<List<VoiceRecord>>(emptyList())
    override fun drainIncomingAlerts():List<VoiceRecord> {
        while(true){val old=newIncoming.value;if(newIncoming.compareAndSet(old,emptyList()))return old}
    }
    private val _manualBacklog=MutableStateFlow<List<VoiceRecord>>(emptyList())
    override val manualBacklog=_manualBacklog.asStateFlow()
    private val _outgoingPending=MutableStateFlow<List<com.github.devapro.pttdroid.domain.PendingVoiceSummary>>(emptyList())
    override val outgoingPending=_outgoingPending.asStateFlow()
    private val attention=MutableStateFlow<Set<String>>(emptySet())
    private var nextReceiptCheck=0L
    private var receiptCursor=0
    private fun publishPending(owner:String) { _outgoingPending.value=outbox.summaries(owner,attention.value) }
    override suspend fun refreshOutgoingPending() { withContext(Dispatchers.IO) { val owner=credentials.read()?.deviceId; if(owner==null) _outgoingPending.value=emptyList() else publishPending(owner) } }
    override suspend fun resolveInterrupted(id:String,send:Boolean):Boolean=withContext(Dispatchers.IO) {
        val owner=credentials.read()?.deviceId ?: return@withContext false
        val ok=outbox.resolveInterrupted(id,owner,send)
        publishPending(owner)
        ok
    }
    private var nextCapabilityCheck=0L
    private var checkedDevice: String?=null
    private var enabledTenants=emptySet<String>()
    private var liveTenants=emptySet<String>()
    private val opusTenants=MutableStateFlow<Set<String>>(emptySet())
    override suspend fun runDirectLive(receive:suspend (com.github.devapro.pttdroid.domain.DirectLiveEvent)->Boolean) = liveTransport.run(receive)
    override val phoneTenants get()=liveTransport.phoneTenants
    override fun sendPhone(signal:com.github.devapro.pttdroid.domain.PhoneSignal)=liveTransport.sendPhone(signal)
    override fun stopDirectLive() { liveTransport.configure(emptySet(),null);_manualBacklog.value=emptyList();_directPresence.value=emptyMap() }
    private val _groupEnabled=MutableStateFlow<Set<String>>(emptySet())
    override val groupEnabled=_groupEnabled.asStateFlow()
    private val _directContacts=MutableStateFlow<Map<String,List<DirectTarget>>>(emptyMap())
    override val directContacts=_directContacts.asStateFlow()
    private val _directPresence=MutableStateFlow<Map<DirectTarget,DirectPresence>>(emptyMap())
    override val directPresence=_directPresence.asStateFlow()
    private val presenceMutex=Mutex()
    override suspend fun refreshDirectPresence(settings:AppSettings) = presenceMutex.withLock {
        val tenant=settings.tenantId
        val owner=credentials.read()
        if(tenant==null || settings.serverMode.isCustom || settings.hostServerEnabled || owner==null || owner.deviceId!=contactOwner.value || tenant !in _directContacts.value) {
            _directPresence.value=emptyMap();return@withLock
        }
        try {
            // Report independently of contact-list success; older relays simply lack this route.
            for(id in _directContacts.value.keys) {
                try { kotlinx.coroutines.withTimeoutOrNull(1500) { api.reportDnd(id,owner,settings.doNotDisturb) } }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) { /* Presence extension unavailable. */ }
            }
            val rows=kotlinx.coroutines.withTimeoutOrNull(4000) { api.contacts(tenant,owner) } ?: error("Presence timeout")
            if(contactOwner.value!=owner.deviceId || tenant !in _directContacts.value) return@withLock
            _directContacts.update { old -> if(contactOwner.value==owner.deviceId && tenant in old) old+(tenant to rows.map { DirectTarget(tenant,it.nickname,it.recipientId) }) else old }
            _directPresence.update { old -> old.filterKeys { it.tenantId!=tenant }+rows.associate { row ->
                DirectTarget(tenant,row.nickname,row.recipientId) to DirectPresence(when {
                    !row.presenceKnown -> ContactPresence.UNKNOWN
                    row.mobileOnline || row.desktopOnline -> ContactPresence.ONLINE
                    row.recentlyOffline -> ContactPresence.RECENT
                    else -> ContactPresence.OFFLINE
                },row.mobileOnline,row.desktopOnline,row.dndState,row.dndSinceMs,row.directUnheardCount)
            } }
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { _directPresence.update { old -> old.filterKeys { it.tenantId!=tenant } } }
    }
    private val captureLimits=MutableStateFlow<Map<String,Int>>(emptyMap())
    private val contactOwner=MutableStateFlow<String?>(null)

    override suspend fun sendCall(target:DirectTarget,tone:Int):Boolean {
        val credential=credentials.read() ?: return false
        if(contactOwner.value!=credential.deviceId || target !in _directContacts.value[target.tenantId].orEmpty()) return false
        return liveTransport.sendCall(target,tone,credential.deviceId)
    }

    override suspend fun beginDirect(target: DirectTarget): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        check(contactOwner.value==credential.deviceId && target in _directContacts.value[target.tenantId].orEmpty()) { "Unknown direct recipient" }
        val seconds=captureLimits.value[target.tenantId] ?: 300
        val message=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,credential.deviceId,
            target.tenantId,RadioDestination.DIRECT,target.nickname,System.currentTimeMillis(),if(target.tenantId in opusTenants.value) OPUS_CODEC else PCM_CODEC,recipientId=target.recipientId)
        localDraft(message,seconds,true)
    }

    override suspend fun beginGroup(tenant: String, channel: Int): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        check(channel in 1..20 && contactOwner.value==credential.deviceId && tenant in _groupEnabled.value)
        val message=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,credential.deviceId,
            tenant,RadioDestination.GROUP,channel.toString(),System.currentTimeMillis(),if(tenant in opusTenants.value) OPUS_CODEC else PCM_CODEC)
        localDraft(message,captureLimits.value[tenant] ?: 300)
    }

    override suspend fun beginLiveGroup(tenant: String, channel: Int, id: String, startedAtMs: Long): LocalVoiceDraft = beginLiveGroupEncoded(tenant,channel,id,startedAtMs,PCM_CODEC)

    override suspend fun beginLiveGroupEncoded(tenant: String, channel: Int, id: String, startedAtMs: Long, encoding:String): LocalVoiceDraft = withContext(Dispatchers.IO) {
        val credential=credentials.read() ?: error("No radio credential")
        require(channel in 1..20 && UUID.fromString(id).toString()==id && startedAtMs>=0 && encoding in setOf(PCM_CODEC,OPUS_CODEC))
        // The authorized relay grant carries the canonical ID/time, even if a capability
        // refresh is temporarily unavailable. Upload rechecks current tenant/channel rights.
        val message=OutgoingVoice(id,DirectDeliveryApi.SERVER_KEY,credential.deviceId,tenant,
            RadioDestination.GROUP,channel.toString(),startedAtMs,encoding)
        localDraft(message,captureLimits.value[tenant] ?: 300)
    }

    private fun localDraft(message: OutgoingVoice, seconds: Int, direct:Boolean=false): LocalVoiceDraft {
        val encoder=if(message.codec==OPUS_CODEC) DeliveryOpus.Encoder() else null
        outbox.begin(message)
        val live=if(direct) liveTransport.begin(message) else null
        return object : LocalVoiceDraft {
            override val isLive:Boolean get()=live?.isLive==true
            private var bytes=0L
            override suspend fun append(pcm: ByteArray): Boolean = appendForLive(pcm)!=null
            override suspend fun appendForLive(pcm: ByteArray): ByteArray? = withContext(Dispatchers.IO) {
                if(pcm.size.toLong()>seconds*32000L-bytes) return@withContext null
                val packet=encoder?.encode(pcm) ?: pcm
                val payload=if(encoder!=null) DeliveryOpus.frame(packet) else packet
                if(!outbox.append(message.id,payload)) null
                else { bytes+=pcm.size;live?.frame(packet);packet }
            }
            override suspend fun interrupt() = withContext(Dispatchers.IO) {
                live?.finish()
                outbox.interrupt(message.id)
                com.github.devapro.pttdroid.PttLog.w { "DELIVERY RECORDING INTERRUPTED | id=${message.id} | kind=${message.kind} | pcm_bytes=$bytes" }
                publishPending(message.senderDeviceId)
            }
            override suspend fun finish(): Boolean = withContext(Dispatchers.IO) {
                live?.finish()
                val saved=outbox.finish(message.id)!=null
                com.github.devapro.pttdroid.PttLog.i { "DELIVERY RECORDING FINALIZED | id=${message.id} | kind=${message.kind} | pcm_bytes=$bytes | saved=$saved" }
                publishPending(message.senderDeviceId)
                saved
            }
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
        if(settings.tenantId==null || settings.serverMode.isCustom || settings.hostServerEnabled) {liveTransport.configure(emptySet(),null);_manualBacklog.value=emptyList();return@withLock emptyList()}
        val credential=credentials.read() ?: run {
            _directContacts.value=emptyMap(); _directPresence.value=emptyMap(); captureLimits.value=emptyMap(); contactOwner.value=null
            liveTenants=emptySet();opusTenants.value=emptySet();liveTransport.configure(emptySet(),null)
            _manualBacklog.value=emptyList();checkedDevice=null; enabledTenants=emptySet(); _groupEnabled.value=emptySet(); _outgoingPending.value=emptyList()
            return@withLock emptyList()
        }
        withContext(Dispatchers.IO) { publishPending(credential.deviceId) }
        val now=System.currentTimeMillis()
        if(checkedDevice!=credential.deviceId || now>=nextCapabilityCheck) {
            if(checkedDevice!=credential.deviceId) {
                _manualBacklog.value=emptyList()
                _directContacts.value=emptyMap()
                _directPresence.value=emptyMap()
                liveTenants=emptySet();opusTenants.value=emptySet();liveTransport.configure(emptySet(),null)
                _groupEnabled.value=emptySet()
                captureLimits.value=emptyMap()
                contactOwner.value=credential.deviceId
                val cached=withContext(Dispatchers.IO) { contactCache.read(credential.deviceId) }
                if(cached!=null) {
                    _directContacts.value=cached.contacts.mapValues { (tenant,names) -> names.mapIndexed { index,name -> DirectTarget(tenant,name,cached.recipientIds[tenant]?.getOrNull(index)) } }
                    captureLimits.value=cached.maxSeconds
                }
            }
            checkedDevice=credential.deviceId
            enabledTenants=emptySet()
            nextCapabilityCheck=now+20_000
            try {
                val memberIds=tenants.memberships(credential.token).map { it.tenant.id }.toSet()
                _manualBacklog.value=_manualBacklog.value.filter { it.tenantId in memberIds }
                liveTenants=liveTenants.intersect(memberIds)
                opusTenants.value=opusTenants.value.intersect(memberIds)
                _groupEnabled.value=_groupEnabled.value.intersect(memberIds)
                _directContacts.value=_directContacts.value.filterKeys { it in memberIds }
                captureLimits.value=captureLimits.value.filterKeys { it in memberIds }
                enabledTenants=memberIds.filter { tenant ->
                    try {
                        val caps=api.capabilities(tenant,credential)
                        opusTenants.value=if(caps.version==1 && caps.opus) opusTenants.value+tenant else opusTenants.value-tenant
                        liveTenants=if(caps.version==1 && caps.liveDirect) liveTenants+tenant else liveTenants-tenant
                        if(caps.version==1 && caps.group) _groupEnabled.value=_groupEnabled.value+tenant
                        else _groupEnabled.value=_groupEnabled.value-tenant
                        if(caps.version==1 && caps.direct) {
                            captureLimits.value=captureLimits.value+(tenant to caps.maxSeconds.coerceIn(1,3600))
                            _directContacts.value=_directContacts.value+(tenant to api.contacts(tenant,credential).map { DirectTarget(tenant,it.nickname,it.recipientId) })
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
                            _manualBacklog.value=_manualBacklog.value.filter { it.tenantId!=tenant }
                            liveTenants=liveTenants-tenant
                            opusTenants.value=opusTenants.value-tenant
                            _groupEnabled.value=_groupEnabled.value-tenant
                            _directContacts.value=_directContacts.value-tenant
                            captureLimits.value=captureLimits.value-tenant
                        }
                        false
                    }
                    catch(_: Exception) { false }
                }.toSet()
                liveTransport.configure(liveTenants,credential)
                withContext(Dispatchers.IO) { contactCache.write(credential.deviceId,_directContacts.value,captureLimits.value) }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { return@withLock emptyList() }
        }
        liveTransport.configure(liveTenants,credential)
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
        try {
            val attempts=outgoing.flush(credential,available,groupTenants=_groupEnabled.value)
            attention.value=(attention.value-attempts.map { it.id }.toSet())+attempts.filter { it.state==OutgoingAttemptState.REQUIRES_ATTENTION }.map { it.id }
            withContext(Dispatchers.IO) { publishPending(credential.deviceId) }
        }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* retry next pass */ }
        val beforeIncoming=history.records.first().map { it.id }.toSet()
        for(tenant in available) {
            try { incoming.receive(tenant,credential) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* other tenants still get a chance */ }
        }
        val allRecords=history.records.first()
        newIncoming.update { old -> (old+allRecords.filter { it.id !in beforeIncoming && it.delivery?.direction=="IN" && it.unheard }).takeLast(100) }
        if(now>=nextReceiptCheck) {
            nextReceiptCheck=now+30_000
            val sent=allRecords.filter { r -> r.tenantId in available && r.delivery?.direction=="OUT" && r.delivery.deviceId==credential.deviceId &&
                (r.receipt==null || r.receipt.expiresAt>now && r.receipt.slots.any { it.listenedAt==null }) }
            if(sent.isNotEmpty()) {
                repeat(minOf(4,sent.size)) {
                    val record=sent[receiptCursor.mod(sent.size)]
                    receiptCursor=(receiptCursor+1).mod(sent.size)
                    try {
                        val result=kotlinx.coroutines.withTimeoutOrNull(4000) { api.status(requireNotNull(record.tenantId),credential,requireNotNull(record.delivery).messageId) }
                        if(result!=null) history.updateDeliveryReceipt(record.id,com.github.devapro.pttdroid.history.VoiceDeliveryReceipt(result.expiresAt,
                            result.slots.map { slot -> com.github.devapro.pttdroid.history.VoiceSlotReceipt(slot.slot,slot.deliveredBy,slot.deliveredAt,slot.listenedAt) }))
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) { /* Keep last confirmed status. */ }
                }
            }
        }
        val records=allRecords.filter { it.tenantId in available && it.delivery?.deviceId==credential.deviceId && it.delivery.direction=="IN" }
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
        _manualBacklog.value=records.filter { it.unheard }.sortedWith(compareBy({ it.startedAtMs },{ it.id }))
        if(settings.doNotDisturb) emptyList() else records.filter {
            it.unheard && (settings.replayDirectAlreadyListened || it.delivery?.otherClassListened!=true)
        }.sortedWith(compareBy({ it.startedAtMs },{ it.id }))
    }
}
