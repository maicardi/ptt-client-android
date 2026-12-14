package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.history.HistoryStore
import com.github.devapro.pttdroid.history.VoiceRecord
import com.github.devapro.pttdroid.history.VoiceDeliveryMetadata
import com.github.devapro.pttdroid.history.Wav

/** Stable history IDs ensure crash-safe retries never append another copy. */
class DeliveryHistory(private val store: HistoryStore,private val liveEvidence:LiveDirectEvidence=LiveDirectEvidence()) {
    suspend fun received(m: StagedDelivery, pcm: ByteArray): Boolean {
        val d=m.delivery
        require(deliveryDigest(pcm)==d.sha256 && pcm.size==d.bytes)
        val id=if(d.kind=="GROUP") "rx-${d.id}" else "rx-${d.id}-${d.slot.replace(':','-')}"
        val decoded=DeliveryOpus.pcm(pcm,d.codec)
        val duration=decoded.size/32L
        val wav=Wav.toWav(decoded)
        val exactLive=d.kind=="DIRECT" && liveEvidence.matches(m)
        return store.addRecord(VoiceRecord(
            id=id,fileName="$id.wav",startedAtMs=d.createdAt,endedAtMs=d.createdAt+duration,
            durationMs=duration,sizeBytes=wav.size.toLong(),senderName=d.senderName,
            receivedAtMs=System.currentTimeMillis(),tenantId=m.tenant,channel=d.destination.toIntOrNull().takeIf { d.kind=="GROUP" },unheard=!exactLive,delivery=VoiceDeliveryMetadata(
                d.id,"IN",d.kind,d.destination,m.deviceId,d.sha256,d.slot,d.senderId,d.otherClassListened,livePlaybackUnverified=exactLive&&!liveEvidence.verified(m))
        ),wav)
    }

    suspend fun sent(queued: QueuedVoice, pcm: ByteArray): Boolean {
        val m=queued.message
        require(deliveryDigest(pcm)==queued.sha256 && pcm.size.toLong()==queued.pcmBytes)
        val id="tx-${m.id}"
        val decoded=DeliveryOpus.pcm(pcm,m.codec)
        val duration=decoded.size/32L
        val wav=Wav.toWav(decoded)
        return store.addRecord(VoiceRecord(
            id=id,fileName="$id.wav",startedAtMs=m.createdAtMs,endedAtMs=m.createdAtMs+duration,
            durationMs=duration,sizeBytes=wav.size.toLong(),tenantId=m.tenantId,channel=m.destination.toIntOrNull().takeIf { m.kind==RadioDestination.GROUP },
            delivery=VoiceDeliveryMetadata(m.id,"OUT",m.kind.name,m.destination,m.senderDeviceId,queued.sha256)
        ),wav)
    }
}
