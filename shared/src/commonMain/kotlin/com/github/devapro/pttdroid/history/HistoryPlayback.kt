package com.github.devapro.pttdroid.history

import com.github.devapro.pttdroid.audio.AudioConfig
import com.github.devapro.pttdroid.audio.VoicePlayerContract
import com.github.devapro.pttdroid.domain.RadioAudioSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reads a stored record back through the live [VoicePlayerContract].
 *
 * Reusing the player is what makes history obey the speaker/earpiece and volume preferences for
 * free — but it also means a playback pump shares the one AudioTrack with incoming live audio,
 * so the owner (`PttController`) must call [stop] before anything real can be heard; it does.
 * Frames are paced at wire rate ([FRAME_INTERVAL_MS] per [AudioConfig.FRAME_BYTES]) because the
 * player contract is fire-and-forget with a bounded queue — a burst would just be dropped there
 * too, and pacing keeps [stop] responsive to within one frame.
 *
 * [playingId] reports the record id on start and null on stop or natural end, so the owner
 * (`PttController`) can mirror it into `PttState` next to everything else the UI watches.
 */
class HistoryPlayback(
    private val player: VoicePlayerContract,
    private val store: HistoryStore,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    private val _playingId = MutableStateFlow<String?>(null)
    val playingId: StateFlow<String?> = _playingId.asStateFlow()
    private val _meter = MutableStateFlow<RadioAudioSample?>(null)
    val meter = _meter.asStateFlow()

    val latestReceived = store.records.map { rows -> rows.filter { it.delivery?.direction != "OUT" }.maxByOrNull { it.receivedAtMs ?: it.endedAtMs } }
    suspend fun latestRecord():VoiceRecord? = latestReceived.first()
    suspend fun matchingReceived(id:String):VoiceRecord? = store.records.first().firstOrNull {
        it.delivery?.direction!="OUT" && (it.delivery?.messageId==id || it.liveDeliveryId==id)
    }

    /** Cache-only replay never modifies the history or sends a receipt. */
    fun playCached(pcm:ByteArray) {
        job?.cancel()
        _meter.value=null
        _playingId.value=QUICK_REPLAY_ID
        job=scope.launch {
            try {
                if(pcm.isEmpty() || !player.prepare())return@launch
                var offset=0
                while(isActive && offset<pcm.size) {
                    val frame=pcm.copyOfRange(offset,minOf(offset+AudioConfig.FRAME_BYTES,pcm.size))
                    player.play(frame);_meter.value=RadioAudioSample(frame)
                    offset+=AudioConfig.FRAME_BYTES
                    delay(FRAME_INTERVAL_MS)
                }
                player.playbackCheckpoint()?.let { player.awaitPlayback(it) }
            } finally { if(isActive && _playingId.value==QUICK_REPLAY_ID){_meter.value=null;_playingId.value=null} }
        }
    }

    suspend fun firstUnheard(candidates:List<VoiceRecord>):VoiceRecord? {
        val unread=store.records.first().filter { it.unheard }.associateBy { it.id }
        return candidates.firstNotNullOfOrNull { unread[it.id] }
    }

    fun play(request: VoiceRecord, onlyIfUnheard:Boolean=false, verifyCompletion:Boolean=false) {
        job?.cancel()
        _meter.value = null
        job = scope.launch {
            if (!isActive) return@launch
            val record=if(onlyIfUnheard) store.records.first().firstOrNull { it.id==request.id && it.unheard } ?: return@launch else request
            _playingId.value = if(verifyCompletion) QUICK_REPLAY_ID else record.id
            val wav = store.wavOf(record)
            val pcm = wav?.let { Wav.pcmFromWav(it) }
            if (pcm == null || pcm.isEmpty() || !player.prepare()) {
                if (isActive) _playingId.value = null
                return@launch
            }
            val start=player.playbackCheckpoint()
            var offset = 0
            while (isActive && offset < pcm.size) {
                val frame = pcm.copyOfRange(offset, minOf(offset + AudioConfig.FRAME_BYTES, pcm.size))
                player.play(frame)
                _meter.value = RadioAudioSample(frame)
                offset += AudioConfig.FRAME_BYTES
                if (offset < pcm.size) delay(FRAME_INTERVAL_MS)
            }
            // Let the last queued wire frame play before acknowledging completion.
            if (record.unheard || record.delivery?.livePlaybackUnverified==true) delay(FRAME_INTERVAL_MS)
            val completed=if(verifyCompletion || record.delivery?.direction=="IN" || record.liveDeliveryId!=null){
                val end=player.playbackCheckpoint()
                start!=null && end!=null && start.epoch==end.epoch && end.sequence-start.sequence==(pcm.size+AudioConfig.FRAME_BYTES-1L)/AudioConfig.FRAME_BYTES && player.awaitPlayback(end)
            }else true
            if (isActive) {
                if (completed && (record.unheard || record.delivery?.livePlaybackUnverified==true)) store.markListened(record.id)
                _meter.value = null
                _playingId.value = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _meter.value = null
        _playingId.value = null
        // Cancelling the pump only stops *future* writes — the frames already handed to the
        // player sit in its queue and device buffer and play out regardless (a record the user
        // just deleted or stopped). [VoicePlayerContract.stop] discards them.
        player.stop()
    }

    /** True while a pump is running — the interrupt checks in `PttController` read this. */
    val isPlaying: Boolean get() = job?.isActive == true

    companion object {
        const val QUICK_REPLAY_ID = "quick-radio-replay"
        /** 40 ms, the interval [AudioConfig.FRAME_BYTES] of audio at the wire rate represents. */
        const val FRAME_INTERVAL_MS = 40L
    }
}
