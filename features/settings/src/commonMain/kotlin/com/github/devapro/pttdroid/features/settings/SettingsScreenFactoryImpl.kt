package com.github.devapro.pttdroid.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.network.ChannelDirectoryClient
import com.github.devapro.pttdroid.domain.canHostRelay
import com.github.devapro.pttdroid.domain.canRouteAudioOutput
import cafe.adriel.voyager.navigator.LocalNavigator
import com.github.devapro.pttdroid.features.api.settings.LocalCloseSettingsWindow
import androidx.compose.runtime.rememberUpdatedState
import com.github.devapro.pttdroid.features.api.settings.SettingsAction
import com.github.devapro.pttdroid.features.api.settings.SettingsScreenFactory
import com.github.devapro.pttdroid.ui.LocalPttUiEffects
import com.github.devapro.pttdroid.ui.rememberPttUiEvents
import org.koin.compose.koinInject
import com.github.devapro.pttdroid.shared.resources.tenant_rx_not_active

/**
 * The Settings screen's root: seeding, the pop, and event collection all live here now, which is
 * the whole of what the interim host router used to do for this branch.
 *
 * **Seeding is once per entry.** [LaunchedEffect] keyed on the view model runs when this screen
 * enters the composition and not again while it stays composed — a data-object destination is
 * re-entered (and so re-seeded) on every push, which is the intent: `SettingsAction.Open` reads a
 * fresh form off disk, and it is dispatched *after* the observer below starts collecting so the
 * seed itself cannot be missed.
 *
 * **The exit rule is [SettingsExitObserver]'s**, not this file's: the observer collects the view
 * model's state and pops on the seeded → null transition (what a save's success or refusal is
 * decided by), and the arrow's `SettingsAction.Close` pops through the same observer, guarded so
 * the two paths produce exactly one pop. Read that KDoc for why a `form == null` level would
 * bounce out before the seed lands and why popping on `Close` alone cannot cover the save.
 *
 * One consequence of system back existing (which it did not under the interim host router): leaving
 * Settings with the back gesture does **not** dispatch `Close`, so the form stays seeded. Harmless
 * by construction — the next entry's `Open` overwrites it from disk, which is the guarantee that
 * matters — but it does mean the stale form is what renders for the moment before that read lands.
 */
class SettingsScreenFactoryImpl : SettingsScreenFactory {
    @Composable
    override fun CreateSettingsScreen() {
        val viewModel = koinInject<SettingsViewModel>()
        val effects = LocalPttUiEffects.current
        val navigator = LocalNavigator.current
        val closeWindow = LocalCloseSettingsWindow.current
        val exitCallback = rememberUpdatedState<() -> Unit>({ if (closeWindow != null) closeWindow() else navigator?.pop() })

        val state by viewModel.state.collectAsState()
        val controller = koinInject<com.github.devapro.pttdroid.domain.PttController>()
        val diagnostics by controller.audioDiagnostics.collectAsState()
        val radio by controller.state.collectAsState()

        // Keyed on the view model, but the `remember` table belongs to *this* composition: pushing
        // Settings again builds a new root, so a second visit gets a fresh `popped` flag and its
        // arrow is not dead. The lambda, not `navigator::pop`, because Voyager's pop() returns the
        // screen it removed.
        val exit = remember(viewModel) { SettingsExitObserver { exitCallback.value() } }

        // Observer first, seed second: see the class KDoc for why the order is load-bearing.
        LaunchedEffect(viewModel) { exit.observe(viewModel.state) }
        LaunchedEffect(viewModel) { viewModel.onAction(SettingsAction.Open) }
        rememberPttUiEvents(viewModel.event, effects)

        val repository = koinInject<SettingsRepository>()
        val settings by repository.settings.collectAsState(initial = null)
        val directory = koinInject<ChannelDirectoryClient>()
        var admin by remember { mutableStateOf(false) }
        val adminSettings = settings?.takeIf { !it.childMode && it.tenantId == null && canHostRelay && !canRouteAudioOutput && directory.supported(it) }
        if (admin && adminSettings != null) ChannelAdminDialog(directory, adminSettings) { admin = false }
        val sessions = koinInject<TenantAdminSessions>()
        val adminLease by sessions.lease.collectAsState()
        LaunchedEffect(adminLease) { if (adminLease?.superAdmin == true) sessions.logout() }
        if (settings?.childMode == true) {
            LaunchedEffect(Unit) { sessions.logout(); exit.onClose() }
            return
        }
        CompositionLocalProvider(LocalMicrophoneTestController provides controller) { SettingsScreen(
            tenantAdminActive = adminLease != null && settings?.childMode == false,
            childModePanel = if (settings?.childMode == false && com.github.devapro.pttdroid.data.settings.FamilyPin.supported) ({ ChildModeSettings(repository, settings?.familyPinVerifier.isNullOrEmpty()) {
                sessions.logout()
                controller.setAudioOutput(com.github.devapro.pttdroid.data.settings.AudioOutput.SPEAKER)
                controller.setPlaybackVolume(1f)
                exit.onClose()
            } }) else null,
            tenantPanel = if (settings?.childMode == false) ({ section -> TenantManagementPanel(repository, settings?.displayName.orEmpty(), LocalDesktopShortcutSettings.current != null, section) { channel, name ->
                if (controller.state.value.isTransmitting || controller.state.value.isRequestingFloor) false
                else if (repository.activateTenantMode(channel, name)) {
                    controller.switchTenant()
                    viewModel.onAction(SettingsAction.Open)
                    true
                } else false
            } }) else null,
            multiRxSettings = if (settings?.childMode == false) ({
                val current = settings
                when {
                    current?.tenantId != null -> TenantMultiRxSettings(repository, directory, current)
                    current != null && directory.supported(current) -> MultiRxAuthorization(repository, directory, current.multiRxEnabled)
                    else -> androidx.compose.material3.Text(org.jetbrains.compose.resources.stringResource(com.github.devapro.pttdroid.shared.resources.Res.string.tenant_rx_not_active))
                }
            }) else null,
            state = state,
            diagnostics = diagnostics,
            radio = radio,
            onOpenChannelAdmin = if (adminSettings != null) ({ admin = true }) else null,
            onAction = { action ->
                viewModel.onAction(action)
                if (action is SettingsAction.Close) exit.onClose()
            },
        ) }
    }
}
