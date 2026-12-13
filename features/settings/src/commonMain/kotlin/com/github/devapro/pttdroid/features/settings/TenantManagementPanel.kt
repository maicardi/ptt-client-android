package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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
    val radioPage = section == TenantPanelSection.ACCESS
    val delegatedPage = section == TenantPanelSection.ALL
    val adminPage = section == TenantPanelSection.SUPER_ADMIN
    val tenantsPage = section == TenantPanelSection.ALL || section == TenantPanelSection.TENANTS
    val channelsPage = section == TenantPanelSection.ALL || section == TenantPanelSection.CHANNELS
    val api = remember { TenantApi() }
    val vault = remember(repository) { TenantCredentials(repository) }
    val scope = rememberCoroutineScope()
    val appScope = koinInject<CoroutineScope>(qualifier = SESSION_SCOPE)
    var credential by remember { mutableStateOf<TenantCredential?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var profile by remember(credential) { mutableStateOf<UserProfile?>(null) }
    var ownIssued by remember(credential) { mutableStateOf<TenantInvite?>(null) }
    val sessions = koinInject<TenantAdminSessions>()
    val lease by sessions.lease.collectAsState()
    // Keep the successful snapshot during ordinary refreshes. Clear it on identity/session
    // change, so another principal can never inherit administrative data.
    var accesses by remember(credential, lease) { mutableStateOf<List<TenantAccess>>(emptyList()) }
    var tenants by remember(credential, lease) { mutableStateOf<List<TenantInfo>>(emptyList()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var catalog by remember(selected, credential, lease) { mutableStateOf<ChannelCatalog?>(null) }
    var devices by remember(selected, credential, lease) { mutableStateOf<List<TenantDevice>>(emptyList()) }
    var invites by remember(selected, credential, lease) { mutableStateOf<List<TenantInviteInfo>>(emptyList()) }
    var audit by remember(selected, credential, lease) { mutableStateOf<List<TenantAudit>>(emptyList()) }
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
        val active = lease?.takeUnless { (radioPage || delegatedPage) && it.superAdmin || radioPage }
        try {
            if (adminPage) return@LaunchedEffect
            credential?.let {
                accesses = api.memberships(it.token)
                if (radioPage) {
                    profile = try { api.myUser(it.token) } catch (e: TenantApiException) { if (e.status == 404) null else throw e }
                    profile?.let { row -> name = row.user.name }
                }
                if (delegatedPage && accesses.any { row -> row.role == TenantRole.ADMIN || row.mayInvite }) {
                    adminPinConfigured = api.adminPinConfigured(it.token)
                }
            }
            tenants = if (active?.superAdmin == true && (!accessPage || desktop)) {
                api.allTenants(active.token, active.session).filter { !accessPage || !it.suspended }
            } else accesses.map { row -> row.tenant }
            if (delegatedPage || (!accessPage && active?.superAdmin != true)) tenants = tenants.filter { row -> accesses.any { it.tenant.id == row.id && (it.role == TenantRole.ADMIN || it.mayInvite) } }
            if (selected !in tenants.map { it.id }) selected = tenants.firstOrNull()?.id
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.tenant_unavailable }
    }
    LaunchedEffect(selected, credential, lease, revision, tenants) {
        val id = selected ?: return@LaunchedEffect
        val t = tenants.firstOrNull { it.id == id } ?: return@LaunchedEffect
        if (t.suspended) {
            catalog = null; devices = emptyList(); invites = emptyList(); audit = emptyList()
            return@LaunchedEffect
        }
        val active = lease?.takeUnless { (radioPage || delegatedPage) && it.superAdmin || radioPage }
        val token = if (accessPage && section != TenantPanelSection.ALL) {
            if (desktop && active?.superAdmin == true && accesses.none { it.tenant.id == id }) active.token
            else credential?.token ?: return@LaunchedEffect
        } else active?.token ?: credential?.token ?: return@LaunchedEffect
        try {
            if (accessPage || channelsPage || tenantsPage) catalog = api.catalog(token, id)
            if (tenantsPage && active != null && (active.superAdmin || accesses.any { it.tenant.id == id && it.role == TenantRole.ADMIN })) {
                val refreshedDevices = api.devices(active.token, active.session, id)
                val refreshedInvites = api.invites(active.token, active.session, id)
                val refreshedAudit = api.audit(active.token, active.session, id)
                devices = refreshedDevices; invites = refreshedInvites; audit = refreshedAudit
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = Res.string.tenant_failed }
    }

    val active = lease?.takeUnless { (radioPage || delegatedPage) && it.superAdmin || radioPage }
    val directRadio = desktop && accessPage && active?.superAdmin == true
    val current = tenants.firstOrNull { it.id == selected }
    val access = accesses.firstOrNull { it.tenant.id == selected }
    val canAdmin = active != null && (active.superAdmin || access?.role == TenantRole.ADMIN)
    val canInvite = active != null && current != null && !current.suspended &&
        canAdmin

    Column(verticalArrangement = Arrangement.spacedBy(if (desktop) 6.dp else 10.dp)) {
        if (section == TenantPanelSection.ALL) Text(stringResource(Res.string.tenant_groups), style = MaterialTheme.typography.titleLarge)
        if (radioPage) credential?.let { own ->
            Text(stringResource(Res.string.tenant_this_device) + " · " + own.deviceId.take(8), style = MaterialTheme.typography.titleSmall)
            Text(remember { localDeviceDescription().label() }, style = MaterialTheme.typography.bodySmall)
        }
        if (radioPage) Text(stringResource(if (directRadio) Res.string.tenant_own_radio_hint else Res.string.tenant_preview_note), style = MaterialTheme.typography.bodySmall)
        // A fixed slot avoids moving the entire page when an operation starts/finishes.
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (directRadio && credential == null) {
            OutlinedTextField(name, { name = it.take(32) }, label = { Text(stringResource(Res.string.tenant_device_name)) }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
        }
        if (radioPage && profile != null && credential != null) {
            val own = checkNotNull(credential)
            val snapshot = checkNotNull(profile)
            val limit = snapshot.user.maxDevices
            Text(stringResource(Res.string.account_my_devices), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(Res.string.account_device_count, snapshot.devices.size, limit?.toString() ?: stringResource(Res.string.account_unlimited)))
            snapshot.devices.forEach { device -> key(device.id) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.description?.label() ?: stringResource(Res.string.tenant_device_unknown))
                        Text(if (device.current) stringResource(Res.string.tenant_this_device) else device.id.take(8), style = MaterialTheme.typography.bodySmall)
                    }
                    if (!device.current) TextButton(enabled = !busy, onClick = {
                        confirm = { perform { api.revokeOwnDevice(own.token, device.id); ownIssued = null } }
                    }) { Text(stringResource(Res.string.tenant_revoke)) }
                }
            } }
            Button(enabled = !busy && snapshot.user.selfPair && (limit == null || snapshot.devices.size < limit), onClick = {
                perform { ownIssued = api.pairDevice(own.token) }
            }) { Text(stringResource(Res.string.account_pair_device)) }
            ownIssued?.let { invite ->
                val matrix = remember(invite.code) { InviteQr.encode(invite.code) }
                if (matrix != null) Canvas(Modifier.size(200.dp)) {
                    drawRect(Color.White)
                    val scale = size.width / matrix.size
                    for (y in 0 until matrix.size) for (x in 0 until matrix.size) if (matrix[x,y]) {
                        drawRect(Color.Black, Offset(x * scale, y * scale), Size(scale, scale))
                    }
                }
                SelectionContainer { Text(invite.code, style = MaterialTheme.typography.headlineSmall) }
                Text(stringResource(Res.string.tenant_invite_expiry))
                OutlinedButton(onClick = { ownIssued = null }) { Text(stringResource(Res.string.desktop_cancel)) }
            }
            HorizontalDivider()
        }
        if (!directRadio && radioPage && (credential == null || profile == null)) {
            Text(stringResource(Res.string.tenant_activation), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(code, { code = it.trim().take(43) }, label = { Text(stringResource(Res.string.tenant_code)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (credential == null && code.length == 43 && normalizeShortInvite(code) == null) {
                OutlinedTextField(name, { name = it.take(32) }, label = { Text(stringResource(Res.string.tenant_device_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Button(enabled = loaded && !busy && validInviteCode(code) && ((credential == null && normalizeShortInvite(code) != null) || (normalizeShortInvite(code) == null && name.isNotBlank())),
                onClick = {
                    val submittedCode = code
                    perform {
                        if (credential == null && !vault.canStore()) { error = Res.string.tenant_storage_failed; return@perform }
                        val activated = if (normalizeShortInvite(submittedCode) != null) api.activateNamed(submittedCode) else api.activate(submittedCode, name, existing = credential)
                        if (!vault.store(activated)) { error = Res.string.tenant_storage_failed; return@perform }
                        credential = activated
                        code = ""
                    }
                }) { Text(stringResource(Res.string.tenant_activate)) }
            HorizontalDivider()
        }
        val ordinaryAdmin = delegatedPage && credential != null && accesses.any { it.role == TenantRole.ADMIN || it.mayInvite }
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
                val canSubmit = loaded && !busy && adminPin.length == 6 && (if (superLogin && desktop) (savedSuperToken ?: superToken).matches(Regex("[0-9a-fA-F]{64,128}")) else credential != null && adminPinConfigured != null && (!newPin || pinConfirm == adminPin))
                fun submit() {
                    if (!canSubmit || busy) return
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
                }
                TenantPinField(adminPin, { adminPin = it }, if (newPin) Res.string.tenant_new_pin else Res.string.tenant_admin_pin,
                    enabled = !busy, onSubmit = ::submit)
                if (newPin) TenantPinField(pinConfirm, { pinConfirm = it }, Res.string.tenant_pin_confirm, enabled = !busy, onSubmit = ::submit)
                Button(enabled = canSubmit, onClick = ::submit) { Text(stringResource(Res.string.tenant_admin_login)) }
        } else if (active != null && (adminPage || (accessPage && !active.superAdmin))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (active.superAdmin) Res.string.tenant_super_admin else Res.string.tenant_admin_session), Modifier.weight(1f))
                OutlinedButton(onClick = { perform { sessions.logout(); issued = null; confirm = null } }, enabled = !busy) { Text(stringResource(Res.string.tenant_logout)) }
            }
        }
        if (delegatedPage && loaded && !busy && tenants.isEmpty()) Text(stringResource(Res.string.settings_delegated_none))
        if (!adminPage) {
        HorizontalDivider()
        Text(stringResource(if (desktop) Res.string.tenant_tenants_section else Res.string.tenant_groups), style = MaterialTheme.typography.titleMedium)
        tenants.forEach { tenant -> key(tenant.id) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected == tenant.id, { selected = tenant.id; issued = null; confirm = null }, enabled = !busy)
                Column(Modifier.weight(1f)) {
                    Text(tenant.name)
                    Text(stringResource(if (tenant.suspended) Res.string.tenant_suspended else if (directRadio) {
                        if (accesses.any { it.tenant.id == tenant.id }) Res.string.tenant_own_radio_registered else Res.string.tenant_own_radio_available
                    } else if (tenant.id == "family") Res.string.tenant_primary else Res.string.tenant_group), style = MaterialTheme.typography.bodySmall)
                }
            }
        } }
        if (tenantsPage && active?.superAdmin == true && tenants.size < 4) {
            OutlinedTextField(newTenantName, { newTenantName = it.take(64) }, label = { Text(stringResource(Res.string.tenant_new_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(enabled = !busy && newTenantName.isNotBlank(), onClick = {
                val n = newTenantName; newTenantName = ""
                perform { selected = api.createTenant(active.token, active.session, n).id }
            }) { Text(stringResource(Res.string.tenant_create)) }
        }
        if (current != null) {
            if (section != TenantPanelSection.CHANNELS) Text(current.name, style = MaterialTheme.typography.titleLarge)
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
                if (radioPage && credential != null && access != null) {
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
                    if (!desktop) Text(stringResource(Res.string.desktop_channels), style = MaterialTheme.typography.titleMedium)
                    TenantChannelEditor(current.id, data, busy, desktop) { update ->
                        perform { api.updateChannels(active.token, active.session, current.id, update) }
                    }
                }
            }
            if (tenantsPage && active != null && canInvite) {
                HorizontalDivider()
                Text(stringResource(Res.string.tenant_invites), style = MaterialTheme.typography.titleMedium)
                var invitedName by remember(current.id) { mutableStateOf("") }
                OutlinedTextField(invitedName, { invitedName = it.take(32) }, label = { Text(stringResource(Res.string.account_invite_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && invitedName.isNotBlank(), onClick = { perform {
                    issued = api.inviteNamedUser(active.token, active.session, current.id, invitedName).invite
                    invitedName = ""
                } }) { Text(stringResource(Res.string.tenant_create_invite)) }
                var guestName by remember(current.id) { mutableStateOf("") }
                var guestKind by remember(current.id) { mutableStateOf(GuestDestination.CHANNEL) }
                var target by remember(current.id, guestKind) { mutableStateOf("") }
                var hours by remember(current.id) { mutableStateOf(24L) }
                var hoursExpanded by remember { mutableStateOf(false) }
                var targetExpanded by remember { mutableStateOf(false) }
                Text(stringResource(Res.string.account_guest_create), style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(guestName, { guestName = it.take(32) }, label = { Text(stringResource(Res.string.account_guest_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(guestKind == GuestDestination.CHANNEL, { guestKind = GuestDestination.CHANNEL })
                    Text(stringResource(Res.string.account_guest_channel))
                    RadioButton(guestKind == GuestDestination.DIRECT, { guestKind = GuestDestination.DIRECT })
                    Text(stringResource(Res.string.account_guest_direct))
                }
                val targets = if (guestKind == GuestDestination.CHANNEL) catalog?.channels.orEmpty().filter { it.enabled }.map { it.id.toString() to it.label() }
                    else devices.map { it.name }.distinct().map { it to it }
                Box {
                    OutlinedButton(onClick = { targetExpanded = true }, enabled = !busy) {
                        Text(targets.firstOrNull { it.first == target }?.second ?: stringResource(Res.string.account_guest_target))
                    }
                    DropdownMenu(targetExpanded, { targetExpanded = false }) {
                        targets.forEach { row -> DropdownMenuItem(text = { Text(row.second) }, onClick = { target = row.first; targetExpanded = false }) }
                    }
                }
                Text(stringResource(Res.string.account_guest_hours))
                Box {
                    OutlinedButton(onClick = { hoursExpanded = true }, enabled = !busy) { Text(hours.toString()) }
                    DropdownMenu(hoursExpanded, { hoursExpanded = false }) {
                        listOf(1L, 3L, 24L, 168L, 720L, 8760L).forEach { n -> DropdownMenuItem(text = { Text(n.toString()) }, onClick = { hours = n; hoursExpanded = false }) }
                    }
                }
                Button(enabled = !busy && guestName.isNotBlank() && targets.any { it.first == target }, onClick = { perform {
                    val guest = api.inviteGuest(active.token, active.session, current.id, guestName, guestKind, target, hours)
                    issued = TenantInvite(guest.invite.id, guest.token, guest.invite.expiresAt)
                    guestName = ""
                } }) { Text(stringResource(Res.string.account_guest_create)) }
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
                devices.forEach { device -> key(device.id) {
                    val self = device.id == credential?.deviceId
                    val protectedSelf = self && active.superAdmin
                    TenantDeviceRow(device, busy, desktop, self, protectedSelf,
                        onRole = if (active.superAdmin && (!protectedSelf || device.role != TenantRole.ADMIN)) ({
                            perform { api.setRole(active.token, active.session, current.id, device.id,
                                if (device.role == TenantRole.ADMIN) TenantRole.MEMBER else TenantRole.ADMIN, false) }
                        }) else null,
                        onInvites = if (device.role == TenantRole.MEMBER && current.id != "family" && current.memberInvites && (!protectedSelf || !device.mayInvite)) ({ allowed ->
                            perform { api.setMemberInvite(active.token, active.session, current.id, device.id, allowed) }
                        }) else null,
                        onMultiRx = if ((active.superAdmin || device.role == TenantRole.MEMBER) && (!protectedSelf || !device.mayMultiRx)) ({ allowed ->
                            perform { api.setMultiRx(active.token, active.session, current.id, device.id, allowed) }
                        }) else null,
                        onDisconnect = if (!protectedSelf && (active.superAdmin || device.role == TenantRole.MEMBER)) ({
                            perform { api.disconnectDevice(active.token, active.session, current.id, device.id) }
                        }) else null,
                        onRevoke = if (!protectedSelf && (active.superAdmin || (device.role == TenantRole.MEMBER && current.id != "family"))) ({
                            confirm = { perform { api.revokeDevice(active.token, active.session, current.id, device.id) } }
                        }) else null)
                    HorizontalDivider()
                } }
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
private fun TenantPinField(value: String, onChange: (String) -> Unit, label: StringResource,
    enabled: Boolean = true, onSubmit: () -> Unit) {
    OutlinedTextField(value, { onChange(it.filter { c -> c in '0'..'9' }.take(6)) },
        label = { Text(stringResource(label)) }, enabled = enabled,
        visualTransformation = PasswordVisualTransformation(), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth().onPreviewKeyEvent { event ->
            if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                if (event.type == KeyEventType.KeyUp) onSubmit()
                true
            } else false
        })
}

@Composable
private fun TenantDeviceRow(device: TenantDevice, busy: Boolean, desktop: Boolean, self: Boolean, protectedSelf: Boolean,
    onRole: (() -> Unit)?, onInvites: ((Boolean) -> Unit)?, onMultiRx: ((Boolean) -> Unit)?,
    onDisconnect: (() -> Unit)?, onRevoke: (() -> Unit)?) {
    val role = stringResource(if (device.role == TenantRole.ADMIN) Res.string.tenant_role_admin else Res.string.tenant_role_member)
    val identity: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(device.name + if (self) " (" + stringResource(Res.string.tenant_this_device) + ")" else "",
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(role + " · " + device.id.take(8), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val description = if (self) remember { localDeviceDescription() } else device.description
            Text(description?.label() ?: stringResource(Res.string.tenant_device_unknown),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (protectedSelf) Text(stringResource(Res.string.tenant_self_protected), style = MaterialTheme.typography.labelSmall)
        }
    }
    val actions: @Composable () -> Unit = {
        if (onRole != null) TextButton(enabled = !busy, onClick = onRole,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)) {
            Text(stringResource(if (device.role == TenantRole.ADMIN) Res.string.tenant_demote_short else Res.string.tenant_promote_short))
        }
        if (onMultiRx != null || protectedSelf) Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(device.mayMultiRx, onMultiRx, enabled = !busy && onMultiRx != null)
            Text(stringResource(Res.string.tenant_rx), style = MaterialTheme.typography.bodySmall)
        }
        if (onDisconnect != null) TextButton(enabled = !busy, onClick = onDisconnect,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)) {
            Text(stringResource(Res.string.tenant_disconnect))
        }
        if (onRevoke != null) TextButton(enabled = !busy, onClick = onRevoke,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)) {
            Text(stringResource(Res.string.tenant_revoke), color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactSingleRow = desktop && maxWidth >= 600.dp
        Column {
            if (compactSingleRow) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    identity(Modifier.weight(1f))
                    actions()
                }
            } else {
                identity(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    // On narrower screens use a wrap-capable compact action group below the identity.
                    TenantDeviceActionsWrapped(actions)
                }
            }
            if (onInvites != null || (protectedSelf && device.mayInvite)) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(device.mayInvite, onInvites, enabled = !busy && onInvites != null)
                Text(stringResource(Res.string.tenant_allow_invites), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TenantDeviceActionsWrapped(actions: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) { actions() }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TenantChannelEditor(tenant: String, catalog: ChannelCatalog, busy: Boolean, desktop: Boolean, save: (ChannelUpdate) -> Unit) {
    var edits by remember(tenant, catalog) { mutableStateOf(catalog.channels.map { ChannelEdit(it.id, it.name, it.enabled, null) }) }
    if (desktop) Text(stringResource(Res.string.tenant_channel_compact_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    edits.forEachIndexed { index, edit -> key(edit.id) {
        val original = catalog.channels.firstOrNull { it.id == edit.id }
        fun update(next: ChannelEdit) { edits = edits.toMutableList().also { it[index] = next } }
        val channelName: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(edit.name, { update(edit.copy(name = it.take(64))) }, singleLine = true,
                label = { Text(edit.id.toString().padStart(2, '0')) }, enabled = !busy, modifier = modifier)
        }
        val enabledControl: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(edit.enabled, { update(edit.copy(enabled = it)) }, enabled = !busy)
                Text(stringResource(if (desktop) Res.string.tenant_enabled_short else Res.string.tenant_channel_enabled), style = MaterialTheme.typography.bodySmall)
            }
        }
        val pinControl: @Composable () -> Unit = {
            OutlinedTextField(edit.pin.orEmpty(), { value ->
                update(edit.copy(pin = value.filter { c -> c in '0'..'9' }.take(4).ifEmpty { null }))
            }, label = { Text("PIN") }, placeholder = {
                if (original?.requiresPin == true) Text("••••")
            }, visualTransformation = PasswordVisualTransformation(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                enabled = !busy && edit.pin != "", modifier = Modifier.width(92.dp))
        }
        val removeControl: @Composable () -> Unit = {
            // Only a PIN already stored on the server can be removed. Keep an undo action
            // until Apply commits the change; the API uses an empty string for removal.
            Box(modifier = if (desktop) Modifier.width(144.dp) else Modifier,
                contentAlignment = Alignment.CenterEnd) {
                if (original?.requiresPin == true) {
                    val pendingRemoval = edit.pin == ""
                    OutlinedButton(enabled = !busy,
                        onClick = { update(edit.copy(pin = if (pendingRemoval) null else "")) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(stringResource(if (pendingRemoval) Res.string.tenant_undo_remove_pin else Res.string.tenant_remove_pin),
                            color = if (!pendingRemoval && !busy) MaterialTheme.colorScheme.error else Color.Unspecified,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (desktop && maxWidth >= 520.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    channelName(Modifier.weight(1f))
                    enabledControl()
                    pinControl()
                    removeControl()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    channelName(Modifier.fillMaxWidth())
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        enabledControl()
                        pinControl()
                        removeControl()
                    }
                }
            }
        }
        HorizontalDivider()
    } }
    Button(enabled = !busy && edits.all { it.pin == null || it.pin == "" || it.pin?.length == 4 },
        onClick = { save(ChannelUpdate(catalog.revision, edits)) }) { Text(stringResource(Res.string.desktop_apply)) }
}
