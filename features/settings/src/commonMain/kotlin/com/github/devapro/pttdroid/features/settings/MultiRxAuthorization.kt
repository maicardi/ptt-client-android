package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.network.ChannelDirectoryClient
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MultiRxAuthorization(repository: SettingsRepository, directory: ChannelDirectoryClient, enabled: Boolean) {
    var show by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (busy || pin.length != 6) return
        val attempt = pin
        busy = true
        failed = false
        scope.launch {
            try { repository.enableMultiRx(directory, attempt); show = false }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false; pin = "" }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.multi_rx_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (enabled) Res.string.multi_rx_enabled else Res.string.multi_rx_disabled),
                style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                if (enabled) scope.launch { repository.disableMultiRx() }
                else { pin = ""; failed = false; show = true }
            }) { Text(stringResource(if (enabled) Res.string.multi_rx_disable else Res.string.multi_rx_enable)) }
        }
    }
    if (show) AlertDialog(
        onDismissRequest = { if (!busy) { show = false; pin = "" } },
        title = { Text(stringResource(Res.string.multi_rx_enable)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.multi_rx_pin_help))
                OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(6); failed = false },
                    singleLine = true, enabled = !busy, label = { Text(stringResource(Res.string.channel_admin_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                if (failed) Text(stringResource(Res.string.multi_rx_auth_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = !busy && pin.length == 6, onClick = ::submit) {
            Text(stringResource(Res.string.multi_rx_enable))
        } },
        dismissButton = { TextButton(enabled = !busy, onClick = { show = false; pin = "" }) {
            Text(stringResource(Res.string.family_cancel))
        } },
    )
}
