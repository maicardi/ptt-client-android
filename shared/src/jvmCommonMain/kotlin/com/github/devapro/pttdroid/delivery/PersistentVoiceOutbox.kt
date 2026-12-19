package com.github.devapro.pttdroid.delivery

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class RadioDestination { GROUP, DIRECT }

@Serializable
data class OutgoingVoice(
    val id: String,
    val serverKey: String,
    val senderDeviceId: String,
    val tenantId: String,
    val kind: RadioDestination,
    val destination: String,
    val createdAtMs: Long,
    val codec: String = PCM_CODEC,
    val recipientId: String? = null,
)

data class QueuedVoice(val message: OutgoingVoice, val pcmBytes: Long, val sha256: String, val durationMs: Long = pcmBytes / 32)

/**
 * Single-owner, app-private persistent outbox for Android/Desktop. A separate directory is
 * mandatory: history pruning must never touch these files. Each recording is one file containing
 * metadata and either legacy PCM16LE or framed Opus. Finalization syncs the file and atomically renames within the directory.
 * Interrupted drafts are explicitly recoverable, not silently sent as complete transmissions.
 * Call on an IO dispatcher; the radio recorder must not block waiting for a network send.
 */
class PersistentVoiceOutbox(
    private val directory: File,
    private val maxBytes: Long = 100L * 1024 * 1024,
    private val maxDurationMs: Long = 60L * 60 * 1000,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val active = mutableSetOf<String>()
    private val opusDuration = mutableMapOf<String,Long>()
    init {
        require(maxBytes > 0 && maxDurationMs in 1000..3600000)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot open outbox" }
    }
    private fun validateId(id: String) { require(UUID.fromString(id).toString() == id) }
    private fun draft(id: String): File { validateId(id); return File(directory,"$id.part") }
    private fun ready(id: String): File { validateId(id); return File(directory,"$id.ready") }
    private fun usage(): Long = directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() }
        ?: error("Cannot list outbox")
    private fun header(file: RandomAccessFile): OutgoingVoice {
        val n = file.readInt()
        require(n in 1..8192)
        val bytes = ByteArray(n)
        file.readFully(bytes)
        return json.decodeFromString(OutgoingVoice.serializer(), bytes.decodeToString())
    }

    @Synchronized fun begin(message: OutgoingVoice) {
        require(message.serverKey.isNotBlank() && message.senderDeviceId.isNotBlank() &&
            message.tenantId.isNotBlank() && message.destination.isNotBlank() && message.codec in setOf(PCM_CODEC,OPUS_CODEC))
        val file = draft(message.id)
        check(!file.exists() && !ready(message.id).exists()) { "Message already exists" }
        val metadata = json.encodeToString(OutgoingVoice.serializer(),message).encodeToByteArray()
        require(metadata.size in 1..8192)
        check(4L + metadata.size <= maxBytes - usage()) { "Outbox full" }
        check(file.createNewFile())
        RandomAccessFile(file,"rw").use { f -> f.writeInt(metadata.size); f.write(metadata); f.fd.sync() }
        active.add(message.id)
        if(message.codec==OPUS_CODEC) opusDuration[message.id]=0
    }

    /** Returns false if the configured bound is reached; never evicts an unacknowledged message. */
    @Synchronized fun append(id: String, pcm: ByteArray): Boolean {
        require(id in active && pcm.isNotEmpty())
        val file = draft(id)
        return RandomAccessFile(file,"rw").use { f ->
            val m=header(f)
            val payload = f.length() - f.filePointer
            val duration=if(m.codec==OPUS_CODEC) {
                require(DeliveryOpus.packets(pcm).count()==1)
                requireNotNull(opusDuration[id])+DeliveryOpus.FRAME_MS
            } else {
                require(m.codec==PCM_CODEC && pcm.size%2==0)
                (payload+pcm.size+31)/32
            }
            if (duration > maxDurationMs || pcm.size.toLong() > maxBytes - usage()) false
            else { f.seek(f.length()); f.write(pcm); if(m.codec==OPUS_CODEC) opusDuration[id]=duration; true }
        }
    }

    @Synchronized fun interrupt(id:String) {
        if(id !in active)return
        try { RandomAccessFile(draft(id),"rw").use { it.fd.sync() } }
        finally { active.remove(id);opusDuration.remove(id) }
    }

    @Synchronized fun finish(id: String): QueuedVoice? {
        check(id in active)
        val file = draft(id)
        val count = RandomAccessFile(file,"rw").use { f ->
            val m=header(f)
            val n = f.length() - f.filePointer
            if(m.codec==OPUS_CODEC) DeliveryOpus.scan(f,maxDurationMs) else check(m.codec==PCM_CODEC && n % 2 == 0L)
            f.fd.sync()
            n
        }
        if (count == 0L) {
            check(file.delete()); active.remove(id); opusDuration.remove(id); return null
        }
        check(!ready(id).exists() && file.renameTo(ready(id))) { "Cannot finalize outbox message" }
        active.remove(id)
        opusDuration.remove(id)
        return describe(ready(id))
    }

    private fun describe(file: File): QueuedVoice = RandomAccessFile(file,"r").use { f ->
        val message = header(f)
        validateId(message.id)
        check(file.name == message.id + ".ready")
        val n = f.length() - f.filePointer
        check(n in 1..maxDurationMs*32)
        val start=f.filePointer
        val duration=if(message.codec==OPUS_CODEC) DeliveryOpus.scan(f,maxDurationMs) else { check(message.codec==PCM_CODEC && n%2==0L); n/32 }
        f.seek(start)
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while(true) { val read=f.read(buffer); if(read<0) break; md.update(buffer,0,read) }
        QueuedVoice(message,n,md.digest().joinToString("") { "%02x".format(it.toInt() and 255) },duration)
    }

    @Synchronized fun pending(): List<QueuedVoice> =
        (directory.listFiles() ?: error("Cannot list outbox")).filter { it.isFile && it.name.endsWith(".ready") }
            .map(::describe).sortedWith(compareBy({ it.message.createdAtMs },{ it.message.id }))

    /** Metadata-only view; interrupted drafts remain visible and are never silently sent. */
    @Synchronized fun summaries(owner:String,attention:Set<String>):List<com.github.devapro.pttdroid.domain.PendingVoiceSummary> =
        (directory.listFiles() ?: error("Cannot list outbox")).filter { it.isFile && (it.name.endsWith(".ready") || it.name.endsWith(".part")) }
            .mapNotNull { file ->
                runCatching { RandomAccessFile(file,"r").use { f ->
                    val m=header(f)
                    val interrupted=file.name.endsWith(".part")
                    if(m.senderDeviceId!=owner || m.serverKey!=DirectDeliveryApi.SERVER_KEY || (interrupted && m.id in active)) null
                    else com.github.devapro.pttdroid.domain.PendingVoiceSummary(m.id,m.tenantId,m.kind.name,m.destination,m.createdAtMs,
                        (if(m.codec==OPUS_CODEC) { if(interrupted) (f.length()-f.filePointer).coerceAtLeast(0) else DeliveryOpus.scan(f,maxDurationMs)*32 } else (f.length()-f.filePointer).coerceAtLeast(0)),m.id in attention || interrupted,interrupted)
                } }.getOrNull()
            }.sortedWith(compareBy({it.createdAt},{it.id}))

    @Synchronized fun interruptedDrafts(): List<String> =
        (directory.listFiles() ?: error("Cannot list outbox")).filter { it.isFile && it.name.endsWith(".part") }
            .map { it.name.removeSuffix(".part") }.filter { it !in active }.sorted()

    /** An interrupted draft is recoverable only by the original local radio credential. */
    @Synchronized fun resolveInterrupted(id:String,owner:String,send:Boolean):Boolean {
        if(id in active || !draft(id).isFile) return false
        val message=RandomAccessFile(draft(id),"r").use { header(it) }
        if(message.id!=id || message.senderDeviceId!=owner || message.serverKey!=DirectDeliveryApi.SERVER_KEY) return false
        return if(send) { recoverInterrupted(id);true } else draft(id).delete()
    }

    /** Recovery must be explicitly classified as interrupted by the caller before upload. */
    @Synchronized fun recoverInterrupted(id: String): QueuedVoice? {
        check(id in interruptedDrafts())
        RandomAccessFile(draft(id),"rw").use { f ->
            val m=header(f)
            check(m.id==id)
            val n=f.length()-f.filePointer
            if(m.codec==OPUS_CODEC) opusDuration[id]=DeliveryOpus.scan(f,maxDurationMs,recover=true)
            else { check(m.codec==PCM_CODEC); if(n % 2 != 0L) f.setLength(f.length()-1) }
        }
        active.add(id)
        return finish(id)
    }

    @Synchronized fun readPcm(id: String): ByteArray = RandomAccessFile(ready(id),"r").use { f ->
        val m=header(f)
        check(m.id==id)
        val n=f.length()-f.filePointer
        check(n in 1..maxDurationMs*32 && (m.codec==OPUS_CODEC || m.codec==PCM_CODEC && n%2==0L))
        ByteArray(n.toInt()).also { f.readFully(it) }
    }

    /** Invoke only following an authenticated server ACK for this exact ID and content hash. */
    @Synchronized fun acknowledged(id: String, sha256: String): Boolean {
        val file=ready(id)
        if(!file.exists()) return false
        if(describe(file).sha256!=sha256) return false
        return file.delete()
    }
}
