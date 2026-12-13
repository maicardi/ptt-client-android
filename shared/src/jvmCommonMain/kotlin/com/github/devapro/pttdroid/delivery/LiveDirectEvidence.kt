package com.github.devapro.pttdroid.delivery

import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer

/**
 * Bounded, app-private fingerprints of complete previews. Older fingerprints only suppress
 * automatic replay; a verified native playback checkpoint can also enable the listened receipt
 * after durable audio and server delivery ACK.
 * Corrupt/missing proof files fail open to replay, not to skipping a message.
 */
class LiveDirectEvidence(
    private val file:File?=null,
    private val clock:()->Long={System.currentTimeMillis()},
) {
    @Serializable private data class Key(val tenant:String,val owner:String,val id:String,val slot:String,val sender:String)
    @Serializable private data class Proof(val key:Key,val sha:String,val bytes:Int,val at:Long,val audioCodec:String=PCM_CODEC,val verifiedPlayback:Boolean=false)
    private val codec=ListSerializer(Proof.serializer())
    private val json=Json {ignoreUnknownKeys=true}
    private val entries=LinkedHashMap<Key,Proof>()
    private val active=mutableSetOf<Key>()
    private val retention=30L*86_400_000
    private val capacity=2048
    init {
        runCatching {
            val f=file ?: return@runCatching
            if(!f.isFile || f.length()>2_000_000L) return@runCatching
            val rows=json.decodeFromString(codec,f.readText())
            for(p in rows.takeLast(capacity)) {
                if(valid(p) && clock()-p.at in 0..retention) entries[p.key]=p
            }
        }
    }
    private fun valid(p:Proof)=p.bytes in 3..115_200_000 && (p.audioCodec==OPUS_CODEC || p.audioCodec==PCM_CODEC && p.bytes%1280==0) &&
        p.key.slot in setOf("MOBILE","DESKTOP") && p.key.tenant.isNotBlank() &&
        p.key.owner.isNotBlank() && p.key.id.isNotBlank() && p.key.sender.isNotBlank() &&
        p.sha.matches(Regex("[0-9a-f]{64}"))
    private fun save() {
        val target=file ?: return
        // Failure only loses the optimization across restart; the actual inbox is independent.
        runCatching {
            val dir=checkNotNull(target.absoluteFile.parentFile)
            check(dir.isDirectory || dir.mkdirs())
            val bytes=json.encodeToString(codec,entries.values.toList()).encodeToByteArray()
            require(bytes.size<=2_000_000)
            val tmp=File.createTempFile("live-proof-",".tmp",dir)
            try {
                FileOutputStream(tmp).use {it.write(bytes);it.fd.sync()}
                check(tmp.renameTo(target))
            } finally {if(tmp.exists())tmp.delete()}
        }
    }
    @Synchronized fun begin(tenant:String,owner:String,id:String,slot:String,sender:String) {
        active.add(Key(tenant,owner,id,slot,sender))
    }
    @Synchronized fun end(tenant:String,owner:String,id:String,slot:String,sender:String) {
        active.remove(Key(tenant,owner,id,slot,sender))
    }
    @Synchronized fun remember(tenant:String,owner:String,id:String,slot:String,sender:String,sha:String,bytes:Int,audioCodec:String=PCM_CODEC,verifiedPlayback:Boolean=false) {
        val now=clock()
        val key=Key(tenant,owner,id,slot,sender)
        val p=Proof(key,sha,bytes,now,audioCodec,verifiedPlayback)
        if(!valid(p))return
        entries.entries.removeIf {now-it.value.at !in 0..retention}
        entries.remove(key)
        entries[key]=p
        while(entries.size>capacity)entries.remove(entries.keys.first())
        save()
    }
    private fun key(m:StagedDelivery)=Key(m.tenant,m.deviceId,m.delivery.id,m.delivery.slot,m.delivery.senderId)
    @Synchronized fun inProgress(m:StagedDelivery):Boolean = m.delivery.kind=="DIRECT" && key(m) in active
    @Synchronized fun verified(m:StagedDelivery):Boolean = matches(m) && entries[key(m)]?.verifiedPlayback==true
    @Synchronized fun matches(m:StagedDelivery):Boolean {
        if(m.delivery.kind!="DIRECT")return false
        val proof=entries[key(m)] ?: return false
        return clock()-proof.at in 0..retention && m.delivery.codec==proof.audioCodec && m.delivery.bytes==proof.bytes && m.delivery.sha256==proof.sha
    }
}
