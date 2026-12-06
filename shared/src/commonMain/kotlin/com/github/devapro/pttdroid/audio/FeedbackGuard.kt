package com.github.devapro.pttdroid.audio

import kotlin.math.*

/** A conservative tonal-feedback detector, not a neural speech recognizer. PCM is 16 kHz. */
class FeedbackGuard {
    private var lastBin = -1
    private var count = 0
    private var notchHz = 0.0
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    data class Finding(val tonal: Boolean, val confirmed: Boolean, val hz: Double, val speechLike: Boolean)

    fun inspect(pcm: ByteArray): Finding {
        val n = minOf(pcm.size / 2, 1024)
        if (n < 128 || PcmLevel.rms(pcm) < 0.001) {
            count = 0; lastBin = -1
            return Finding(false, false, 0.0, false)
        }
        val real = DoubleArray(1024)
        val imag = DoubleArray(1024)
        var mean = 0.0
        for (i in 0 until n) mean += PcmLevel.sample(pcm, i * 2)
        mean /= n
        for (i in 0 until n) real[i] = (PcmLevel.sample(pcm, i * 2) - mean) * (0.5 - 0.5 * cos(2 * PI * i / (n - 1)))
        var j = 0
        for (i in 1 until 1024) {
            var bit = 512
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val t = real[i]; real[i] = real[j]; real[j] = t }
        }
        var len = 2
        while (len <= 1024) {
            val a = -2 * PI / len
            val wr = cos(a); val wi = sin(a)
            for (i in 0 until 1024 step len) {
                var r = 1.0; var q = 0.0
                for (k in 0 until len / 2) {
                    val u = i + k; val v = u + len / 2
                    val tr = r * real[v] - q * imag[v]; val ti = r * imag[v] + q * real[v]
                    real[v] = real[u] - tr; imag[v] = imag[u] - ti
                    real[u] += tr; imag[u] += ti
                    val nr = r * wr - q * wi; q = r * wi + q * wr; r = nr
                }
            }
            len *= 2
        }
        val power = DoubleArray(512) { real[it] * real[it] + imag[it] * imag[it] }
        val total = power.sum().coerceAtLeast(1.0)
        var best = 12
        for (i in 13..440) if (power[i] > power[best]) best = i
        val ratio = (best-2..best+2).sumOf { power[it] } / total
        val band = (7..240).sumOf { power[it] } / total
        val tonal = ratio >= 0.78
        count = if (tonal) { if (abs(best - lastBin) <= 2) count + 1 else 1 } else 0
        lastBin = if (tonal) best else -1
        return Finding(tonal, count >= 3, best * 16000.0 / 1024, band >= 0.38 && !tonal)
    }

    /** Notch only after a stable narrow-band peak; preserves the rest of the spectrum. */
    fun suppress(pcm: ByteArray, finding: Finding): ByteArray {
        if (!finding.tonal) { notchHz = 0.0; x1=0.0; x2=0.0; y1=0.0; y2=0.0; return pcm }
        if (!finding.confirmed) return pcm
        if (abs(notchHz - finding.hz) > 40.0) { notchHz=finding.hz; x1=0.0; x2=0.0; y1=0.0; y2=0.0 }
        val w = 2 * PI * notchHz / 16000
        val alpha = sin(w) / (2 * 18.0)
        val b0 = 1 / (1 + alpha); val b1 = -2 * cos(w) * b0
        val a2 = (1 - alpha) * b0
        val out = pcm.copyOf()
        for (i in 0 until pcm.size - 1 step 2) {
            val x = PcmLevel.sample(pcm, i).toDouble()
            val y = b0*x + b1*x1 + b0*x2 - b1*y1 - a2*y2
            x2=x1; x1=x; y2=y1; y1=y
            val v=y.roundToInt().coerceIn(-32768,32767)
            out[i]=v.toByte(); out[i+1]=(v shr 8).toByte()
        }
        return out
    }
}
