package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChildModeSettings(repository: SettingsRepository, needsPin: Boolean, onEnabled: suspend () -> Unit) {
    var dialog by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.child_settings_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(Res.string.child_settings_hint))
            Button(enabled = !busy, onClick = { pin = ""; confirm = ""; error = false; dialog = true }) { Text(stringResource(Res.string.child_settings_enable)) }
        }
    }
    if (dialog) AlertDialog(
        onDismissRequest = { if (!busy) { dialog = false; pin = ""; confirm = "" } },
        title = { Text(stringResource(Res.string.child_settings_enable)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (needsPin) {
                    OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(4) }, label = { Text(stringResource(Res.string.family_pin)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(confirm, { confirm = it.filter { c -> c in '0'..'9' }.take(4) }, label = { Text(stringResource(Res.string.family_pin_confirm)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                } else Text(stringResource(Res.string.child_settings_hint))
                if (error) Text(stringResource(Res.string.family_save_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (!needsPin || (pin.length == 4 && pin == confirm)), onClick = {
                busy = true
                scope.launch {
                    try {
                        if (needsPin) check(repository.configureChildMode(pin)) else repository.enableChildMode()
                        pin = ""; confirm = ""; dialog = false
                        onEnabled()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            }) { Text(stringResource(Res.string.child_settings_enable)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { dialog = false; pin = ""; confirm = "" }) { Text(stringResource(Res.string.desktop_cancel)) } },
    )
}
