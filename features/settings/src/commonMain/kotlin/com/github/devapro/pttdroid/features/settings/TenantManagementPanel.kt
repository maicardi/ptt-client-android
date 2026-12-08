package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.di.SESSION_SCOPE
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.shared.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

enum class TenantPanelSection { ALL, ACCESS, SUPER_ADMIN, TENANTS, CHANNELS }

@Composable
internal fun TenantManagementPanel(repository: SettingsRepository, defaultName: String, desktop: Boolean, section: TenantPanelSection, onUseTenant: suspend (TenantChannel, String) -> Boolean) {
    val accessPage = section == TenantPanelSection.ALL || section == TenantPanelSection.ACCESS
    val adminPage = section == TenantPanelSection.SUPER_ADMIN
    val tenantsPage = section == TenantPanelSection.ALL || section == TenantPanelSection.TENANTS
    val channelsPage = section == TenantPanelSection.ALL || section == TenantPanelSection.CHANNELS
    val api = remember { TenantApi() }
    val vault = remember(repository) { TenantCredentials(repository) }
    val scope = rememberCoroutineScope()
    val appScope = koinInject<CoroutineScope>(qualifier = SESSION_SCOPE)
    var credential by remember { mutableStateOf<TenantCredential?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val sessions = koinInject<TenantAdminSessions>()
    val lease by sessions.lease.collectAsState()
    var accesses by remember { mutableStateOf<List<TenantAccess>>(emptyList()) }
    var tenants by remember { mutableStateOf<List<TenantInfo>>(emptyList()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var catalog by remember { mutableStateOf<ChannelCatalog?>(null) }
    var devices by remember { mutableStateOf<List<TenantDevice>>(emptyList()) }
    var invites by remember { mutableStateOf<List<TenantInviteInfo>>(emptyList()) }
    var audit by remember { mutableStateOf<List<TenantAudit>>(emptyList()) }
    var issued by remember { mutableStateOf<TenantInvite?>(null) }
    var error by remember { mutableStateOf<StringResource?>(null) }
    var busy by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(defaultName.take(32)) }
    var adminPinConfigured by remember { mutableStateOf<Boolean?>(null) }
    var pinConfirm by remember { mutableStateOf("") }
    var adminPin by remember { mutableStateOf("") }
    var superToken by remember { mutableStateOf("") }
    val superLogin = adminPage
    var savedSuperToken by remember { mutableStateOf<String?>(null) }
    var newTenantName by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { block(); revision++ }
            catch (e: CancellationException) { throw e }
            catch (e: TenantApiException) { error = when (e.status) {
                403 -> Res.string.tenant_denied
                404 -> Res.string.tenant_unavailable
                409 -> Res.string.tenant_conflict
                else -> Res.string.tenant_failed
            } }
            catch (_: Exception) { error = Res.string.tenant_failed }
            finally { busy = false }
        }
    }

    LaunchedEffect(Unit) {
        try {
            credential = vault.read()
            if (desktop && adminPage) {
                savedSuperToken = vault.readSuperAdminToken()
            }
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.tenant_storage_failed }
        finally { loaded = true }
    }
    DisposableEffect(desktop) {
        onDispose {
            // Desktop retains its short-lived lease across settings navigation and saves.
            // Mobile keeps the previous close-to-lock behavior.
            if (!desktop) appScope.launch { sessions.logout() }
        }
    }
    LaunchedEffect(lease) {
        if (lease == null) { issued = null; confirm = null }
    }
    LaunchedEffect(credential, lease, revision) {
        accesses = emptyList()
        tenants = emptyList()
        val active = lease
        try {
            if (adminPage) return@LaunchedEffect
            credential?.let {
                accesses = api.memberships(it.token)
                if (accessPage && accesses.any { row -> row.role == TenantRole.ADMIN || row.mayInvite }) {
                    adminPinConfigured = api.adminPinConfigured(it.token)
                }
            }
            tenants = if (active?.superAdmin == true && (!accessPage || desktop)) {
                api.allTenants(active.token, active.session).filter { !accessPage || !it.suspended }
            } else accesses.map { row -> row.tenant }
            if (!accessPage && active?.superAdmin != true) tenants = tenants.filter { row -> accesses.any { it.tenant.id == row.id && (it.role == TenantRole.ADMIN || it.mayInvite) } }
            if (selected !in tenants.map { it.id }) selected = tenants.firstOrNull()?.id
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.tenant_unavailable }
    }
    LaunchedEffect(selected, credential, lease, revision, tenants) {
        catalog = null; devices = emptyList(); invites = emptyList(); audit = emptyList()
        val id = selected ?: return@LaunchedEffect
        val t = tenants.firstOrNull { it.id == id } ?: return@LaunchedEffect
        if (t.suspended) return@LaunchedEffect
        val active = lease
        val token = if (accessPage && section != TenantPanelSection.ALL) {
            if (desktop && active?.superAdmin == true && accesses.none { it.tenant.id == id }) active.token
            else credential?.token ?: return@LaunchedEffect
        } else active?.token ?: credential?.token ?: return@LaunchedEffect
        try {
            if (accessPage || channelsPage) catalog = api.catalog(token, id)
            if (tenantsPage && active != null && (active.superAdmin || accesses.any { it.tenant.id == id && it.role == TenantRole.ADMIN })) {
                devices = api.devices(active.token, active.session, id)
                invites = api.invites(active.token, active.session, id)
                audit = api.audit(active.token, active.session, id)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.tenant_failed }
    }

    val active = lease
    val directRadio = desktop && accessPage && active?.superAdmin == true
    val current = tenants.firstOrNull { it.id == selected }
    val access = accesses.firstOrNull { it.tenant.id == selected }
    val canAdmin = active != null && (active.superAdmin || access?.role == TenantRole.ADMIN)
    val canInvite = active != null && current != null && !current.suspended &&
        (active.superAdmin || (current.id != "family" && (canAdmin || access?.mayInvite == true)))

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (section == TenantPanelSection.ALL) Text(stringResource(Res.string.tenant_groups), style = MaterialTheme.typography.titleLarge)
        if (accessPage) Text(stringResource(if (directRadio) Res.string.tenant_own_radio_hint else Res.string.tenant_preview_note), style = MaterialTheme.typography.bodySmall)
        if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (directRadio && credential == null) {
            OutlinedTextField(name, { name = it.take(32) }, label = { Text(stringResource(Res.string.tenant_device_name)) }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
        }
        if (!directRadio && accessPage && (active == null || section == TenantPanelSection.ACCESS)) {
            Text(stringResource(Res.string.tenant_activation), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(code, { code = it.trim().take(43) }, label = { Text(stringResource(Res.string.tenant_code)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (credential == null) {
                OutlinedTextField(name, { name = it.take(32) }, label = { Text(stringResource(Res.string.tenant_device_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Button(enabled = loaded && !busy && validInviteCode(code) && name.isNotBlank(),
                onClick = {
                    val submittedCode = code
                    perform {
                        if (credential == null && !vault.canStore()) { error = Res.string.tenant_storage_failed; return@perform }
                        val activated = api.activate(submittedCode, name, existing = credential)
                        if (!vault.store(activated)) { error = Res.string.tenant_storage_failed; return@perform }
                        credential = activated
                        code = ""
                    }
                }) { Text(stringResource(Res.string.tenant_activate)) }
            HorizontalDivider()
        }
        val ordinaryAdmin = accessPage && credential != null && accesses.any { it.role == TenantRole.ADMIN || it.mayInvite }
        if (active == null && (adminPage || ordinaryAdmin)) {
                Text(stringResource(Res.string.tenant_admin_login), style = MaterialTheme.typography.titleMedium)
                if (superLogin && desktop) {
                    if (savedSuperToken == null) {
                        OutlinedTextField(superToken, { superToken = it.trim().take(128) }, label = { Text(stringResource(Res.string.tenant_super_token)) },
                            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    } else {
                        Text(stringResource(Res.string.tenant_super_saved), style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = !busy, onClick = { perform {
                            vault.forgetSuperAdminToken()
                            savedSuperToken = null
                            adminPin = ""; superToken = ""
                        } }) { Text(stringResource(Res.string.tenant_super_forget)) }
                    }
                }
                val newPin = !superLogin && adminPinConfigured == false
                TenantPinField(adminPin, { adminPin = it }, if (newPin) Res.string.tenant_new_pin else Res.string.tenant_admin_pin)
                if (newPin) TenantPinField(pinConfirm, { pinConfirm = it }, Res.string.tenant_pin_confirm)
                Button(enabled = loaded && !busy && adminPin.length == 6 && (if (superLogin && desktop) (savedSuperToken ?: superToken).matches(Regex("[0-9a-fA-F]{64,128}")) else credential != null && adminPinConfigured != null && (!newPin || pinConfirm == adminPin)), onClick = {
                    val isSuper = desktop && superLogin
                    val token = if (isSuper) savedSuperToken ?: superToken else credential?.token.orEmpty()
                    val pin = adminPin
                    adminPin = ""; superToken = ""; pinConfirm = ""
                    perform {
                        if (newPin) { api.enrollAdminPin(token, pin); adminPinConfigured = true }
                        sessions.login(token, pin, isSuper)
                        // Persist only after the server has authenticated the bootstrap token and PIN.
                        if (isSuper && savedSuperToken == null) {
                            if (vault.storeSuperAdminToken(token)) savedSuperToken = token
                            else error = Res.string.tenant_super_save_failed
                        }
                    }
                }) { Text(stringResource(Res.string.tenant_admin_login)) }
        } else if (active != null && (adminPage || (accessPage && !active.superAdmin))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (active.superAdmin) Res.string.tenant_super_admin else Res.string.tenant_admin_session), Modifier.weight(1f))
                OutlinedButton(onClick = { perform { sessions.logout(); issued = null; confirm = null } }, enabled = !busy) { Text(stringResource(Res.string.tenant_logout)) }
            }
        }
        if (!adminPage) {
        HorizontalDivider()
        Text(stringResource(Res.string.tenant_groups), style = MaterialTheme.typography.titleMedium)
        tenants.forEach { tenant ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected == tenant.id, { selected = tenant.id; issued = null; confirm = null }, enabled = !busy)
                Column(Modifier.weight(1f)) {
                    Text(tenant.name)
                    Text(stringResource(if (tenant.suspended) Res.string.tenant_suspended else if (directRadio) {
                        if (accesses.any { it.tenant.id == tenant.id }) Res.string.tenant_own_radio_registered else Res.string.tenant_own_radio_available
                    } else if (tenant.id == "family") Res.string.tenant_primary else Res.string.tenant_group), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (tenantsPage && active?.superAdmin == true && tenants.size < 4) {
            OutlinedTextField(newTenantName, { newTenantName = it.take(64) }, label = { Text(stringResource(Res.string.tenant_new_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(enabled = !busy && newTenantName.isNotBlank(), onClick = {
                val n = newTenantName; newTenantName = ""
                perform { selected = api.createTenant(active.token, active.session, n).id }
            }) { Text(stringResource(Res.string.tenant_create)) }
        }
        if (current != null) {
            Text(current.name, style = MaterialTheme.typography.headlineSmall)
            if (tenantsPage && active?.superAdmin == true) {
                TenantConfigEditor(current, busy) { cfg -> perform { api.configureTenant(active.token, active.session, current.id, cfg) } }
                if (current.id != "family") OutlinedButton(enabled = !busy, onClick = {
                    confirm = { perform { api.deleteTenant(active.token, active.session, current.id); selected = null; issued = null } }
                }) { Text(stringResource(Res.string.tenant_delete)) }
            } else if (tenantsPage && active != null && canAdmin) {
                var renamed by remember(current.id, current.name) { mutableStateOf(current.name) }
                OutlinedTextField(renamed, { renamed = it.take(64) }, label = { Text(stringResource(Res.string.tenant_new_name)) }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && renamed.isNotBlank() && renamed != current.name,
                    onClick = { perform { api.rename(active.token, active.session, current.id, renamed) } }) { Text(stringResource(Res.string.tenant_rename)) }
            }
            catalog?.let { data ->
                if (accessPage && (directRadio || (credential != null && access != null && (active == null || section == TenantPanelSection.ACCESS)))) {
                    var chosen by remember(current.id) { mutableStateOf<Int?>(null) }
                    var expanded by remember(current.id) { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }, enabled = !busy) { Text(data.channels.firstOrNull { it.id == chosen }?.label() ?: stringResource(Res.string.tenant_choose_channel)) }
                        DropdownMenu(expanded, { expanded = false }) {
                            data.channels.filter { it.enabled }.forEach { channel -> DropdownMenuItem(text = { Text(channel.label()) }, onClick = { chosen = channel.id; expanded = false }) }
                        }
                    }
                    val needsEnrollment = directRadio && access == null
                    Button(enabled = loaded && !busy && name.isNotBlank() && data.channels.any { it.id == chosen && it.enabled }, onClick = {
                        val id = chosen ?: return@Button
                        perform {
                            if (needsEnrollment) {
                                val admin = active?.takeIf { it.superAdmin } ?: return@perform
                                // Finish secure storage even if the settings window closes during the request.
                                withContext(NonCancellable) {
                                    val existing = credential
                                    if (existing == null && !vault.canStore()) {
                                        error = Res.string.tenant_storage_failed
                                        return@withContext
                                    }
                                    val enrolled = api.enrollOwnRadio(admin.token, admin.session, current.id, name, existing)
                                    if (existing == null && (!vault.store(enrolled) || vault.read() != enrolled)) {
                                        error = Res.string.tenant_storage_failed
                                        return@withContext
                                    }
                                    check(existing == null || existing == enrolled)
                                    credential = enrolled
                                }
                                if (error != null) return@perform
                            }
                            if (!onUseTenant(TenantChannel(current.id, id), name)) error = Res.string.tenant_failed
                        }
                    }) { Text(stringResource(if (needsEnrollment) Res.string.tenant_own_radio_activate else Res.string.tenant_use_radio)) }
                }
                if (channelsPage && active != null && canAdmin) {
                    Text(stringResource(Res.string.desktop_channels), style = MaterialTheme.typography.titleMedium)
                    TenantChannelEditor(current.id, data, busy) { update ->
                        perform { api.updateChannels(active.token, active.session, current.id, update) }
                    }
                }
            }
            if (tenantsPage && active != null && canInvite) {
                HorizontalDivider()
                Text(stringResource(Res.string.tenant_invites), style = MaterialTheme.typography.titleMedium)
                var inviteAdmin by remember(current.id) { mutableStateOf(false) }
                var delegate by remember(current.id) { mutableStateOf(false) }
                if (active.superAdmin) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(inviteAdmin, { inviteAdmin = it }, enabled = !busy)
                    Text(stringResource(Res.string.tenant_role_admin))
                }
                if (canAdmin && current.memberInvites && current.id != "family") Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(delegate, { delegate = it }, enabled = !busy)
                    Text(stringResource(Res.string.tenant_allow_invites))
                }
                Button(enabled = !busy, onClick = { perform {
                    issued = api.invite(active.token, active.session, current.id, if (inviteAdmin && active.superAdmin) TenantRole.ADMIN else TenantRole.MEMBER, delegate)
                } }) { Text(stringResource(Res.string.tenant_create_invite)) }
            }
            issued?.let { invite ->
                val matrix = remember(invite.code) { InviteQr.encode(invite.code) }
                if (matrix != null) Canvas(Modifier.size(200.dp)) {
                    drawRect(Color.White)
                    val scale = size.width / matrix.size
                    for (y in 0 until matrix.size) for (x in 0 until matrix.size) if (matrix[x,y]) {
                        drawRect(Color.Black, Offset(x * scale, y * scale), Size(scale, scale))
                    }
                }
                SelectionContainer { Text(invite.code) }
                Text(stringResource(Res.string.tenant_invite_expiry), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { issued = null }) { Text(stringResource(Res.string.desktop_cancel)) }
            }
            if (tenantsPage && active != null && canAdmin) {
                invites.forEach { invite ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(invite.id.take(8), Modifier.weight(1f))
                        TextButton(enabled = !busy, onClick = { perform { api.revokeInvite(active.token, active.session, current.id, invite.id); issued = null } }) { Text(stringResource(Res.string.tenant_revoke)) }
                    }
                }
                HorizontalDivider()
                Text(stringResource(Res.string.tenant_devices), style = MaterialTheme.typography.titleMedium)
                devices.forEach { device ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(device.name + " · " + stringResource(if (device.role == TenantRole.ADMIN) Res.string.tenant_role_admin else Res.string.tenant_role_member))
                        if (active.superAdmin) {
                            TextButton(enabled = !busy, onClick = { perform {
                                api.setRole(active.token, active.session, current.id, device.id, if (device.role == TenantRole.ADMIN) TenantRole.MEMBER else TenantRole.ADMIN, false)
                            } }) { Text(stringResource(if (device.role == TenantRole.ADMIN) Res.string.tenant_demote else Res.string.tenant_promote)) }
                        }
                        if (device.role == TenantRole.MEMBER && current.id != "family" && current.memberInvites) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(device.mayInvite, { allowed -> perform { api.setMemberInvite(active.token, active.session, current.id, device.id, allowed) } }, enabled = !busy)
                                Text(stringResource(Res.string.tenant_allow_invites))
                            }
                        }
                        if (active.superAdmin || device.role == TenantRole.MEMBER) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(device.mayMultiRx, { allowed -> perform { api.setMultiRx(active.token, active.session, current.id, device.id, allowed) } }, enabled = !busy)
                                Text(stringResource(Res.string.tenant_rx))
                            }
                            TextButton(enabled = !busy, onClick = { perform { api.disconnectDevice(active.token, active.session, current.id, device.id) } }) { Text(stringResource(Res.string.tenant_disconnect)) }
                            if (active.superAdmin || current.id != "family") TextButton(enabled = !busy, onClick = {
                                confirm = { perform { api.revokeDevice(active.token, active.session, current.id, device.id) } }
                            }) { Text(stringResource(Res.string.tenant_revoke)) }
                        }
                        HorizontalDivider()
                    }
                }
                Text(stringResource(Res.string.tenant_audit), style = MaterialTheme.typography.titleMedium)
                audit.takeLast(20).asReversed().forEach { Text(it.action + " · " + it.actor.take(8), style = MaterialTheme.typography.bodySmall) }
            }
        }
        }
        confirm?.let { action ->
            AlertDialog(onDismissRequest = { confirm = null }, title = { Text(stringResource(Res.string.tenant_confirm)) },
                confirmButton = { TextButton(onClick = { confirm = null; action() }) { Text(stringResource(Res.string.desktop_apply)) } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(Res.string.desktop_cancel)) } })
        }
    }
}

@Composable
private fun TenantPinField(value: String, onChange: (String) -> Unit, label: StringResource) {
    OutlinedTextField(value, { onChange(it.filter { c -> c in '0'..'9' }.take(6)) }, label = { Text(stringResource(label)) },
        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun TenantConfigEditor(tenant: TenantInfo, busy: Boolean, save: (TenantConfiguration) -> Unit) {
    var name by remember(tenant) { mutableStateOf(tenant.name) }
    var limit by remember(tenant) { mutableStateOf(tenant.maxDevices.toString()) }
    var invites by remember(tenant) { mutableStateOf(tenant.memberInvites) }
    var suspended by remember(tenant) { mutableStateOf(tenant.suspended) }
    OutlinedTextField(name, { name = it.take(64) }, label = { Text(stringResource(Res.string.tenant_new_name)) }, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(limit, { limit = it.filter(Char::isDigit).take(4) }, label = { Text(stringResource(Res.string.tenant_limit)) }, modifier = Modifier.fillMaxWidth())
    if (tenant.id != "family") {
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(invites, { invites = it }); Text(stringResource(Res.string.tenant_allow_invites)) }
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(suspended, { suspended = it }); Text(stringResource(Res.string.tenant_suspended)) }
    }
    Button(enabled = !busy && name.isNotBlank() && limit.toIntOrNull()?.let { it in 1..1000 } == true,
        onClick = { save(TenantConfiguration(name, limit.toInt(), invites, suspended)) }) { Text(stringResource(Res.string.desktop_apply)) }
}

@Composable
private fun TenantChannelEditor(tenant: String, catalog: ChannelCatalog, busy: Boolean, save: (ChannelUpdate) -> Unit) {
    var edits by remember(tenant, catalog) { mutableStateOf(catalog.channels.map { ChannelEdit(it.id, it.name, it.enabled, null) }) }
    edits.forEachIndexed { index, edit ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(edit.name, { value -> edits = edits.toMutableList().also { it[index] = edit.copy(name = value.take(64)) } },
                label = { Text(edit.id.toString().padStart(2, '0')) }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(edit.enabled, { value -> edits = edits.toMutableList().also { it[index] = edit.copy(enabled = value) } })
                Text(stringResource(Res.string.tenant_channel_enabled))
            }
            OutlinedTextField(edit.pin.orEmpty(), { value ->
                edits = edits.toMutableList().also { it[index] = edit.copy(pin = value.filter { c -> c in '0'..'9' }.take(4).ifEmpty { null }) }
            }, label = { Text(stringResource(Res.string.tenant_channel_pin)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(edit.pin == "", { clear -> edits = edits.toMutableList().also { it[index] = edit.copy(pin = if (clear) "" else null) } })
                Text(stringResource(Res.string.tenant_remove_pin))
            }
            HorizontalDivider()
        }
    }
    Button(enabled = !busy && edits.all { it.pin == null || it.pin == "" || it.pin?.length == 4 },
        onClick = { save(ChannelUpdate(catalog.revision, edits)) }) { Text(stringResource(Res.string.desktop_apply)) }
}
