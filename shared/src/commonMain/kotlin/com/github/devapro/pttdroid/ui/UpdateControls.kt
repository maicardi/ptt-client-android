package com.github.devapro.pttdroid.ui

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.MutableStateFlow

/** Host-owned state, shared with the separate desktop settings window. */
class UpdateControls {
    val request = MutableStateFlow(0)
    val status = MutableStateFlow("idle")
    val installed = MutableStateFlow("")
    val available = MutableStateFlow("")
    val detail = MutableStateFlow("")
    fun checkNow() { request.value += 1 }
}

val LocalUpdateControls = staticCompositionLocalOf<UpdateControls?> { null }

@Composable
fun UpdateControlsContent() {
    val controls = LocalUpdateControls.current ?: return
    val status by controls.status.collectAsState()
    val installed by controls.installed.collectAsState()
    val available by controls.available.collectAsState()
    val detail by controls.detail.collectAsState()
    if (installed.isNotBlank()) Text(stringResource(Res.string.updater_installed, installed))
    if (available.isNotBlank()) Text(stringResource(Res.string.updater_available, available))
    Text(stringResource(when (status) {
        "checking" -> Res.string.updater_checking
        "current" -> Res.string.updater_current
        "available" -> Res.string.updater_found
        "error" -> Res.string.updater_error
        "unsupported" -> Res.string.updater_unsupported
        else -> Res.string.updater_idle
    }))
    if (detail.isNotBlank()) Text(detail)
    OutlinedButton(onClick = controls::checkNow, enabled = status != "checking") {
        Text(stringResource(Res.string.updater_check_now))
    }
}
