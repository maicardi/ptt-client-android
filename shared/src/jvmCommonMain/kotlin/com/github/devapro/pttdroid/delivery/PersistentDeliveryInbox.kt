package com.github.devapro.pttdroid.delivery

import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class StagedDelivery(val tenant: String, val deviceId: String, val delivery: IncomingDelivery)

data class InboxEntry(val metadata: StagedDelivery, val confirmed: Boolean)

/** Dedicated app-private directory, single owner. ACKs are retried after restart even when
 * the server no longer lists an already-confirmed item in /pending. A competing device that
 * loses the slot must never auto-play its staged copy.
 */
class PersistentDeliveryInbox(private val directory: File, private val maxBytes: Long = 100L * 1024 * 1024) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    init { require(maxBytes > 0); check(directory.isDirectory || directory.mkdirs()) }

    private fun key(m: StagedDelivery): String {
        val d=m.delivery
        require(UUID.fromString(d.id).toString()==d.id)
        require(d.slot in setOf("MOBILE","DESKTOP") || d.slot=="device:"+m.deviceId && m.deviceId.matches(Regex("[0-9a-f-]{36}")))
        return d.id+"-"+d.slot.replace(':','-')
    }
    private fun file(m: StagedDelivery, confirmed: Boolean) = File(directory,key(m)+if(confirmed) ".confirmed" else ".staged")
    private fun read(f: File): Pair<StagedDelivery, ByteArray> = RandomAccessFile(f,"r").use { input ->
        val n=input.readInt()
        require(n in 1..16384)
        val header=ByteArray(n).also { input.readFully(it) }
        val m=json.decodeFromString(StagedDelivery.serializer(),header.decodeToString())
        val bytes=input.length()-input.filePointer
        require(bytes==m.delivery.bytes.toLong() && bytes in 2..115200000 && (m.delivery.codec==OPUS_CODEC || m.delivery.codec==PCM_CODEC && bytes%2==0L))
        val pcm=ByteArray(bytes.toInt()).also { input.readFully(it) }
        check(deliveryDigest(pcm)==m.delivery.sha256)
        m to pcm
    }
    @Synchronized fun entries(): List<InboxEntry> =
        (directory.listFiles() ?: error("Cannot list inbox")).filter { it.isFile && (it.name.endsWith(".staged") || it.name.endsWith(".confirmed")) }
            .map { f ->
                val m=RandomAccessFile(f,"r").use { input ->
                    val n=input.readInt(); require(n in 1..16384)
                    val header=ByteArray(n).also { input.readFully(it) }
                    json.decodeFromString(StagedDelivery.serializer(),header.decodeToString())
                }
                val confirmed=f.name.endsWith(".confirmed")
                check(file(m,confirmed).name==f.name)
                InboxEntry(m,confirmed)
            }.sortedWith(compareBy({ it.metadata.delivery.createdAt },{ it.metadata.delivery.id }))

    @Synchronized fun stage(m: StagedDelivery, pcm: ByteArray): Boolean {
        require(m.delivery.kind in setOf("DIRECT","GROUP") && pcm.size==m.delivery.bytes && deliveryDigest(pcm)==m.delivery.sha256)
        if(m.delivery.codec==OPUS_CODEC) DeliveryOpus.packets(pcm).count() else require(m.delivery.codec==PCM_CODEC && pcm.size%2==0)
        val staged=file(m,false); val confirmed=file(m,true)
        for (f in listOf(staged,confirmed)) if(f.exists()) {
            val old=read(f).first
            return old.tenant==m.tenant && old.deviceId==m.deviceId && old.delivery.id==m.delivery.id && old.delivery.sha256==m.delivery.sha256
        }
        val header=json.encodeToString(StagedDelivery.serializer(),m).encodeToByteArray()
        require(header.size in 1..16384)
        val used=(directory.listFiles() ?: error("Cannot list inbox")).sumOf { it.length() }
        val temp=File(directory,key(m)+".tmp")
        if(temp.exists() && !temp.delete()) return false
        if(4L+header.size+pcm.size>maxBytes-used) return false
        try {
            RandomAccessFile(temp,"rw").use { out ->
                out.setLength(0); out.writeInt(header.size); out.write(header); out.write(pcm); out.fd.sync()
            }
            return temp.renameTo(staged)
        } finally { if(temp.exists()) temp.delete() }
    }

    @Synchronized fun confirm(m: StagedDelivery): Boolean {
        val staged=file(m,false); val confirmed=file(m,true)
        if(confirmed.exists()) return read(confirmed).first==m
        return staged.exists() && read(staged).first==m && staged.renameTo(confirmed)
    }
    @Synchronized fun pcm(entry: InboxEntry): ByteArray {
        val (m,pcm)=read(file(entry.metadata,entry.confirmed))
        check(m==entry.metadata)
        return pcm
    }
    @Synchronized fun remove(entry: InboxEntry): Boolean {
        val f=file(entry.metadata,entry.confirmed)
        return f.exists() && read(f).first==entry.metadata && f.delete()
    }
}
