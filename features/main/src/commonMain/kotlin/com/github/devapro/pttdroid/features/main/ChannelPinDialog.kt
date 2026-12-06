package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.network.ChannelAccessIssue
import com.github.devapro.pttdroid.network.ChannelInfo
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

@Composable internal fun ChannelPinDialog(issue: ChannelAccessIssue, info: ChannelInfo?, onDismiss: () -> Unit, onSubmit: suspend (String, Boolean) -> Boolean) {
    var pin by remember(issue) { mutableStateOf("") }
    var rememberPin by remember(issue) { mutableStateOf(true) }
    var busy by remember(issue) { mutableStateOf(false) }
    var failed by remember(issue) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(info?.label() ?: issue.channel.toString().padStart(2,'0')) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(when(issue.code) {
                    "channel_pin_invalid" -> Res.string.channel_pin_invalid
                    "channel_pin_rate_limited" -> Res.string.channel_rate_limited
                    else -> Res.string.channel_enter_pin
                }))
                OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(4) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    label = { Text("PIN") }, enabled = !busy)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(rememberPin, { rememberPin = it }, enabled = !busy)
                    Text(stringResource(Res.string.channel_remember_pin))
                }
                Text(stringResource(Res.string.channel_vault_note), style = MaterialTheme.typography.bodySmall)
                if (failed) Text(stringResource(Res.string.channel_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = pin.length == 4 && !busy, onClick = {
            busy = true
            scope.launch {
                try { onSubmit(pin, rememberPin) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true }
                finally { busy = false }
            }
        }) { Text(stringResource(Res.string.channel_join)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(Res.string.family_cancel)) } },
    )
}
