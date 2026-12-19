package com.github.devapro.pttdroid.audio

import android.annotation.SuppressLint
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Microphone capture, emitting fixed-size PCM frames on [frames].
 *
 * Lifecycle is owned by `PttController`, not by an Activity: the old class allocated a fresh
 * `AudioRecord` on every `create()` without releasing the previous one, never had `destroy()`
 * called at all, and spawned a brand-new unmanaged `CoroutineScope` on every PTT press.
 */
class VoiceRecorder(private val scope: CoroutineScope) : VoiceRecorderContract {

    private var audioRecord: AudioRecord? = null
    private var source=com.github.devapro.pttdroid.data.settings.MicrophoneSource.COMMUNICATION
    @Synchronized override fun setMicrophoneSource(source:com.github.devapro.pttdroid.data.settings.MicrophoneSource) {
        if(this.source==source) return
        release()
        this.source=source
    }
    private var aec: android.media.audiofx.AcousticEchoCanceler? = null
    @Volatile private var wantAec = false
    @Synchronized override fun setEchoCancellation(enabled: Boolean) {
        wantAec = enabled
        // Some Android audio HALs change the capture chain merely when an effect is
        // attached. Manual PTT must not instantiate a disabled AEC on every device.
        if(!enabled) { runCatching { aec?.release() };aec=null }
        else audioRecord?.let { attachAec(it) }
    }
    private fun attachAec(record:AudioRecord) {
        if(!wantAec || aec!=null || !android.media.audiofx.AcousticEchoCanceler.isAvailable()) return
        runCatching { android.media.audiofx.AcousticEchoCanceler.create(record.audioSessionId) }.getOrNull()?.let { effect ->
            aec=effect
            runCatching { effect.enabled=true }
        }
    }
    private var readJob: Job? = null

    // Bounded local-only PCM reserve (about 10 MiB). Never silently evict recorded audio.
    override val frames: Channel<ByteArray> = Channel(capacity = 8192)
    @Volatile override var captureError: String? = null
        private set
    @Volatile private var draining = false
    private fun offer(frame: ByteArray) {
        if (!frames.trySend(frame).isSuccess) {
            captureError = "Microphone capture buffer full"
            Timber.e("Microphone capture buffer full; recording interrupted")
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized private fun ensureRecord(): AudioRecord? {
        audioRecord?.let { return it }

        val minBuffer = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE_HZ,
            AndroidAudioFormat.IN_CHANNEL_MASK,
            AndroidAudioFormat.PCM_ENCODING,
        )
        if (minBuffer == AudioRecord.ERROR || minBuffer == AudioRecord.ERROR_BAD_VALUE) {
            Timber.e("Microphone does not support %d Hz mono PCM16", AudioConfig.SAMPLE_RATE_HZ)
            return null
        }

        // Several frames of slack so a scheduling hiccup does not overrun the hardware buffer.
        val bufferSize = maxOf(minBuffer, AudioConfig.FRAME_BYTES * 4)
        val record = try {
            AudioRecord(
                when(source) {
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.COMMUNICATION -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.STANDARD -> MediaRecorder.AudioSource.MIC
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                },
                AudioConfig.SAMPLE_RATE_HZ,
                AndroidAudioFormat.IN_CHANNEL_MASK,
                AndroidAudioFormat.PCM_ENCODING,
                bufferSize,
            )
        } catch (e: IllegalArgumentException) {
            Timber.e(e, "Could not create AudioRecord")
            return null
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Timber.e("AudioRecord failed to initialise (state=%d)", record.state)
            record.release()
            return null
        }

        Timber.i("AudioRecord ready: source=%s, %d Hz, buffer %d bytes", source.name, AudioConfig.SAMPLE_RATE_HZ, bufferSize)
        audioRecord = record
        attachAec(record)
        return record
    }

    override fun start() {
        if (readJob?.isActive == true) return
        captureError=null
        draining=false
        val record = runCatching { ensureRecord() }.getOrElse { Timber.e(it, "Could not open microphone"); null }
            ?: run { captureError="Microphone unavailable"; return }

        runCatching { record.startRecording() }
            .onFailure { Timber.e(it, "startRecording failed"); captureError="Microphone start failed"; return }

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            captureError="Microphone did not start"
            Timber.e("AudioRecord did not enter RECORDING state")
            return
        }

        readJob = scope.launch(Dispatchers.IO) {
            // Reads go through the frame loop so every emitted frame is exactly
            // AudioConfig.FRAME_BYTES: a short or interrupted read carries its remainder to the
            // next step instead of putting a partial — possibly odd-length, which the protocol
            // rejects outright — frame on the wire, as desktop and iOS capture already do.
            val loop = CaptureFrameLoop(
                source = PcmReadSource { buffer -> record.read(buffer, 0, buffer.size) },
                emit = { frame -> if(isActive) offer(frame) },
            )
            try {
            while (isActive && captureError==null && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                // The read inside step() blocks until the buffer fills, so this loop neither
                // busy-spins nor needs a suspend call to yield; cancellation lands as soon as
                // a read returns.
                val read = loop.step()
                if (read < 0) {
                    if(!draining && isActive) {captureError="Microphone read error $read";Timber.e("AudioRecord.read error %d", read)}
                    break
                }
            }
            if(draining && isActive && captureError==null) loop.finish()
            else if(isActive && captureError==null) captureError="Microphone stopped unexpectedly"
            } catch(e:Exception) {
                if(isActive && !draining) {captureError="Microphone read failed";Timber.e(e,"Microphone read failed")}
            }
        }
    }

    override suspend fun stopAndDrain(): List<ByteArray> {
        draining=true
        val job=readJob
        val record=audioRecord
        if(record!=null && record.recordingState==AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { record.stop() }.onFailure { captureError="Microphone stop failed" }
        }
        if(job!=null && withTimeoutOrNull(1500) { job.join();true }!=true) {
            captureError="Microphone did not stop cleanly";job.cancel()
        }
        readJob=null
        return drainCapturedFrames()
    }

    override fun stop() {
        readJob?.cancel()
        readJob = null
        val record = audioRecord ?: return
        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { record.stop() }
                .onFailure { Timber.d("AudioRecord.stop failed: %s", it.toString()) }
        }
    }

    /** Idempotent; safe to call more than once. */
    @Synchronized override fun release() {
        stop()
        runCatching { aec?.release() }; aec = null
        audioRecord?.let { record ->
            runCatching { record.release() }
                .onFailure { Timber.d("AudioRecord.release failed: %s", it.toString()) }
        }
        audioRecord = null
    }
}
