package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarHost
import com.github.devapro.pttdroid.ui.LocalPttUiEffects
import com.github.devapro.pttdroid.features.api.settings.LocalCloseSettingsWindow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.LanguageMode
import com.github.devapro.pttdroid.data.settings.applyLanguagePreference
import com.github.devapro.pttdroid.data.settings.ServerAddress
import com.github.devapro.pttdroid.data.settings.ServerMode
import com.github.devapro.pttdroid.data.settings.ThemeMode
import com.github.devapro.pttdroid.features.api.settings.SettingsAction
import com.github.devapro.pttdroid.features.api.settings.SettingsFormState
import com.github.devapro.pttdroid.features.api.settings.SettingsState
import com.github.devapro.pttdroid.features.api.settings.SettingsEdit
import com.github.devapro.pttdroid.shared.resources.*
import com.github.devapro.pttdroid.ui.theme.PTTdroidTheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Relay address, identity, channel, broadcast-start bip and the two hands-free toggles.
 * The server address being editable at all is the point — it used to be a LAN IP compiled into
 * the socket class. It is a choice rather than a permanent pair of fields, though: most people
 * never have a reason to touch it, so Default folds it away and only Custom shows the box.
 *
 * Either way the screen shows the exact URL it will dial. For a self-hosted relay, "which address
 * is this thing actually using" is the entire first-run debugging story, and it was previously
 * only discoverable from logcat — which is also what makes it safe for the address field to infer
 * a port from a pasted scheme, since the inference is spelled out before it can be saved.
 *
 * Save sits in a bottom bar rather than at the end of the scroll, so it is reachable with the
 * keyboard up and without hunting for it.
 *
 * The screen is a pure function of [SettingsState] — every field renders `state.form.x` and every
 * edit is emitted as `onAction(SettingsAction.EditSettings(SettingsEdit.X(...)))` rather than
 * held locally. Local state here (the previous `remember(settings)` holders) is what let an
 * unrelated settings write while this screen was open silently wipe in-progress edits;
 * [SettingsFormState] is the single source of truth now, seeded once when Settings is opened.
 */
