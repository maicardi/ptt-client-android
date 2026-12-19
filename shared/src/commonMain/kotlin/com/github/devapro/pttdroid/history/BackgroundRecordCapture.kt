package com.github.devapro.pttdroid.history

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.audio.AudioConfig
import com.github.devapro.pttdroid.audio.PlaybackCheckpoint
import com.github.devapro.pttdroid.audio.VoicePlayerContract
import com.github.devapro.pttdroid.domain.ForegroundProvider
import com.github.devapro.pttdroid.domain.UtcClock
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Records what the speaker is playing while the app is in the background, so it can be replayed
 * from the history screen later.
 *
 * The floor state is the whole boundary: a remote holder starts a record, releasing (or the
 * session ending) closes one. Foreground-ness is sampled once, at the start — a record that
 * began in the background is finished and saved even if the user opens the app while it is
 * still coming in, because the beginning of it was already missed.
 *
 * Frames are buffered in memory rather than streamed to disk: the cap below bounds the buffer at
 * a few megabytes, and it keeps the whole capture free of file-IO failure modes on the 25 Hz
 * receive path. All the writing happens once, when the record closes.
 */
class BackgroundRecordCapture(
    private val store: HistoryStore,
    private val clock: UtcClock,
    private val isForeground: ForegroundProvider,
    private val scope: CoroutineScope,
    private val maxFrames: Int = DEFAULT_MAX_FRAMES,
    private val player:VoicePlayerContract?=null,
) {
    private class InProgress(
        val holderId: String,
        var senderName: String?,
        val startedAtMs: Long,
        val tenantId: String? = null,
        val channel: Int? = null,
        var unheard: Boolean = false,
        val deliveryId: String? = null,
        val frames: MutableList<ByteArray> = mutableListOf(),
        var playbackEnd:PlaybackCheckpoint?=null,
        var proofValid:Boolean=true,
    )

    private var inProgress: InProgress? = null

    /**
     * Forward every `floor` message. The capture decides by itself whether one starts, re-names
     * or ends a record, so the controller keeps only a single call in its floor handling.
     */
    fun onFloor(holderId: String?, holderName: String?, isSelf: Boolean, tenantId: String? = null, channel: Int? = null, deferred: Boolean = false, deliveryId: String? = null, deliveryStartedAtMs: Long? = null): Boolean {
        val reliableId=deliveryId?.takeIf { tenantId!=null && channel!=null && it.matches(Regex("[0-9a-f-]{36}")) }
        val remoteSpeaker = if (isSelf || holderId == null) null else holderId
        if (remoteSpeaker == null) {
            finish()
            return false
        }
        val active = inProgress
        if (active != null && active.holderId == remoteSpeaker && active.tenantId == tenantId && active.channel == channel && active.deliveryId==reliableId) {
            // A re-announcement of the same holder (e.g. with a name that arrived late) — not a
            // new transmission.
            if (active.senderName == null) active.senderName = holderName
            return false
        }
        // The previous speaker's hold ended without a release, or the floor switched hands
        // directly: close the old record before opening the new one.
        finish(complete=false)
        val foreground=isForeground.isForeground()
        if (reliableId==null && !deferred && foreground) return false
        inProgress = InProgress(remoteSpeaker, holderName, deliveryStartedAtMs?.takeIf { reliableId!=null } ?: clock.nowMs(), tenantId, channel, deferred || (reliableId!=null && !foreground), reliableId)
        return deferred
    }

    /** Forward every inbound audio frame; cheap no-op whenever nothing is being captured. */
    fun onAudioFrame(pcm: ByteArray, audible: Boolean = true,before:PlaybackCheckpoint?=null,after:PlaybackCheckpoint?=null) {
        val active = inProgress ?: return
        if(active.deliveryId!=null) {
            if(!audible)active.unheard=true
            if(!audible || before==null || after==null || before.epoch!=after.epoch || after.sequence-before.sequence!=1L ||
                (active.frames.isNotEmpty() && active.playbackEnd!=before))active.proofValid=false
            active.playbackEnd=after
        }
        active.frames += pcm
        if (active.frames.size >= maxFrames) {
            // The cap is a runaway guard, not an edit: the record is kept, it just ends here.
            // Playback keeps hearing the rest of the transmission live.
            finish(complete=false)
            if (active.unheard && active.deliveryId==null) inProgress = InProgress(active.holderId, active.senderName, clock.nowMs(), active.tenantId, active.channel, true)
        }
    }

    /** The socket went down mid-record: keep what arrived (spec: partials are saved). */
    fun onSessionClosed() {
        // A socket loss can cut the queued audio tail. Do not claim it was heard.
        inProgress?.takeIf { it.deliveryId!=null }?.unheard=true
        finish(complete=false)
    }

    /**
     * We were answered: the user took the floor within the answer window, which means the
     * message(s) were not merely stored but actually responded to, so they leave the history.
     */
    fun onAnsweredBySelf() {
        scope.launch {
            val removed = store.deleteEndedAfter(clock.nowMs() - ANSWER_WINDOW_MS)
            if (removed.isNotEmpty()) PttLog.i { "Answered; dropped ${removed.size} history record(s)" }
        }
    }

    private fun finish(complete:Boolean=true) {
        val active = inProgress ?: return
        inProgress = null
        if (active.frames.isEmpty()) return

        val pcm = ByteArray(active.frames.sumOf { it.size })
        var offset = 0
        for (frame in active.frames) {
            frame.copyInto(pcm, offset)
            offset += frame.size
        }
        val endedAtMs = clock.nowMs()
        val bytesPerSecond =
            (AudioConfig.SAMPLE_RATE_HZ * AudioConfig.CHANNEL_COUNT * AudioConfig.BYTES_PER_SAMPLE).toLong()
        val id = active.deliveryId?.let { "rx-$it" } ?: "rec-${active.startedAtMs}-${Random.nextInt(0x7FFFFFFF).toString(36)}"
        val record = VoiceRecord(
            id = id,
            fileName = if(active.deliveryId!=null) "$id-live.wav" else "$id.wav",
            startedAtMs = active.startedAtMs,
            endedAtMs = endedAtMs,
            durationMs = pcm.size * 1000L / bytesPerSecond,
            sizeBytes = pcm.size.toLong(),
            senderName = active.senderName,
            tenantId = active.tenantId,
            channel = active.channel,
            unheard = active.unheard,
            liveDeliveryId = active.deliveryId,
        )
        scope.launch {
            val end=active.playbackEnd
            val verified=active.deliveryId!=null && complete && !active.unheard && active.proofValid && end!=null && player?.awaitPlayback(end)==true
            val result=if(active.deliveryId!=null)record.copy(unheard=!verified,livePlaybackVerified=verified) else record
            if (!store.addRecord(result, Wav.toWav(pcm))) {
                PttLog.w { "Could not write history record ${record.id}; dropped" }
            }
        }
    }

    companion object {
        /** A record longer than this is capped and closed — nobody's "voicemail" is 2 minutes. */
        const val MAX_RECORDING_MS = 120_000L

        /** [MAX_RECORDING_MS] expressed in whole wire frames, at [AudioConfig.FRAME_BYTES] each. */
        val DEFAULT_MAX_FRAMES: Int =
            (MAX_RECORDING_MS * AudioConfig.SAMPLE_RATE_HZ * AudioConfig.BYTES_PER_SAMPLE / 1000L /
                AudioConfig.FRAME_BYTES).toInt()

        /** How long after a message an answer still deletes it. */
        const val ANSWER_WINDOW_MS = 30_000L
    }
}
