package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.ImeAction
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
    val focus = remember(issue) { FocusRequester() }
    fun submit() {
        if (busy || pin.length != 4) return
        val attempt = pin
        val persist = rememberPin
        busy = true
        failed = false
        scope.launch {
            try { onSubmit(attempt, persist) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true; pin = "" }
            finally { busy = false }
        }
    }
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
                // Choose whether to remember the PIN before entering the fourth digit.
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(rememberPin, { rememberPin = it }, enabled = !busy)
                    Text(stringResource(Res.string.channel_remember_pin))
                }
                Text(stringResource(Res.string.channel_vault_note), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(pin, { value ->
                    if (!busy) {
                        pin = value.filter { c -> c in '0'..'9' }.take(4)
                        failed = false
                        if (pin.length == 4) submit()
                    }
                }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.focusRequester(focus).onPreviewKeyEvent { event ->
                        if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                            if (event.type == KeyEventType.KeyDown) submit()
                            true
                        } else false
                    },
                    label = { Text("PIN") }, enabled = !busy)
                LaunchedEffect(issue, busy) { if (!busy) focus.requestFocus() }
                if (failed) Text(stringResource(Res.string.channel_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = pin.length == 4 && !busy, onClick = ::submit) { Text(stringResource(Res.string.channel_join)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(Res.string.family_cancel)) } },
    )
}
