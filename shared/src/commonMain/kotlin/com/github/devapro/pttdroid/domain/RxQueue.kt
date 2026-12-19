package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.audio.AudioConfig
import com.github.devapro.pttdroid.audio.PlaybackCheckpoint

data class RxSpeaker(val channel: Int, val channelName: String, val sender: String?, val tenantId: String? = null, val tenantName: String? = null)
internal data class RxSource(val channel: Int, val primary: Boolean, val tenantId: String? = null)
internal data class RxFrame(val speaker: RxSpeaker, val pcm: ByteArray)
internal data class RxArchive(val speaker: RxSpeaker, val startedAt: Long, val frames: List<ByteArray>, val unheard: Boolean = false, val deliveryId: String? = null, val playbackEnd:PlaybackCheckpoint?=null)

/**
 * FIFO of transmissions (ordered by floor arrival, not completion). Only the head can play.
 * The five-minute cap limits unplayed PCM, not history. Dropped messages continue being
 * recorded. One long transmission is archived in bounded two-minute chunks.
 * All access is serialized by the owning coordinator's mutex.
 */
internal class RxQueue(
    private val now: () -> Long,
    private val archive: (RxArchive) -> Unit,
    private val maxFrames: Int = 7_500,
    private val archiveFrames: Int = 3_000,
) {
    private class Message(val speaker: RxSpeaker, val holder: String?, var started: Long, var deferred: Boolean = false, val deliveryId: String? = null) {
        val pending = ArrayDeque<ByteArray>()
        val recording = mutableListOf<ByteArray>()
        var ended = false
        var skipped = false
        var incomplete = false
        var saved = false
        var playbackEnd:PlaybackCheckpoint?=null
        var playbackFrames=0
        var proofValid=true
    }
    private val open = mutableMapOf<RxSource, Message>()
    private val fifo = ArrayDeque<Message>()
    private var buffered = 0
    private var lastDequeued:Message?=null

    val current: RxSpeaker? get() { prune(); return fifo.firstOrNull()?.speaker }
    val waiting: Int get() { prune(); return (fifo.size - 1).coerceAtLeast(0) }
    val busy: Boolean get() { prune(); return fifo.isNotEmpty() || open.isNotEmpty() }
    val pendingFrames: Int get() = buffered

    fun begin(source: RxSource, holder: String, speaker: RxSpeaker, deferred: Boolean = false, deliveryId: String? = null, startedAt: Long? = null): Boolean {
        val reliableId=deliveryId?.takeIf { source.tenantId!=null && it.matches(Regex("[0-9a-f-]{36}")) }
        if (open[source]?.let { it.holder==holder && it.deliveryId==reliableId }==true) return false
        finish(source)
        val message = Message(speaker, holder, startedAt?.takeIf { reliableId!=null } ?: now(), deferred,reliableId)
        open[source] = message
        if (!deferred) fifo.addLast(message)
        return deferred
    }

    fun audio(source: RxSource, speaker: RxSpeaker, pcm: ByteArray, deferred: Boolean = false): Boolean {
        if (pcm.size != AudioConfig.FRAME_BYTES) return false
        val first = open[source] == null
        val message = open[source] ?: Message(speaker, null, now(), deferred).also {
            open[source] = it
            if (!deferred) fifo.addLast(it)
        }
        if (deferred && !message.deferred) {
            message.deferred = true
            buffered -= message.pending.size
            message.pending.clear()
            fifo.remove(message)
        }
        // A reliable burst has one provisional ID. Retain at most the first bounded
        // segment for comparison, never create extra history rows for its later chunks.
        if(message.deliveryId==null || message.recording.size<archiveFrames) message.recording.add(pcm)
        else message.incomplete=true
        if (message.deliveryId==null && message.recording.size >= archiveFrames) save(message)
        if (!message.skipped && !message.deferred) {
            message.pending.addLast(pcm)
            buffered++
            while (buffered > maxFrames) {
                val oldest = fifo.firstOrNull { it.pending.isNotEmpty() } ?: break
                buffered -= oldest.pending.size
                oldest.pending.clear()
                oldest.skipped = true
                fifo.remove(oldest)
                if(oldest.ended && oldest.deliveryId!=null) save(oldest)
            }
        }
        return first && deferred
    }

    fun finish(source: RxSource, interrupted: Boolean = false) {
        val message = open.remove(source) ?: return
        message.ended = true
        if(interrupted && message.deliveryId!=null) message.incomplete=true
        if(message.deliveryId==null || message.deferred || message.skipped || message.pending.isEmpty()) save(message)
        prune()
    }

    private fun save(message: Message) {
        if (message.recording.isEmpty() || message.saved) return
        val unheard=message.deferred || (message.deliveryId!=null && (message.incomplete || message.skipped || message.pending.isNotEmpty()))
        val proof=message.playbackEnd.takeIf { !unheard && message.proofValid && message.playbackFrames==message.recording.size }
        archive(RxArchive(message.speaker, message.started, message.recording.toList(), unheard,message.deliveryId,proof))
        if(message.deliveryId!=null) message.saved=true
        message.recording.clear()
        message.started = now()
    }

    private fun prune() {
        while (fifo.firstOrNull()?.let { it.ended && it.pending.isEmpty() } == true) {
            val done=fifo.removeFirst()
            if(done.deliveryId!=null) save(done)
        }
    }

    fun next(): RxFrame? {
        prune()
        val message = fifo.firstOrNull() ?: return null
        val pcm = message.pending.removeFirstOrNull() ?: return null
        buffered--
        lastDequeued=message
        return RxFrame(message.speaker, pcm)
    }

    fun notePlayback(before:PlaybackCheckpoint?,after:PlaybackCheckpoint?) {
        val message=lastDequeued ?: return
        lastDequeued=null
        if(before==null || after==null || before.epoch!=after.epoch || after.sequence-before.sequence!=1L ||
            (message.playbackFrames>0 && message.playbackEnd!=before))message.proofValid=false
        message.playbackFrames++
        message.playbackEnd=after
    }

    fun interruptPlayback() { fifo.firstOrNull()?.incomplete=true }

    fun clear() {
        open.keys.toList().forEach { finish(it,interrupted=true) }
        for(message in fifo) if(message.deliveryId!=null) {message.incomplete=true;save(message)}
        fifo.clear()
        buffered = 0
    }
}
