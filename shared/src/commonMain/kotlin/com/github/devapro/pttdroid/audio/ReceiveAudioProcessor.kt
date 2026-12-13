package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** PCM16LE receiver processing. Never mutates the input (history keeps the original). */
class ReceiveAudioProcessor {
    private val gain = MutableStateFlow(1.0)
    fun reset() { gain.value = 1.0 }

    fun process(pcm: ByteArray, maxGainDb: Int = 24, noiseGate: Boolean = true): ByteArray {
        if (pcm.size < 2) return pcm
        val rms = PcmLevel.rms(pcm)
        val gate = if (noiseGate) ((rms - 0.0007) / 0.0033).coerceIn(0.0, 1.0) else 1.0
        val maximum = 10.0.pow(maxGainDb.coerceIn(6, 30) / 20.0)
        val wanted = if (rms < 0.000001 || gate == 0.0) 1.0
            else (0.18 / rms).coerceIn(0.35, maximum)
        var previous: Double
        var next: Double
        do {
            previous = gain.value
            val smoothing = if (wanted < previous) 0.85 else 0.40
            next = (previous + (wanted - previous) * smoothing).coerceIn(0.35, maximum)
        } while (!gain.compareAndSet(previous, next))
        val out = pcm.copyOf()
        for (i in 0 until pcm.size - 1 step 2) {
            val position = i.toDouble() / maxOf(2, pcm.size - 2)
            val factor = previous.coerceAtMost(maximum) + (next - previous.coerceAtMost(maximum)) * position
            val amplified = PcmLevel.sample(pcm, i) / 32768.0 * factor * gate
            val magnitude = abs(amplified)
            // 4:1 compression above the knee; a hard ceiling catches transients.
            val compressed = if (magnitude > 0.48) 0.48 + (magnitude - 0.48) / 4.0 else magnitude
            val limited = compressed.coerceAtMost(0.85) * if (amplified < 0) -1 else 1
            val sample = (limited * 32767).roundToInt()
            out[i] = sample.toByte()
            out[i + 1] = (sample shr 8).toByte()
        }
        return out
    }
}

object PcmLevel {
    fun sample(pcm: ByteArray, i: Int): Int =
        (((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)).toShort()).toInt()

    fun rms(pcm: ByteArray): Double {
        val n = pcm.size / 2
        if (n == 0) return 0.0
        var sum = 0.0
        for (i in 0 until n * 2 step 2) {
            val x = sample(pcm, i) / 32768.0
            sum += x * x
        }
        return sqrt(sum / n)
    }
}

/** Live and history share this player. The existing volume control remains downstream. */
class EnhancingVoicePlayer(private val delegate: VoicePlayerContract) : VoicePlayerContract by delegate {
    private data class Config(val enabled: Boolean = true, val maxDb: Int = 24, val gate: Boolean = true, val anti: Boolean = false)
    private val config = MutableStateFlow(Config())
    private val processor = ReceiveAudioProcessor()
    private var feedback = FeedbackGuard()
    private val lastPlayback = MutableStateFlow<TimeMark?>(null)

    fun configure(settings: AppSettings) {
        delegate.configurePriority(settings)
        val updated = Config(settings.rxAgcEnabled, settings.rxMaxGainDb, settings.rxNoiseGate, settings.antiFeedback)
        if (config.value != updated) {
            processor.reset()
            config.value = updated
        }
    }

    /** Conservative guard for the native playback queue after the last submitted frame. */
    fun recentlyPlaying(): Boolean =
        delegate.hasPendingPlayback() ||
            (lastPlayback.value?.elapsedNow()?.inWholeMilliseconds?.let { it < 1500 } ?: false)

    /** Diagnostic replay must reflect TX processing, not the receiver's AGC/noise gate. */
    fun playUnprocessed(pcm:ByteArray) {
        lastPlayback.value=TimeSource.Monotonic.markNow()
        delegate.play(pcm)
    }
    override fun play(pcm: ByteArray) {
        if (!recentlyPlaying()) { processor.reset(); feedback = FeedbackGuard() }
        lastPlayback.value = TimeSource.Monotonic.markNow()
        val c = config.value
        // The two exact, locally generated protocol bip frames are intentional, not feedback.
        // Acoustic copies of them are not byte-identical and still go through the guard.
        if (c.anti && AudioConfig.broadcastStartBipFrames().any { it.contentEquals(pcm) }) {
            delegate.play(pcm)
            return
        }
        val finding = if (c.anti) feedback.inspect(pcm) else null
        val wasSuppressed = c.anti && feedback.suppressing
        val safe = if (finding != null) feedback.suppress(pcm, finding) else pcm
        val limited = finding?.tonal == true || wasSuppressed
        // Reset the gain envelope and never boost attenuated or muted feedback.
        if (limited) processor.reset()
        delegate.play(if (c.enabled && !limited) processor.process(safe, c.maxDb, c.gate) else safe)
    }
    override fun stop() { delegate.stop(); processor.reset() }
    override fun release() { delegate.release(); processor.reset() }
}
