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
import kotlinx.coroutines.TimeoutCancellationException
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
    var diagnostic by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { credential = vault.read() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.invite_storage_failed }
        finally { loaded = true }
    }
    fun activate() {
        busy = true; error = null; diagnostic = null
        scope.launch {
            var stage = "credential storage"
            fun report(e: Throwable) {
                // Never print exception messages, request URLs, invitation codes or tokens.
                val types = generateSequence(e) { it.cause }.take(8).map { it::class.simpleName ?: "Exception" }.joinToString(" / ")
                diagnostic = "$stage: $types"
                com.github.devapro.pttdroid.PttLog.w { "Activation failed: $diagnostic" }
            }
            try {
                withContext(NonCancellable) {
                    var existing = credential
                    if (existing == null) {
                        if (!vault.canStore()) { error = Res.string.invite_storage_failed; return@withContext }
                        stage = "HTTPS /activate"
                        existing = api.activateNamed(code)
                        stage = "credential storage"
                        if (!vault.store(existing)) { error = Res.string.invite_storage_failed; return@withContext }
                        credential = existing
                        code = ""
                    }
                    val enrolled = checkNotNull(existing)
                    stage = "HTTPS /me"
                    val profile = try { api.myUser(enrolled.token) } catch (e: TenantApiException) { if (e.status == 404) null else throw e }
                    if (profile != null) name = profile.user.name
                    stage = "HTTPS memberships"
                    val access = api.memberships(enrolled.token)
                    val selected = access.firstNotNullOfOrNull { row ->
                        stage = "HTTPS channels"
                        val catalog = api.catalog(enrolled.token, row.tenant.id)
                        catalog.channels.firstOrNull { it.enabled && !it.requiresPin }?.let { TenantChannel(row.tenant.id, it.id) }
                            ?: catalog.channels.firstOrNull { it.enabled }?.let { TenantChannel(row.tenant.id, it.id) }
                    }
                    if (selected == null) { error = Res.string.invite_no_channel; return@withContext }
                    stage = "local settings"
                    if (!repository.activateTenantMode(selected, name.takeIf { it.isNotBlank() })) { error = Res.string.tenant_denied; return@withContext }
                    onActivated()
                }
            } catch (e: TimeoutCancellationException) { report(e); error = Res.string.invite_network }
            catch (e: CancellationException) { throw e }
            catch (e: TenantApiException) { diagnostic = "$stage: HTTP ${e.status}"; error = when (e.status) {
                400, 403 -> Res.string.invite_invalid
                409 -> Res.string.tenant_conflict
                else -> Res.string.invite_network
            } }
            catch (e: Exception) { report(e); error = Res.string.invite_network }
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
                    OutlinedTextField(code, { code = it.take(32) }, label = { Text(stringResource(Res.string.tenant_code)) }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    InviteScanButton(!busy) { scanned ->
                        if (validInviteCode(scanned)) { code = normalizeShortInvite(scanned).orEmpty(); error = null }
                        else error = Res.string.invite_scan_invalid
                    }
                }
                if (busy || !loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                diagnostic?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Button(onClick = ::activate, enabled = loaded && !busy && (credential != null || validInviteCode(code)), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (credential == null) Res.string.tenant_activate else Res.string.invite_retry))
                }
                TextButton(onClick = onCustom, enabled = !busy) { Text(stringResource(Res.string.invite_custom)) }
            }
        }
    }
}
