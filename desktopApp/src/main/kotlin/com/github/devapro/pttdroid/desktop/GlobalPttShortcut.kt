package com.github.devapro.pttdroid.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.KeyboardFocusManager
import java.awt.KeyEventDispatcher
import java.util.prefs.Preferences
import javax.swing.Timer
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.SwingConstants

/** X11 only: poll the configured chord, never capture or store unrelated keyboard input. */
internal class GlobalPttShortcut(private val window: Window) : AutoCloseable {
    interface X11 : Library {
        fun XOpenDisplay(name: String?): Pointer?
        fun XCloseDisplay(display: Pointer): Int
        fun XQueryKeymap(display: Pointer, keys: ByteArray): Int
        fun XKeysymToKeycode(display: Pointer, symbol: NativeLong): Byte
    }
    private val prefs = Preferences.userNodeForPackage(GlobalPttShortcut::class.java)
    private var enabled by mutableStateOf(prefs.getBoolean("globalPtt", false))
    private var key by mutableStateOf(prefs.getInt("globalPttKey", KeyEvent.VK_SPACE))
    private var mods by mutableStateOf(prefs.getInt("globalPttMods", KeyEvent.CTRL_DOWN_MASK or KeyEvent.ALT_DOWN_MASK))
    private var available by mutableStateOf(false)
    private var x11: X11? = null
    private var display: Pointer? = null
    private var press: (() -> Boolean)? = null
    private var release: (() -> Unit)? = null
    private var held = false
    private var owns = false
    private var armed = false
    private var recording = false
    private val timer = Timer(25) { poll() }
    init {
        if (System.getenv("DISPLAY") != null && System.getenv("WAYLAND_DISPLAY").isNullOrEmpty()) {
            runCatching {
                val lib = Native.load("X11", X11::class.java)
                val d = lib.XOpenDisplay(null)
                if (d != null) { x11 = lib; display = d; available = true }
            }
        }
        timer.start()
    }
    private fun symbol(code: Int): Long? = when (code) {
        in KeyEvent.VK_A..KeyEvent.VK_Z -> (code+32).toLong()
        in KeyEvent.VK_0..KeyEvent.VK_9 -> code.toLong()
        in KeyEvent.VK_F1..KeyEvent.VK_F12 -> (0xffbe + code-KeyEvent.VK_F1).toLong()
        KeyEvent.VK_SPACE -> 32L
        else -> null
    }
    private val masks = listOf(KeyEvent.CTRL_DOWN_MASK,KeyEvent.ALT_DOWN_MASK,KeyEvent.SHIFT_DOWN_MASK,KeyEvent.META_DOWN_MASK)
    private val symbols = listOf(0xffe3L to 0xffe4L,0xffe9L to 0xffeaL,0xffe1L to 0xffe2L,0xffebL to 0xffecL)
    private fun poll() {
        val lib = x11 ?: return
        val d = display ?: return
        if (recording || !enabled || press == null) { reset(); return }
        try {
            val bits = ByteArray(32)
            lib.XQueryKeymap(d,bits)
            fun down(sym: Long): Boolean {
                val code = lib.XKeysymToKeycode(d,NativeLong(sym)).toInt() and 255
                return code != 0 && (bits[code/8].toInt() and (1 shl (code%8))) != 0
            }
            val main = symbol(key)?.let(::down) == true
            val modifierMatch = masks.indices.all { i ->
                val pair = symbols[i]
                (down(pair.first) || down(pair.second)) == (mods and masks[i] != 0)
            }
            if (!main) { armed = true; if (held) { held=false; end() }; return }
            if (!modifierMatch) { if (held) { held=false; end() }; armed=false; return }
            if (armed && !held) { held=true; armed=false; owns=press?.invoke()==true }
        } catch (_: Exception) { reset(); available=false; enabled=false }
    }
    private fun end() { if (owns) { owns=false; release?.invoke() } }
    private fun reset() { end(); held=false; armed=false }
    fun bind(onPress: () -> Boolean,onRelease: () -> Unit) { reset(); press=onPress; release=onRelease }
    fun unbind() { reset(); press=null; release=null }
    fun matches(event: KeyEvent): Boolean = enabled && available && event.keyCode==key &&
        (masks.fold(0) { a,b -> a or b } and event.modifiersEx) == mods
    private fun persist() { prefs.putBoolean("globalPtt",enabled); prefs.putInt("globalPttKey",key); prefs.putInt("globalPttMods",mods) }
    private fun record(prompt: String) {
        reset()
        recording = true
        val dialog = JDialog(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow ?: window)
        dialog.modalityType = java.awt.Dialog.ModalityType.APPLICATION_MODAL
        dialog.add(JLabel(prompt,SwingConstants.CENTER))
        dialog.setSize(400,110)
        dialog.setLocationRelativeTo(window)
        val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        val dispatcher = KeyEventDispatcher { e ->
            if (e.id != KeyEvent.KEY_PRESSED) false
            else if (e.keyCode == KeyEvent.VK_ESCAPE) { dialog.dispose(); true }
            else {
                val mask = masks.fold(0) { a,b -> a or b } and e.modifiersEx
                if (symbol(e.keyCode) != null && (mask != 0 || e.keyCode in KeyEvent.VK_F1..KeyEvent.VK_F12)) {
                    key=e.keyCode; mods=mask; persist(); dialog.dispose()
                }
                true
            }
        }
        manager.addKeyEventDispatcher(dispatcher)
        try { dialog.isVisible=true } finally { manager.removeKeyEventDispatcher(dispatcher); dialog.dispose(); recording = false; reset() }
    }
    @Composable fun Settings() {
        val prompt = stringResource(Res.string.desktop_hotkey_record_prompt)
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.desktop_hotkey_title))
            Text(stringResource(if (available) Res.string.desktop_hotkey_description else Res.string.desktop_hotkey_unavailable))
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Switch(checked=enabled && available, enabled=available, onCheckedChange={ reset(); enabled=it; persist() })
                Text((KeyEvent.getModifiersExText(mods)+" + "+KeyEvent.getKeyText(key)).trim(' ','+'))
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(enabled=available,onClick={ record(prompt) }) { Text(stringResource(Res.string.desktop_hotkey_record)) }
                Button(onClick={ reset(); enabled=false; key=KeyEvent.VK_SPACE; mods=KeyEvent.CTRL_DOWN_MASK or KeyEvent.ALT_DOWN_MASK; persist() }) {
                    Text(stringResource(Res.string.desktop_hotkey_clear))
                }
            }
        }
    }
    override fun close() { timer.stop(); unbind(); display?.let { x11?.XCloseDisplay(it) }; display=null }
}
