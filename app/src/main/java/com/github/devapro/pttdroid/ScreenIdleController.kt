package com.github.devapro.pttdroid

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import com.github.devapro.pttdroid.data.settings.AppSettings

/** Activity-local only. Never writes system brightness or screen timeout settings. */
internal class ScreenIdleController(private val window: Window) {
    private val handler = Handler(Looper.getMainLooper())
    private var policy = ScreenIdlePolicy()
    private var resumed = false
    private var busy = false
    private var lastActivity = 0L
    private val tick = Runnable { update() }

    fun configure(settings: AppSettings) {
        val next = if (settings.childMode) ScreenIdlePolicy(5, true, 15)
        else ScreenIdlePolicy(settings.screenTimeoutMinutes, settings.screenDimEnabled, settings.screenDimPercent)
        if (next != policy) { policy = next; activity() }
    }

    fun resume() { resumed = true; activity() }
    fun pause() {
        resumed = false
        handler.removeCallbacks(tick)
        restore()
    }
    fun activity() {
        lastActivity = SystemClock.elapsedRealtime()
        update()
    }
    fun audioBusy(value: Boolean) {
        if (busy != value) { busy = value; activity() }
    }
    private fun restore() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        brightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }
    private fun brightness(value: Float) {
        val attrs = window.attributes
        if (attrs.screenBrightness != value) {
            attrs.screenBrightness = value
            window.attributes = attrs
        }
    }
    private fun update() {
        handler.removeCallbacks(tick)
        if (!resumed) return
        val elapsed = (SystemClock.elapsedRealtime() - lastActivity).coerceAtLeast(0)
        val decision = policy.decision(elapsed, busy)
        if (decision.keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        brightness(if (decision.dim) policy.dimPercent / 100f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        decision.nextMs?.let { handler.postDelayed(tick, it.coerceAtLeast(1L)) }
    }
}

internal data class ScreenIdleDecision(val keepAwake: Boolean, val dim: Boolean, val nextMs: Long?)
internal data class ScreenIdlePolicy(val minutes: Int = 0, val dimEnabled: Boolean = true, val dimPercent: Int = 15) {
    fun decision(elapsed: Long, busy: Boolean): ScreenIdleDecision {
        if (busy) return ScreenIdleDecision(true, false, null)
        val timeout = if (minutes > 0) minutes * 60_000L else null
        val keep = minutes == -1 || (timeout != null && elapsed < timeout)
        val dim = dimEnabled && elapsed >= 60_000L
        val next = listOfNotNull(timeout?.takeIf { it > elapsed }, 60_000L.takeIf { dimEnabled && it > elapsed }).minOrNull()?.minus(elapsed)
        return ScreenIdleDecision(keep, dim, next)
    }
}
