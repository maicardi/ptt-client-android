package com.github.devapro.pttdroid.desktop

import java.awt.Dimension
import java.awt.Frame
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowStateListener
import javax.swing.SwingUtilities

/** Constrain the drawable content, not the native title bar. Restore adult window on unlock. */
internal class ChildWindowRatio(private val window: Frame) : AutoCloseable {
    private val adultSize = window.size
    private val adultMinimum = window.minimumSize
    private val adultState = window.extendedState
    private var active = true
    private var previous = Dimension()
    private val listener = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) = constrain()
    }
    private val stateListener = WindowStateListener {
        if (active && window.extendedState and Frame.MAXIMIZED_BOTH != 0) {
            window.extendedState = Frame.NORMAL
            constrain()
        }
    }
    init {
        window.extendedState = Frame.NORMAL
        val i = window.insets
        window.minimumSize = Dimension(320+i.left+i.right,640+i.top+i.bottom)
        window.addComponentListener(listener)
        window.addWindowStateListener(stateListener)
        SwingUtilities.invokeLater { constrain() }
    }
    private fun constrain() {
        if (!active || !window.isDisplayable) return
        val i = window.insets
        val w = (window.width-i.left-i.right).coerceAtLeast(320)
        val h = (window.height-i.top-i.bottom).coerceAtLeast(640)
        val useWidth = previous.width == 0 || kotlin.math.abs(window.width-previous.width)*2 >= kotlin.math.abs(window.height-previous.height)
        val targetW = if (useWidth) w else h/2
        val target = Dimension(targetW+i.left+i.right,targetW*2+i.top+i.bottom)
        previous = target
        if (window.size != target) window.size = target
    }
    override fun close() {
        active = false
        window.removeComponentListener(listener)
        window.removeWindowStateListener(stateListener)
        window.minimumSize = adultMinimum
        window.size = adultSize
        window.extendedState = adultState
    }
}
