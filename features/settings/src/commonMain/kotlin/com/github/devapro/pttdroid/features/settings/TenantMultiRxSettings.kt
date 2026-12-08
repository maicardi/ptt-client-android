package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.domain.MultiRxCoordinator
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.ui.TenantRxSelection
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TenantMultiRxSettings(repository: SettingsRepository, directory: ChannelDirectoryClient, settings: AppSettings) {
    val primary = TenantChannel(checkNotNull(settings.tenantId), settings.channel)
    val memberships by directory.tenantMemberships.collectAsState()
    val catalogs by directory.tenantCatalogs.collectAsState()
    val coordinator = koinInject<MultiRxCoordinator>()
    val state by coordinator.state.collectAsState()
    val controller = koinInject<com.github.devapro.pttdroid.domain.PttController>()
    val radio by controller.state.collectAsState()
    val presence = com.github.devapro.pttdroid.ui.rememberTenantRxPresence(directory, settings, memberships)
    val primaryPresence = if (radio.isConnected && radio.tenantId == primary.tenantId && radio.channel == primary.channel) mapOf(primary to radio.listeners) else emptyMap()
    val scope = rememberCoroutineScope()
    var draft by remember(settings.tenantRx, primary) { mutableStateOf(settings.tenantRx - primary) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<ChannelAccessIssue?>(null) }
    var pin by remember { mutableStateOf("") }
    var rememberPin by remember { mutableStateOf(false) }
    fun refresh() {
        if (busy) return
        busy = true; error = false
        scope.launch {
            try { directory.refresh(settings) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    LaunchedEffect(primary) { if (memberships.isEmpty() || catalogs[primary.tenantId] == null) refresh() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = ::refresh, enabled = !busy) { Text(stringResource(Res.string.tenant_rx_refresh)) }
            Button(enabled = !busy && draft != settings.tenantRx - primary, onClick = {
                busy = true; saved = false; error = false
                scope.launch {
                    try { saved = repository.setTenantRx(draft - primary); error = !saved }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            }) { Text(stringResource(Res.string.tenant_rx_apply)) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (saved) Text(stringResource(Res.string.tenant_rx_saved))
        if (error) Text(stringResource(Res.string.tenant_failed), color = MaterialTheme.colorScheme.error)
        TenantRxSelection(memberships, catalogs, primary, draft, state, onChange = {
            if (!busy) { draft = it; saved = false }
        }, onPin = { access ->
            pin = ""; rememberPin = false; issue = access
        }, presence = presence + primaryPresence)
    }
    issue?.let { access ->
        AlertDialog(onDismissRequest = { issue = null; pin = "" },
            title = { Text(stringResource(Res.string.channel_enter_pin)) },
            text = { Column {
                OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(4) },
                    label = { Text(stringResource(Res.string.family_pin)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                Row { Checkbox(rememberPin, { rememberPin = it }); Text(stringResource(Res.string.channel_remember_pin)) }
            } },
            confirmButton = { TextButton(enabled = pin.length == 4, onClick = {
                val value = pin; val store = rememberPin
                issue = null; pin = ""
                scope.launch {
                    try { if (!directory.enter(access.channel, value, store, access.tenantId)) error = true }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                }
            }) { Text(stringResource(Res.string.desktop_apply)) } },
            dismissButton = { TextButton(onClick = { issue = null; pin = "" }) { Text(stringResource(Res.string.desktop_cancel)) } })
    }
}
