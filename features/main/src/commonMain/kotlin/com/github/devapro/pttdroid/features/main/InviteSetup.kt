package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal expect val inviteWizardAvailable: Boolean
@Composable internal expect fun InviteScanButton(enabled: Boolean, onCode: (String) -> Unit)

@Composable
internal fun InviteSetup(repository: SettingsRepository, defaultName: String, onActivated: () -> Unit, onCustom: () -> Unit) {
    val api = remember { TenantApi() }
    val vault = remember(repository) { TenantCredentials(repository) }
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(defaultName.takeIf { it != AppSettings.DEFAULT_NAME }.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var credential by remember { mutableStateOf<TenantCredential?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<StringResource?>(null) }
    LaunchedEffect(Unit) {
        try { credential = vault.read() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.invite_storage_failed }
        finally { loaded = true }
    }
    fun activate() {
        busy = true; error = null
        scope.launch {
            try {
                withContext(NonCancellable) {
                    var existing = credential
                    if (existing == null) {
                        if (!vault.canStore()) { error = Res.string.invite_storage_failed; return@withContext }
                        existing = if (normalizeShortInvite(code) != null) api.activateNamed(code) else api.activate(code, name)
                        if (!vault.store(existing)) { error = Res.string.invite_storage_failed; return@withContext }
                        credential = existing
                        code = ""
                    }
                    val enrolled = checkNotNull(existing)
                    val profile = try { api.myUser(enrolled.token) } catch (e: TenantApiException) { if (e.status == 404) null else throw e }
                    if (profile != null) name = profile.user.name
                    val access = api.memberships(enrolled.token)
                    val selected = access.firstNotNullOfOrNull { row ->
                        val catalog = api.catalog(enrolled.token, row.tenant.id)
                        catalog.channels.firstOrNull { it.enabled && !it.requiresPin }?.let { TenantChannel(row.tenant.id, it.id) }
                            ?: catalog.channels.firstOrNull { it.enabled }?.let { TenantChannel(row.tenant.id, it.id) }
                    }
                    if (selected == null) { error = Res.string.invite_no_channel; return@withContext }
                    if (!repository.activateTenantMode(selected, name.takeIf { it.isNotBlank() })) { error = Res.string.tenant_denied; return@withContext }
                    onActivated()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: TenantApiException) { error = when (e.status) {
                400, 403 -> Res.string.invite_invalid
                409 -> Res.string.tenant_conflict
                else -> Res.string.invite_network
            } }
            catch (_: Exception) { error = Res.string.invite_network }
            finally { busy = false }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Res.string.invite_setup_title), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(Res.string.invite_setup_hint))
                if (credential == null) {
                    if (code.length == 43 && normalizeShortInvite(code) == null) OutlinedTextField(name, { name = it.take(AppSettings.MAX_NAME_LENGTH) }, label = { Text(stringResource(Res.string.settings_display_name)) }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(code, { code = it.trim().take(43) }, label = { Text(stringResource(Res.string.tenant_code)) }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    InviteScanButton(!busy) { scanned ->
                        if (validInviteCode(scanned)) { code = scanned; error = null }
                        else error = Res.string.invite_scan_invalid
                    }
                }
                if (busy || !loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                Button(onClick = ::activate, enabled = loaded && !busy && (credential != null || (validInviteCode(code) && (normalizeShortInvite(code) != null || name.isNotBlank()))), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (credential == null) Res.string.tenant_activate else Res.string.invite_retry))
                }
                TextButton(onClick = onCustom, enabled = !busy) { Text(stringResource(Res.string.invite_custom)) }
            }
        }
    }
}
