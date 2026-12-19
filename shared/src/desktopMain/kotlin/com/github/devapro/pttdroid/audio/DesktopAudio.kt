package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.AudioOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine

/** The `javax.sound.sampled` format matching [AudioConfig] exactly: 16 kHz, mono, signed PCM16LE. */
private val PCM_FORMAT = AudioFormat(
    AudioConfig.SAMPLE_RATE_HZ.toFloat(),
    AudioConfig.BYTES_PER_SAMPLE * 8,
    AudioConfig.CHANNEL_COUNT,
    /* signed = */ true,
    /* bigEndian = */ false,
)

/**
 * Desktop microphone capture via `javax.sound.sampled`, mirroring `:app`'s `VoiceRecorder`
 * (`AudioRecord`) semantics: fixed-size frames, realtime/lossy backpressure on [frames], a
 * symmetric start/stop/release lifecycle.
 *
 * One difference from the Android class shapes this loop: `TargetDataLine.read` short-reads
 * routinely, where `AudioRecord.read` in blocking mode only does so when the recording is
 * stopped or interrupted. Both feed their reads through [FrameAccumulator] for the same reason
 * (`docs/known-issues.md` #5): a short, odd-length frame on the wire would violate the
 * protocol's fixed [AudioConfig.FRAME_BYTES] contract, so reads are assembled into frames
 * instead of emitted straight off one `read` call.
 *
 * No capture device, or a device that refuses to open, is not fatal: [start] then simply never
 * launches a read loop, [frames] stays empty, and the failure is logged exactly once (not per
 * frame) so the app still runs as a listen-only client rather than crashing.
 */
class DesktopVoiceRecorder(private val scope: CoroutineScope) : VoiceRecorderContract {

    private var line: TargetDataLine? = null
    private var readJob: Job? = null
    private var loggedFailure = false

    // Bound the local reserve without throwing away older speech.
    override val frames: Channel<ByteArray> = Channel(capacity=8192)
    @Volatile override var captureError: String?=null
        private set
    @Volatile private var draining=false
    private fun offerCapture(frame:ByteArray) {
        if(!frames.trySend(frame).isSuccess) {
            captureError="Microphone capture buffer full"
            PttLog.w { "Microphone capture buffer full; recording interrupted" }
        }
    }

    private fun ensureLine(): TargetDataLine? {
        line?.let { return it }

        val info = DataLine.Info(TargetDataLine::class.java, PCM_FORMAT)
        if (!AudioSystem.isLineSupported(info)) {
            logFailureOnce { "No capture device supports 16 kHz mono PCM16; running listen-only" }
            return null
        }

        // Matches Android's max(minBufferSize, FRAME_BYTES * 4) depth — javax.sound.sampled has
        // no minimum-buffer-size query of its own, so this is just the floor directly.
        val bufferBytes = AudioConfig.FRAME_BYTES * 4
        val opened = try {
            (AudioSystem.getLine(info) as TargetDataLine).apply { open(PCM_FORMAT, bufferBytes) }
        } catch (e: LineUnavailableException) {
            logFailureOnce(e) { "Could not open capture line; running listen-only" }
            return null
        } catch (e: IllegalArgumentException) {
            logFailureOnce(e) { "Capture line rejected the requested format/buffer; running listen-only" }
            return null
        }

        line = opened
        return opened
    }

    private fun logFailureOnce(throwable: Throwable? = null, message: () -> String) {
        if (loggedFailure) return
        loggedFailure = true
        PttLog.w(throwable, message)
    }

    override fun start() {
        if (readJob?.isActive == true) return
        captureError=null;draining=false
        val targetLine = runCatching { ensureLine() }.getOrNull() ?: run { captureError="Microphone unavailable";return }

        runCatching { targetLine.start() }
            .onFailure {
                captureError="Microphone start failed"
                logFailureOnce(it) { "TargetDataLine.start failed; running listen-only" }
                return
            }

        readJob = scope.launch(Dispatchers.IO) {
            val accumulator = FrameAccumulator()
            val readBuffer = ByteArray(AudioConfig.FRAME_BYTES)
            try {
            while (isActive && captureError==null && targetLine.isOpen && targetLine.isRunning) {
                // Blocks until at least one byte is available; may return fewer bytes than asked
                // for (the short-read case FrameAccumulator exists to handle).
                val read = targetLine.read(readBuffer, 0, readBuffer.size)
                if (read <= 0) continue
                for (frame in accumulator.accumulate(readBuffer.copyOf(read))) {
                    offerCapture(frame)
                }
            }
            if(draining && isActive && captureError==null) accumulator.finishPadded()?.let(::offerCapture)
            else if(isActive && captureError==null) captureError="Microphone stopped unexpectedly"
            } catch(e:Exception) {
                if(isActive && !draining){captureError="Microphone read failed";PttLog.w(e) { "Microphone read failed" }}
            }
        }
    }

