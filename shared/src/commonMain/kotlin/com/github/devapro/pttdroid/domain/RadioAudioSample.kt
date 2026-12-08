package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.audio.PcmLevel
import kotlin.math.log10
import kotlin.time.TimeSource

/** A short-lived meter observation, independent of session and recording state. */
class RadioAudioSample(pcm: ByteArray) {
    val level = ((20 * log10(PcmLevel.rms(pcm).coerceAtLeast(0.001)) + 60) / 60).toFloat().coerceIn(0f, 1f)
    val observedAt = TimeSource.Monotonic.markNow()
    fun fresh(): Boolean = observedAt.elapsedNow().inWholeMilliseconds < 250
}