val LocalDesktopShortcutSettings = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }
internal val LocalMicrophoneTestController=staticCompositionLocalOf<com.github.devapro.pttdroid.domain.PttController?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsState,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
    // Defaults to this platform's own capability so Android/desktop callers (and existing tests)
    // need no change; iOS's App() (in :ui-shell) also relies on this default. See
    // domain/PlatformCapabilities.kt — InternalPttServer (the thing this setting turns on) has no
    // iOS actual at all.
    canHostRelay: Boolean = com.github.devapro.pttdroid.domain.canHostRelay,
    canShowFloatingButton: Boolean = com.github.devapro.pttdroid.domain.canShowFloatingButton,
    canUseHardwareButtons: Boolean = com.github.devapro.pttdroid.domain.canUseHardwareButtons,
    onOpenChannelAdmin: (() -> Unit)? = null,
    multiRxSettings: (@Composable () -> Unit)? = null,
    tenantPanel: (@Composable (TenantPanelSection) -> Unit)? = null,
    tenantAdminActive: Boolean = false,
    childModePanel: (@Composable () -> Unit)? = null,
    diagnostics: com.github.devapro.pttdroid.network.AudioDiagnostics = com.github.devapro.pttdroid.network.AudioDiagnostics(),
    radio: com.github.devapro.pttdroid.domain.PttState = com.github.devapro.pttdroid.domain.PttState(),
) {
    // The form exists exactly while the Settings screen is up (see SettingsState.form); the
    // host only renders this branch once OpenSettingsReducer has seeded it, and renders
    // nothing in its place otherwise — never a half-rendered form.
    val form = state.form ?: return

    // R9: the language chosen in the still-unsaved form relabels this screen immediately,
    // without Save and without touching persistence.
    //
    // `stringResource()` resolves against the process default locale, but every lookup here
    // caches its last resolution (and the whole screen is a pure function of the state, so a
    // language edit invalidates nothing on its own) — the label refresh therefore needs both
    // levers, applied during composition rather than from a `LaunchedEffect`, exactly like the
    // host roots (`desktopApp/Main.kt`, `:ui-shell`'s `App.kt`) apply a *persisted* change:
    //   1. `applyLanguagePreference` swaps the locale the string tables resolve against;
    //   2. `key(displayLanguage)` discards and re-composes the screen subtree, so every
    //      `stringResource` call below re-runs instead of reusing its cached string.
    // A discarded subtree is safe here precisely because nothing lives in it: the values are all
    // in `form`. On leaving the screen — closed unsaved, or saved — the `onDispose` restores the
    // language this screen was entered with, so a never-saved choice can never leak into the
    // rest of the app; a saved change then lands through the persisted path (Android
    // `recreate()`, desktop/iOS `key(language)` at the root) as before. On iOS
    // `applyLanguagePreference` only takes effect at next launch (no runtime locale lever —
    // see its iosMain actual), so the labels there keep waiting for the restart.
    val separateWindow = LocalCloseSettingsWindow.current != null
    // Locale is process-wide on desktop: previewing an unsaved locale would alter the live radio.
    val displayLanguage = if (separateWindow) form.stored.languageMode else form.languageMode
    val entryLanguage = remember { displayLanguage }
    if (!separateWindow) {
        remember(displayLanguage) { applyLanguagePreference(displayLanguage) }
        DisposableEffect(Unit) {
            onDispose { applyLanguagePreference(entryLanguage) }
        }
    }

    key(displayLanguage) {
        SettingsScreenContent(
            form = form,
            canDrawOverlay = state.canDrawOverlay,
            canHostRelay = canHostRelay,
            canShowFloatingButton = canShowFloatingButton,
            canUseHardwareButtons = canUseHardwareButtons,
            onOpenChannelAdmin = onOpenChannelAdmin,
            multiRxSettings = multiRxSettings,
            tenantPanel = tenantPanel,
            tenantAdminActive = tenantAdminActive,
            childModePanel = childModePanel,
            diagnostics = diagnostics,
            radio = radio,
            onAction = onAction,
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreenContent(
    form: SettingsFormState,
    canDrawOverlay: Boolean,
    canHostRelay: Boolean,
    canShowFloatingButton: Boolean,
    canUseHardwareButtons: Boolean,
    onOpenChannelAdmin: (() -> Unit)?,
    multiRxSettings: (@Composable () -> Unit)?,
    tenantPanel: (@Composable (TenantPanelSection) -> Unit)?,
    tenantAdminActive: Boolean,
    childModePanel: (@Composable () -> Unit)?,
    diagnostics: com.github.devapro.pttdroid.network.AudioDiagnostics,
    radio: com.github.devapro.pttdroid.domain.PttState,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier,
) {
    val endpointUrl = form.toSettings().displayUrl()
    val shortcuts = LocalDesktopShortcutSettings.current
    val desktop = shortcuts != null
    val grouped = desktop || tenantPanel != null
    var section by remember { mutableStateOf(if (tenantPanel != null && form.stored.requiresInvite) 6 else 0) }
    var mobileMenu by remember { mutableStateOf(false) }
    var delegated by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val pageScrolls = remember { List(8) { ScrollState(0) } }
    val sectionLabels = listOf(Res.string.desktop_general, Res.string.desktop_audio, Res.string.tenant_rx, Res.string.desktop_radio, Res.string.desktop_shortcuts, Res.string.desktop_about) +
        if (tenantPanel != null) listOf(Res.string.tenant_access_section, Res.string.settings_web_admin) else emptyList()
    val availableSections = sectionLabels.indices.filter { desktop || it != 4 }
    LaunchedEffect(sectionLabels.size) { if (section !in availableSections) section = 0 }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { if (desktop) SnackbarHost(LocalPttUiEffects.current.snackbarHostState) },
        topBar = {
            if (!desktop) TopAppBar(
                title = { Text(stringResource(Res.string.settings)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                navigationIcon = {
                    IconButton(onClick = { onAction(SettingsAction.Close) }) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_arrow_back),
                            contentDescription = stringResource(Res.string.cd_back),
                        )
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.background,
                // Scaffold pads its *body* for window insets but never its bars — a bar is
                // expected to consume its own — and this app draws edge-to-edge (targetSdk 36
                // enforces it). Without this the Save button renders underneath the navigation
                // bar, or a tablet's taskbar, where it cannot be read or tapped.
                //
                // Bottom-only `safeDrawing` rather than the `imePadding()` this used to have:
                // safeDrawing already includes the IME, so the button still lifts above an open
                // keyboard, and it adds the navigation bar, the gesture handle and a bottom
                // display cutout, all of which `imePadding()` on its own ignored. On desktop
                // these insets are zero, so nothing changes there.
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                ),
            ) {
                if (desktop) {
                    Column {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                            val hasLocalEdits = true // Apply retains edits when navigating between categories.
                            OutlinedButton(onClick = { onAction(SettingsAction.Close) }) { Text(stringResource(if (hasLocalEdits) Res.string.desktop_cancel else Res.string.desktop_close)) }
                            if (hasLocalEdits) Button(onClick = { onAction(SettingsAction.SaveSettings) }, enabled = !form.hasError) { Text(stringResource(Res.string.desktop_apply)) }
                        }
                    }
                } else Box(modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { onAction(SettingsAction.SaveSettings) },
                        enabled = !form.hasError,
                        modifier = Modifier
                            .widthIn(max = FORM_MAX_WIDTH)
                            .fillMaxWidth()
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(text = stringResource(Res.string.settings_save))
                    }
                }
            }
        },
    ) { insets ->
        Row(modifier = Modifier.fillMaxSize().padding(insets)) {
        if (desktop) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.width(184.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val labels = sectionLabels
                    val icons = listOf(Res.drawable.ic_settings, Res.drawable.ic_volume_up, Res.drawable.ic_desktop_channels, Res.drawable.ic_mic, Res.drawable.ic_desktop_keyboard, Res.drawable.ic_desktop_info, Res.drawable.ic_desktop_channels, Res.drawable.ic_settings, Res.drawable.ic_desktop_channels, Res.drawable.ic_desktop_channels)
                    labels.forEachIndexed { index, label ->
                        val selected = index == section
                        Row(Modifier.fillMaxWidth().padding(start = if (index >= 8) 12.dp else 0.dp)
                            .height(38.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                            .selectable(selected = selected, onClick = { section = index }, role = Role.Tab)
                            .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(painterResource(icons[index]), null, Modifier.size(18.dp),
                                tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            VerticalDivider()
        }
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
        Column(
            modifier = Modifier
                // A form is read line by line. Left to fill a tablet it becomes text fields a
                // metre wide, which is the least readable measure there is.
                .widthIn(max = if (desktop) 1000.dp else FORM_MAX_WIDTH)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .verticalScroll(pageScrolls[section.coerceIn(pageScrolls.indices)])
                .padding(horizontal = if (desktop) 16.dp else 20.dp, vertical = if (desktop) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (desktop) 8.dp else 16.dp),
        ) {
            if (desktop) {
                Text(stringResource(sectionLabels[section.coerceIn(sectionLabels.indices)]), style = MaterialTheme.typography.headlineSmall)
                HorizontalDivider()
            }
            if (!desktop && grouped) {
                Box {
                    OutlinedButton(onClick = { mobileMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(sectionLabels[section.coerceIn(sectionLabels.indices)]) + " ▾")
                    }
                    DropdownMenu(expanded = mobileMenu, onDismissRequest = { mobileMenu = false }) {
                        availableSections.forEach { index ->
                            DropdownMenuItem(text = { Text(stringResource(sectionLabels[index])) }, onClick = {
                                section = index; mobileMenu = false
                            })
                        }
                    }
                }
            }
            if (tenantPanel != null && section == 6) key(section) { tenantPanel(TenantPanelSection.ACCESS) }
            if (tenantPanel != null && section == 7) {
                SectionCard(stringResource(Res.string.settings_web_admin)) {
                    Text(stringResource(Res.string.settings_web_admin_hint))
                    Button(onClick = { uriHandler.openUri("https://ptt.0lim.it/admin/") }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.settings_web_admin_open))
                    }
                    TextButton(onClick = { delegated = !delegated }) {
                        Text(stringResource(if (delegated) Res.string.settings_delegated_hide else Res.string.settings_delegated_show))
                    }
                }
                if (delegated) key(section) { tenantPanel(TenantPanelSection.ALL) }
            }
            if (!grouped || section == 0) {
            ServerSection(
                serverMode = form.serverMode,
                address = form.address,
                addressProblem = form.addressProblem,
                hasError = form.hasError,
                endpointUrl = endpointUrl,
                onAction = onAction,
            )

            SecuritySection(
                secure = form.secure,
                fingerprint = form.fingerprint,
                fingerprintError = form.fingerprintError,
                relayConflict = form.relayConflict,
                accessToken = form.accessToken,
                accessTokenVisible = form.accessTokenVisible,
                accessTokenError = form.accessTokenError,
                onAction = onAction,
            )

            IdentitySection(
                displayName = form.displayName,
                displayNameError = form.displayNameError,
                channel = form.channel,
                channelError = form.channelError,
                onAction = onAction,
            )

            }
            if (!grouped || section == 3) BroadcastSection(
                broadcastStartBipEnabled = form.broadcastStartBipEnabled,
                onAction = onAction,
            )

            if (!grouped || section == 2) {
            if (onOpenChannelAdmin != null) SectionCard(title = stringResource(Res.string.channel_admin)) {
                Button(onClick = onOpenChannelAdmin, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.channel_admin_open)) }
            }
            multiRxSettings?.invoke()
            }
            if (!grouped || section == 1 || section == 3) FamilyAudioSection(form, onAction, showPtt = !grouped || section == 3, showAudio = !grouped || section == 1)

            if (!grouped || section == 0) {

            childModePanel?.invoke()
            if (canUseHardwareButtons) ScreenSection(form, onAction)
            AppearanceSection(
                themeMode = form.themeMode,
                onAction = onAction,
            )

            LanguageSection(
                languageMode = form.languageMode,
                onAction = onAction,
            )

            }
            if ((!grouped || section == 3) && (canShowFloatingButton || canHostRelay || canUseHardwareButtons)) {
                HandsFreeSection(
                    floatingButtonEnabled = form.floatingButtonEnabled,
                    canDrawOverlay = canDrawOverlay,
                    hostServerEnabled = form.hostServerEnabled,
                    canHostRelay = canHostRelay,
                    canShowFloatingButton = canShowFloatingButton,
                    hardwareButtonsEnabled = form.hardwareButtonsEnabled,
                    canUseHardwareButtons = canUseHardwareButtons,
                    onAction = onAction,
                )
            }
            if (desktop && section == 4) SectionCard(stringResource(Res.string.desktop_hotkey_title)) {
                Text(stringResource(Res.string.desktop_local_ptt))
                HorizontalDivider()
                shortcuts?.invoke()
                HorizontalDivider()
                ToggleRow(stringResource(Res.string.ptt_mode_toggle), stringResource(Res.string.ptt_mode_summary), form.pttToggle, { onAction(SettingsAction.EditSettings(SettingsEdit.PttToggle(it))) })
            }
            if (!desktop && (!grouped || section == 5) && com.github.devapro.pttdroid.ui.LocalUpdateControls.current != null) SectionCard(stringResource(Res.string.desktop_about)) {
                Text("Walkie Talkie " + com.github.devapro.pttdroid.shared.generated.AppVersion.NAME)
                com.github.devapro.pttdroid.ui.UpdateControlsContent()
                com.github.devapro.pttdroid.ui.ReleaseNotesButton()
            }
            if (desktop && section == 5) SectionCard(stringResource(Res.string.desktop_about)) {
                Text("Walkie Talkie")
                Text(com.github.devapro.pttdroid.shared.generated.AppVersion.NAME)
                com.github.devapro.pttdroid.ui.UpdateControlsContent()
                com.github.devapro.pttdroid.ui.ReleaseNotesButton()
                val codec = if (radio.isConnected) radio.activeEncoding ?: radio.nextEncoding else null
                Text("Protocol: " + if (radio.isConnected && radio.protocolVersion > 0) "v${radio.protocolVersion}" else "—")
                Text("Codec: " + when(codec) { "opus" -> "OPUS"; "pcm16le" -> "PCM"; else -> "—" })
                Text("16 kHz · mono")
                Text(if (codec == "opus") "24 kbps · VBR" else if (codec == "pcm16le") "256 kbps" else "—")
                Text(stringResource(Res.string.diag_tx, diagnostics.txBytes.toString()))
                Text(stringResource(Res.string.diag_rx, diagnostics.rxBytes.toString()))
                Text(stringResource(Res.string.diag_bitrate, (kotlin.math.round(diagnostics.averageKbps*10)/10).toString()))
                Text(stringResource(Res.string.diag_savings, (kotlin.math.round(diagnostics.savings*10)/10).toString()))
                Text(stringResource(Res.string.diag_scope), style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        }
    }
}

/** Relay address: Default/Custom choice, the address box under Custom, and the resolved URL. */
@Composable
private fun ServerSection(
    serverMode: ServerMode,
    address: String,
    addressProblem: ServerAddress.Problem?,
    hasError: Boolean,
    endpointUrl: String,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(
        title = stringResource(Res.string.settings_server),
        caption = stringResource(Res.string.settings_server_caption),
    ) {
        SegmentedChoice(
            options = SERVER_MODES,
            selected = serverMode,
            onSelect = { onAction(SettingsAction.EditSettings(SettingsEdit.Mode(it))) },
        )

        if (serverMode.isCustom) {
            OutlinedTextField(
                value = address,
                onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.Address(it))) },
                label = { Text(stringResource(Res.string.settings_server_url)) },
                isError = addressProblem != null,
                supportingText = {
                    Text(stringResource(addressProblem.message()))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = stringResource(Res.string.settings_server_default_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!hasError) {
            Text(
                text = stringResource(Res.string.settings_endpoint, endpointUrl),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** TLS switch, the fingerprint box it gates, the relay/TLS conflict warning, and the access token. */
@Composable
private fun SecuritySection(
    secure: Boolean,
    fingerprint: String,
    fingerprintError: Boolean,
    relayConflict: Boolean,
    accessToken: String,
    accessTokenVisible: Boolean,
    accessTokenError: Boolean,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(
        title = stringResource(Res.string.settings_security),
        caption = stringResource(Res.string.settings_security_caption),
    ) {
        ToggleRow(
            title = stringResource(Res.string.settings_tls),
            summary = stringResource(Res.string.settings_tls_summary),
            checked = secure,
            // The switch takes the scheme back from the address field: SettingsFormState.apply's
            // SettingsEdit.Tls branch resolves the address to host:port first, which keeps the
            // port the scheme implied — dropping a `https://` would otherwise silently take 443
            // with it.
            onCheckedChange = { onAction(SettingsAction.EditSettings(SettingsEdit.Tls(it))) },
        )

        if (secure) {
            OutlinedTextField(
                value = fingerprint,
                onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.Fingerprint(it))) },
                label = { Text(stringResource(Res.string.settings_fingerprint)) },
                isError = fingerprintError,
                supportingText = {
                    Text(
                        stringResource(
                            if (fingerprintError) {
                                Res.string.error_fingerprint_invalid
                            } else {
                                Res.string.settings_fingerprint_summary
                            },
                        ),
                    )
                },
                singleLine = false,
                maxLines = 3,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (relayConflict) {
            // The on-device relay speaks plaintext only, so this pair can never connect.
            Text(
                text = stringResource(Res.string.settings_tls_host_conflict),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        OutlinedTextField(
            value = accessToken,
            onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.AccessToken(it))) },
            label = { Text(stringResource(Res.string.settings_token)) },
            isError = accessTokenError,
            supportingText = {
                Text(
                    stringResource(
                        if (accessTokenError) {
                            Res.string.error_token_too_long
                        } else {
                            Res.string.settings_token_summary
                        },
                    ),
                )
            },
            singleLine = true,
            visualTransformation = if (accessTokenVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                TextButton(
                    onClick = {
                        onAction(
                            SettingsAction.EditSettings(SettingsEdit.AccessTokenVisible(!accessTokenVisible)),
                        )
                    },
                ) {
                    Text(
                        stringResource(
                            if (accessTokenVisible) Res.string.settings_hide else Res.string.settings_show,
                        ),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Display name and channel number. */
@Composable
private fun IdentitySection(
    displayName: String,
    displayNameError: Boolean,
    channel: String,
    channelError: Boolean,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(
        title = stringResource(Res.string.settings_identity),
        caption = stringResource(Res.string.settings_identity_caption),
    ) {
        OutlinedTextField(
            value = displayName,
            onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.DisplayName(it))) },
            label = { Text(stringResource(Res.string.settings_display_name)) },
            isError = displayNameError,
            supportingText = {
                if (displayNameError) Text(stringResource(Res.string.error_name_too_long))
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = channel,
            onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.Channel(it))) },
            label = { Text(stringResource(Res.string.settings_channel)) },
            isError = channelError,
            supportingText = {
                if (channelError) Text(stringResource(Res.string.error_channel_invalid))
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FamilyAudioSection(form: SettingsFormState, onAction: (SettingsAction) -> Unit, showPtt: Boolean = true, showAudio: Boolean = true) {
    fun edit(value: SettingsEdit) = onAction(SettingsAction.EditSettings(value))
    if (showPtt) SectionCard(title = stringResource(Res.string.ptt_mode_title)) {
        ToggleRow(stringResource(Res.string.ptt_mode_toggle), stringResource(Res.string.ptt_mode_summary),
            form.pttToggle, { edit(SettingsEdit.PttToggle(it)) })
    }
    if(showPtt && form.stored.tenantId!=null && !form.stored.childMode) SectionCard(stringResource(Res.string.reliable_settings)) {
        ToggleRow(stringResource(Res.string.reliable_offline_group),stringResource(Res.string.reliable_offline_group_summary),form.offlineGroupRecordingEnabled,{edit(SettingsEdit.OfflineGroup(it))})
        ToggleRow(stringResource(Res.string.reliable_replay_direct),stringResource(Res.string.reliable_replay_direct_summary),form.replayDirectAlreadyListened,{edit(SettingsEdit.ReplayDirect(it))})
        Text(stringResource(Res.string.reliable_history_limit,form.historyRecordLimit))
        Slider(value=form.historyRecordLimit.toFloat(),onValueChange={edit(SettingsEdit.HistoryLimit((it/50).roundToInt()*50))},valueRange=50f..2000f,steps=38)
        Text(stringResource(Res.string.reliable_history_limit_summary),style=MaterialTheme.typography.bodySmall)
    }
    if (!showAudio) return
    RadioAlertSection(form,onAction)
    SectionCard(title = stringResource(Res.string.ignore_same_name)) {
        ToggleRow(stringResource(Res.string.ignore_same_name), stringResource(Res.string.ignore_same_name_summary), form.ignoreSameName, { edit(SettingsEdit.IgnoreSameName(it)) })
    }
    SectionCard(title=stringResource(Res.string.tx_audio_title)) {
        if(com.github.devapro.pttdroid.domain.canRouteAudioOutput) {
            for(source in com.github.devapro.pttdroid.data.settings.MicrophoneSource.entries) {
                val label=stringResource(when(source) {
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.COMMUNICATION -> Res.string.mic_communication
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.STANDARD -> Res.string.mic_standard
                    com.github.devapro.pttdroid.data.settings.MicrophoneSource.RECOGNITION -> Res.string.mic_recognition
                })
                Row(Modifier.fillMaxWidth().selectable(selected=form.microphoneSource==source,onClick={edit(SettingsEdit.MicSource(source))},role=Role.RadioButton),verticalAlignment=Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected=form.microphoneSource==source,onClick=null)
                    Text(label,Modifier.padding(10.dp))
                }
            }
        }
        Text(stringResource(Res.string.tx_gain,form.txGainDb))
        Slider(value=form.txGainDb.toFloat(),onValueChange={edit(SettingsEdit.TxGain(it.roundToInt()))},valueRange=-12f..24f,steps=35)
        ToggleRow(stringResource(Res.string.tx_agc),stringResource(Res.string.tx_agc_summary),form.txAgcEnabled,{edit(SettingsEdit.TxAgc(it))})
        TextButton(onClick={edit(SettingsEdit.ResetMic)}) { Text(stringResource(Res.string.mic_reset)) }
        MicrophoneDiagnostic(form)
    }
    SectionCard(title = stringResource(Res.string.audio_priority_title)) {
        ToggleRow(stringResource(Res.string.audio_auto_volume),stringResource(Res.string.audio_auto_volume_summary),form.autoDeviceVolume,{edit(SettingsEdit.AutoDeviceVolume(it))})
        ToggleRow(stringResource(Res.string.audio_pause_media),stringResource(Res.string.audio_pause_media_summary),form.pauseOtherMedia,{edit(SettingsEdit.PauseOtherMedia(it))})
        if(form.pauseOtherMedia)ToggleRow(stringResource(Res.string.audio_resume_media),stringResource(Res.string.audio_resume_media_summary),form.resumeOtherMedia,{edit(SettingsEdit.ResumeOtherMedia(it))})
        if(form.autoDeviceVolume||form.pauseOtherMedia) {
            Text(stringResource(Res.string.audio_release_seconds,form.audioReleaseSeconds))
            val times=listOf(0,1,3,5,10,30)
            times.chunked(3).forEach { group ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    group.forEach { seconds ->
                        TextButton(modifier=Modifier.weight(1f),onClick={edit(SettingsEdit.AudioReleaseSeconds(seconds))}){Text(if(seconds==form.audioReleaseSeconds) "[$seconds]" else seconds.toString())}
                    }
                }
            }
        }
        ToggleRow(stringResource(Res.string.audio_call_dnd),stringResource(Res.string.audio_call_dnd_summary),form.autoCallDnd,{edit(SettingsEdit.AutoCallDnd(it))})
    }
    SectionCard(title = stringResource(Res.string.rx_audio_title)) {
        ToggleRow(stringResource(Res.string.rx_agc), stringResource(Res.string.rx_agc_summary),
            form.rxAgcEnabled, { edit(SettingsEdit.RxAgc(it)) })
        if (form.rxAgcEnabled) {
            Text(stringResource(Res.string.rx_gain, form.rxMaxGainDb))
            Slider(value = form.rxMaxGainDb.toFloat(), onValueChange = { edit(SettingsEdit.RxGain(it.roundToInt())) },
                valueRange = 6f..30f, steps = 7)
            ToggleRow(stringResource(Res.string.rx_gate), stringResource(Res.string.rx_gate_summary),
                form.rxNoiseGate, { edit(SettingsEdit.RxNoiseGate(it)) })
        }
    }
    SectionCard(title = stringResource(Res.string.feedback_title)) {
        ToggleRow(stringResource(Res.string.feedback_title), stringResource(Res.string.feedback_summary), form.antiFeedback, { edit(SettingsEdit.AntiFeedback(it)) })
        if (form.antiFeedback) {
            if (com.github.devapro.pttdroid.domain.canRouteAudioOutput) ToggleRow(stringResource(Res.string.feedback_aec), stringResource(Res.string.feedback_aec_summary), form.echoCancellation, { edit(SettingsEdit.EchoCancellation(it)) })
            ToggleRow(stringResource(Res.string.feedback_speech), stringResource(Res.string.feedback_speech_summary), form.speechGate, { edit(SettingsEdit.SpeechGate(it)) })
            Text(stringResource(Res.string.feedback_hold, form.feedbackHoldMs))
            Slider(value = form.feedbackHoldMs.toFloat(), onValueChange = { edit(SettingsEdit.FeedbackHold(it.roundToInt())) }, valueRange = 500f..5000f, steps = 8)
        }
    }
    SectionCard(title = stringResource(Res.string.vox_title)) {
        ToggleRow(stringResource(Res.string.vox_enable), stringResource(Res.string.vox_summary),
            form.voxEnabled, { edit(SettingsEdit.Vox(it)) })
        Text(stringResource(Res.string.vox_sensitivity, form.voxSensitivity))
        Slider(value = form.voxSensitivity.toFloat(), onValueChange = { edit(SettingsEdit.VoxSensitivity(it.roundToInt())) },
            valueRange = 0f..100f, steps = 19)
        Text(stringResource(Res.string.vox_hang, form.voxHangMs))
        Slider(value = form.voxHangMs.toFloat(), onValueChange = { edit(SettingsEdit.VoxHang(it.roundToInt())) },
            valueRange = 200f..3000f, steps = 27)
        ToggleRow(stringResource(Res.string.vox_background), stringResource(Res.string.vox_background_summary),
            form.voxBackground, { edit(SettingsEdit.VoxBackground(it)) })
    }
}

@Composable
private fun RadioAlertSection(form:SettingsFormState,onAction:(SettingsAction)->Unit) {
    val cfg=form.radioAlerts
    val controller=LocalMicrophoneTestController.current
    fun edit(v:com.github.devapro.pttdroid.domain.RadioAlertSettings)=onAction(SettingsAction.EditSettings(SettingsEdit.RadioAlerts(v)))
    SectionCard(title=stringResource(Res.string.radio_alerts)) {
        if(controller?.vibrationAvailable==true) {
            ToggleRow(stringResource(Res.string.radio_vibration),"",cfg.vibration,{edit(cfg.copy(vibration=it))})
            if(cfg.vibration) {
                ToggleRow(stringResource(Res.string.radio_vibration_foreground_mute),stringResource(Res.string.radio_vibration_foreground_summary),cfg.muteVibrationInForeground,{edit(cfg.copy(muteVibrationInForeground=it))})
                ToggleRow(stringResource(Res.string.radio_vibration_dnd),"",cfg.vibrationInDnd,{edit(cfg.copy(vibrationInDnd=it))})
                val patterns=listOf("··","−−","···−","··· −−− ···","·−·")
                Text(stringResource(Res.string.radio_pattern))
                patterns.forEachIndexed { index,label ->
                    Row(Modifier.fillMaxWidth().selectable(selected=cfg.pattern==index,onClick={edit(cfg.copy(pattern=index))},role=Role.RadioButton),verticalAlignment=Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected=cfg.pattern==index,onClick=null)
                        Text(label,Modifier.padding(8.dp))
                    }
                }
                TextButton(onClick={controller?.previewVibration(cfg.pattern)}) { Text(stringResource(Res.string.radio_preview_vibration)) }
            }
        }
        ToggleRow(stringResource(Res.string.radio_visual),"",cfg.visual,{edit(cfg.copy(visual=it))})
        ToggleRow(stringResource(Res.string.radio_tone_dnd),"",cfg.toneInDnd,{edit(cfg.copy(toneInDnd=it))})
        Text(stringResource(Res.string.radio_tone))
        val labels=listOf(Res.string.radio_tone_1,Res.string.radio_tone_2,Res.string.radio_tone_3,Res.string.radio_tone_4,Res.string.radio_tone_5,Res.string.radio_tone_6)
        labels.forEachIndexed { index,label ->
            Row(Modifier.fillMaxWidth().selectable(selected=cfg.tone==index,onClick={edit(cfg.copy(tone=index))},role=Role.RadioButton),verticalAlignment=Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected=cfg.tone==index,onClick=null)
                Text(stringResource(label),Modifier.padding(8.dp))
            }
        }
        Text(stringResource(Res.string.radio_tone_volume,cfg.toneVolume))
        Slider(value=cfg.toneVolume.toFloat(),onValueChange={edit(cfg.copy(toneVolume=it.roundToInt()))},valueRange=0f..100f)
        TextButton(onClick={controller?.previewCallTone(cfg.tone,cfg.toneVolume)},enabled=controller!=null) { Text(stringResource(Res.string.radio_preview_tone)) }
        if(controller!=null) {
            val failed by controller.toneFailure.collectAsState()
            if(failed)Text(stringResource(Res.string.radio_tone_failed),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MicrophoneDiagnostic(form:SettingsFormState) {
    val controller=LocalMicrophoneTestController.current ?: return
    val scope=rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }
    var replay by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(-60f) }
    val radio by controller.state.collectAsState()
    Text(stringResource(Res.string.mic_test_notice),style=MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().height(22.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        val n=((level+60)/60*16).roundToInt().coerceIn(0,16)
        repeat(16) { i -> Box(Modifier.weight(1f).height(18.dp).clip(RoundedCornerShape(3.dp)).background(if(i<n) when { i>=14->Color(0xFFD23C36);i>=11->Color(0xFFDB7900);else->Color(0xFF16803C) } else MaterialTheme.colorScheme.surfaceVariant)) }
    }
    Text(stringResource(Res.string.mic_test_level,level.roundToInt()),style=MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled=running || (!radio.isReceiving && !radio.isTransmitting && !radio.isRecordingDirect && !radio.isRequestingFloor),onClick={
        if(running) job?.cancel() else {
            running=true;failed=false;replay=false
            job=scope.launch { try { failed=!controller.testMicrophone(form.toSettings(),{level=it},{replay=true}) } finally { running=false;replay=false;level=-60f } }
        }
    }) { Text(stringResource(if(running) Res.string.mic_test_stop else Res.string.mic_test_start)) }
    if(running) Text(stringResource(if(replay) Res.string.mic_test_replay else Res.string.mic_test_record))
    if(failed) Text(stringResource(Res.string.mic_test_unavailable),color=MaterialTheme.colorScheme.error)
}

/** The start-of-transmission bip toggle. */
@Composable
private fun BroadcastSection(
    broadcastStartBipEnabled: Boolean,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(title = stringResource(Res.string.settings_broadcast)) {
        ToggleRow(
            title = stringResource(Res.string.settings_broadcast_start_bip),
            summary = stringResource(Res.string.settings_broadcast_start_bip_summary),
            checked = broadcastStartBipEnabled,
            onCheckedChange = {
                onAction(SettingsAction.EditSettings(SettingsEdit.BroadcastStartBip(it)))
            },
        )
    }
}

/** Theme choice. */
@Composable
private fun AppearanceSection(
    themeMode: ThemeMode,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(title = stringResource(Res.string.settings_appearance)) {
        SegmentedChoice(
            options = THEME_MODES,
            selected = themeMode,
            onSelect = { onAction(SettingsAction.EditSettings(SettingsEdit.Theme(it))) },
        )
    }
}

/** Language choice. */
@Composable
private fun LanguageSection(
    languageMode: LanguageMode,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(title = stringResource(Res.string.settings_language)) {
        SegmentedChoice(
            options = LANGUAGE_MODES,
            selected = languageMode,
            onSelect = { onAction(SettingsAction.EditSettings(SettingsEdit.Language(it))) },
        )
    }
}

/** Floating bubble (plus the overlay-permission escape hatch it needs) and the on-device relay. */
@Composable
private fun HandsFreeSection(
    floatingButtonEnabled: Boolean,
    canDrawOverlay: Boolean,
    hostServerEnabled: Boolean,
    canHostRelay: Boolean,
    canShowFloatingButton: Boolean,
    hardwareButtonsEnabled: Boolean,
    canUseHardwareButtons: Boolean,
    onAction: (SettingsAction) -> Unit,
) {
    SectionCard(title = stringResource(Res.string.settings_hands_free)) {
        // Hidden where there is no overlay window to draw it in (desktop, iOS).
        if (canShowFloatingButton) {
            ToggleRow(
                title = stringResource(Res.string.settings_floating),
                summary = stringResource(Res.string.settings_floating_summary),
                checked = floatingButtonEnabled,
                onCheckedChange = { onAction(SettingsAction.EditSettings(SettingsEdit.FloatingButton(it))) },
            )
        }

        if (canUseHardwareButtons) {
            ToggleRow(
                title = stringResource(Res.string.settings_hardware_buttons),
                summary = stringResource(Res.string.settings_hardware_buttons_summary),
                checked = hardwareButtonsEnabled,
                onCheckedChange = { onAction(SettingsAction.EditSettings(SettingsEdit.HardwareButtons(it))) },
            )
        }

        // "Draw over other apps" is a special permission: it cannot be granted from a
        // runtime dialog, only from a Settings screen we send the user to.
        if (canShowFloatingButton && floatingButtonEnabled && !canDrawOverlay) {
            Text(
                text = stringResource(Res.string.settings_overlay_required),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = { onAction(SettingsAction.RequestOverlayPermission) }) {
                Text(text = stringResource(Res.string.settings_grant_overlay))
            }
        }

        // Omitted entirely (not just disabled) on a platform that cannot host the relay
        // at all — InternalPttServer has no actual there. `hostServerEnabled` still
        // round-trips through `toSettings()` above so a stored value from another platform (or
        // an earlier install) is never silently dropped by opening this screen.
        if (canHostRelay) {
            ToggleRow(
                title = stringResource(Res.string.settings_host_server),
                summary = stringResource(Res.string.settings_host_server_summary),
                checked = hostServerEnabled,
                onCheckedChange = { onAction(SettingsAction.EditSettings(SettingsEdit.HostServer(it))) },
            )
        }
    }
}

/** Past this the form stops being a column of fields and becomes a wall of them. */
private val FORM_MAX_WIDTH = 640.dp

private val SERVER_MODES = listOf(
    ServerMode.DEFAULT to Res.string.settings_server_default,
    ServerMode.CUSTOM to Res.string.settings_server_custom,
)

private val THEME_MODES = listOf(
    ThemeMode.SYSTEM to Res.string.settings_theme_system,
    ThemeMode.LIGHT to Res.string.settings_theme_light,
    ThemeMode.DARK to Res.string.settings_theme_dark,
)

private val LANGUAGE_MODES = listOf(
    LanguageMode.SYSTEM to Res.string.settings_language_system,
    LanguageMode.ENGLISH to Res.string.settings_language_en,
    LanguageMode.ITALIAN to Res.string.settings_language_it,
)

/**
 * A short, closed set of choices — every option visible, one tap to change, nothing hidden behind
 * a label the way a dropdown hides it. Two or three options is exactly what this control is for.
 *
 * Each label stays on one line and shrinks to fit instead of wrapping. The language row has three
 * segments on a phone-width card, and a long label ("Italiano") next to the selected segment's
 * check mark used to break mid-word onto a second line and make its segment taller than the rest.
 * The label never grows past the button's own text size, and never shrinks below
 * [SEGMENT_LABEL_MIN_SIZE].
 */
@Composable
private fun <T> SegmentedChoice(
    options: List<Pair<T, StringResource>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(
                    text = stringResource(label),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = SEGMENT_LABEL_MIN_SIZE,
                        maxFontSize = LocalTextStyle.current.fontSize,
                    ),
                )
            }
        }
    }
}

/** The smallest a segment label shrinks to before it would stop being comfortably readable. */
private val SEGMENT_LABEL_MIN_SIZE = 10.sp

/** One message per way the address can be unusable; the format hint when it is fine. */
private fun ServerAddress.Problem?.message(): StringResource = when (this) {
    null -> Res.string.settings_server_url_summary
    ServerAddress.Problem.EMPTY -> Res.string.error_host_blank
    ServerAddress.Problem.CREDENTIALS -> Res.string.error_host_credentials
    ServerAddress.Problem.PORT -> Res.string.error_port_invalid
    ServerAddress.Problem.MALFORMED -> Res.string.error_host_invalid
}

@Composable
private fun SectionCard(
    title: String,
    caption: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (caption != null) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // The whole row toggles, not just the switch. A 32dp switch at the far edge of a tablet is
    // a needlessly small target, and it leaves the label — the part that says what the setting
    // does — inert to both touch and a screen reader.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Null: the row above owns the click, so the switch must not add a second target.
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Preview(widthDp = 380, heightDp = 900)
@Composable
private fun SettingsScreenPreview() {
    PTTdroidTheme {
        SettingsScreen(
            state = SettingsState(
                form = SettingsFormState.from(AppSettings()),
                canDrawOverlay = false,
            ),
            onAction = {},
        )
    }
}

@Composable
private fun ScreenSection(form: SettingsFormState, onAction: (SettingsAction) -> Unit) {
    SectionCard(stringResource(Res.string.screen_title)) {
        Text(stringResource(Res.string.screen_timeout))
        val choices = listOf(0 to Res.string.screen_system, 1 to Res.string.screen_1, 3 to Res.string.screen_3, 5 to Res.string.screen_5, 10 to Res.string.screen_10, -1 to Res.string.screen_never)
        choices.forEach { (minutes, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                androidx.compose.material3.RadioButton(selected = form.screenTimeoutMinutes == minutes, onClick = { onAction(SettingsAction.EditSettings(SettingsEdit.ScreenTimeout(minutes))) })
                Text(stringResource(label))
            }
        }
        ToggleRow(stringResource(Res.string.screen_dim), stringResource(Res.string.screen_dim_summary), form.screenDimEnabled, { onAction(SettingsAction.EditSettings(SettingsEdit.ScreenDim(it))) })
        if (form.screenDimEnabled) {
            Text(stringResource(Res.string.screen_dim_percent, form.screenDimPercent))
            Slider(value = form.screenDimPercent.toFloat(), onValueChange = { onAction(SettingsAction.EditSettings(SettingsEdit.ScreenDimPercent(it.roundToInt()))) }, valueRange = 5f..50f, steps = 8)
        }
        Text(stringResource(Res.string.screen_timeout_note), style = MaterialTheme.typography.bodySmall)
    }
}