    override suspend fun stopAndDrain():List<ByteArray> {
        draining=true
        val job=readJob
        line?.let { l -> if(l.isRunning)runCatching { l.stop() }.onFailure {captureError="Microphone stop failed"} }
        if(job!=null && withTimeoutOrNull(1500){job.join();true}!=true){captureError="Microphone did not stop cleanly";job.cancel()}
        readJob=null
        return drainCapturedFrames()
    }

    override fun stop() {
        readJob?.cancel()
        readJob = null
        line?.let { l -> if (l.isRunning) runCatching { l.stop() } }
    }

    /** Idempotent; safe to call more than once. */
    override fun release() {
        stop()
        line?.let { l -> runCatching { l.close() } }
        line = null
    }
}

/**
 * Desktop playback via `javax.sound.sampled`, mirroring `:app`'s `VoicePlayer` (`AudioTrack`)
 * semantics.
 *
 * Android's `AudioTrack` is fed by `VoicePlayer`'s own drain thread for the same reason
 * `SourceDataLine.write` has no non-blocking mode — it blocks until its internal buffer has room —
 * so [play] never calls it directly; frames instead go through a small dropping
 * channel drained by a dedicated IO coroutine, and a slow or stalled line simply loses late audio
 * rather than backing up the caller.
 *
 * [setVolume] is a software gain ([PcmGain]) rather than a `FloatControl`: `javax.sound.sampled`
 * only offers `MASTER_GAIN`/`VOLUME` when the mixer happens to implement them, they are
 * decibel-scaled with a device-dependent floor, and there is no fallback if a line reports
 * neither. Scaling costs one pass over 640 shorts per 40 ms frame, on the drain coroutine rather
 * than on the network path, and is skipped entirely at full volume — which is the default and
 * therefore the common case. [setOutput] is a no-op here: a desktop's output device is chosen in the
 * operating system and there is no second one to switch to (`domain/canRouteAudioOutput` is
 * `false`, so the UI does not offer the choice in the first place).
 */
class DesktopVoicePlayer(private val scope: CoroutineScope) : VoicePlayerContract {

    @Volatile private var line: SourceDataLine? = null
    private var drainJob: Job? = null
    private var loggedFailure = false

    /**
     * Read by the drain coroutine on every frame and written from the UI thread when the slider
     * moves. `@Volatile` rather than a lock: a torn read is impossible for a `Float` on the JVM,
     * and the worst a stale read can do is play one 40 ms frame at the previous level.
     */
    @Volatile
    private var volume: Float = AppSettings.DEFAULT_PLAYBACK_VOLUME
    @Volatile private var callBlocked=false
    private val backend=LinuxAudioPriority(scope)
    private val priority=AudioPrioritySession(scope,backend,{hasPendingPlayback()})
    private val progress=PlaybackProgress()
    override fun playbackCheckpoint():PlaybackCheckpoint?=if(line!=null && !callBlocked)progress.checkpoint() else null
    override suspend fun awaitPlayback(checkpoint:PlaybackCheckpoint):Boolean=progress.await(checkpoint,playbackTailMs)
    override val deviceVolume get()=priority.deviceVolume
    override val automaticVolumeAvailable get()=priority.automaticVolumeAvailable
    override val callActivity get()=backend.callActivity
    init {
        backend.monitor(priority::refreshVolume)
        Runtime.getRuntime().addShutdownHook(Thread { priority.interrupt();backend.close() })
    }
    override fun configurePriority(settings:AppSettings){backend.configure(settings);priority.configure(settings)}
    override fun setPreferredVolume(volume:Float){priority.setTarget(volume)}
    override fun commitVolume(volume:Float){priority.commitTarget(volume)}
    override fun interruptPriority(){priority.interrupt()}
    override fun setCallBlocked(blocked:Boolean){
        if(callBlocked==blocked)return
        callBlocked=blocked;priority.setBlocked(blocked)
        if(blocked)stop()
    }

    // Recreated on every prepare() so a release() while frames are queued cannot have them played
    // back stale on the next reconnect.
    private data class QueuedFrame(val pcm:ByteArray,val ticket:PlaybackCheckpoint)
    @Volatile private var pending: Channel<QueuedFrame> = newPendingChannel()
    @Volatile private var playbackInFlight = false
    @Volatile private var lastWriteNanos: Long? = null
    @Volatile private var playbackTailMs = 1500L

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun hasPendingPlayback(): Boolean {
        if (playbackInFlight || !pending.isEmpty) return true
        val last = lastWriteNanos ?: return false
        return (System.nanoTime() - last) / 1_000_000 < playbackTailMs
    }

    private fun newPendingChannel(): Channel<QueuedFrame> = Channel(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { progress.invalidate() },
    )

    private fun logFailureOnce(throwable: Throwable? = null, message: () -> String) {
        if (loggedFailure) return
        loggedFailure = true
        PttLog.w(throwable, message)
    }

    /** Idempotent; safe to call more than once. */
    override fun prepare(): Boolean {
        if (line != null) return true

        val info = DataLine.Info(SourceDataLine::class.java, PCM_FORMAT)
        if (!AudioSystem.isLineSupported(info)) {
            logFailureOnce { "No playback device supports 16 kHz mono PCM16; audio will not play" }
            return false
        }

        val bufferBytes = AudioConfig.FRAME_BYTES * 4
        val opened = try {
            (AudioSystem.getLine(info) as SourceDataLine).apply {
                open(PCM_FORMAT, bufferBytes)
                start()
            }
        } catch (e: LineUnavailableException) {
            logFailureOnce(e) { "Could not open playback line; audio will not play" }
            return false
        } catch (e: IllegalArgumentException) {
            logFailureOnce(e) { "Playback line rejected the requested format/buffer; audio will not play" }
            return false
        }

        line = opened
        playbackTailMs = maxOf(1500L, opened.bufferSize.toLong() * 1000 / (AudioConfig.SAMPLE_RATE_HZ * AudioConfig.BYTES_PER_SAMPLE) + 500)
        drainJob = scope.launch(Dispatchers.IO) {
            // Reads the [pending] property every round rather than iterating the channel captured
            // at launch: [stop] swaps the channel out from under it to discard queued frames, and
            // a closed old channel must land the loop back on the new one, not end the job.
            while (isActive) {
                val frame = try {
                    pending.receive()
                } catch (e: ClosedReceiveChannelException) {
                    continue
                }
                playbackInFlight = true
                try {
                    if(priority.beforeWrite() && !callBlocked) {
                        val scaled = PcmGain.scale(frame.pcm, priority.gain())
                        val count=runCatching { opened.write(scaled, 0, scaled.size) }.getOrDefault(-1)
                        if(count==scaled.size)progress.complete(frame.ticket) else progress.invalidate()
                    } else progress.invalidate()
                } finally {
                    lastWriteNanos = System.nanoTime()
                    playbackInFlight = false
                }
            }
        }
        return true
    }

    /** No second output device on a desktop to move to. See the class KDoc. */
    override fun setOutput(output: AudioOutput) = Unit

    /**
     * Cuts off buffered playback at once: swaps [pending] (the frames not yet handed to the
     * line are dropped with the old channel), then `stop()`/`flush()`/`start()` the line —
     * `stop()` alone keeps the buffer for a later resume; `flush()` is what discards it (see the
     * `DataLine.flush` contract), and `start()` leaves the line running so live audio written
     * afterwards is still heard. No-op before [prepare] or after [release]; idempotent.
     */
    override fun stop() {
        progress.invalidate()
        val current = line ?: return
        val old = pending
        pending = newPendingChannel()
        old.close()
        runCatching {
            if (current.isRunning) current.stop()
            current.flush()
            current.start()
        }
    }

    override fun setVolume(volume: Float) {
        setPreferredVolume(volume)
    }

    /** Writes one received frame. No logging here — this runs per audio frame. */
    override fun play(pcm: ByteArray) {
        if (pcm.isEmpty() || callBlocked || line == null) {progress.invalidate();return}
        if(!pending.trySend(QueuedFrame(pcm,progress.submit())).isSuccess)progress.invalidate()
    }

    /**
     * Idempotent; safe to call more than once and from either side of a reconnect.
     *
     * Also resets [loggedFailure]: this player is a process-lifetime Koin singleton, so without
     * the reset a second connection attempt whose line fails for a completely different reason
     * (a device unplugged between calls, say) would be swallowed by the first failure's
     * once-only guard and never reach the log at all.
     */
    override fun release() {
        loggedFailure = false
        progress.invalidate()
        val current = line ?: return
        line = null
        drainJob?.cancel()
        drainJob = null
        pending.close()
        pending = newPendingChannel()
        priority.interrupt()
        runCatching {
            if (current.isRunning) current.stop()
            current.close()
        }
    }
}
