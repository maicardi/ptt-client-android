package com.github.devapro.pttdroid.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.shared.resources.Res
import com.github.devapro.pttdroid.shared.resources.family_app_icon
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.window.application
import cafe.adriel.voyager.navigator.Navigator
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.data.settings.applyLanguagePreference
import com.github.devapro.pttdroid.di.sharedDesktopModule
import com.github.devapro.pttdroid.di.sharedModule
import com.github.devapro.pttdroid.features.api.main.MainScreen
import com.github.devapro.pttdroid.features.api.settings.SettingsScreen
import com.github.devapro.pttdroid.features.api.settings.SettingsAction
import com.github.devapro.pttdroid.features.api.settings.LocalOpenSettingsWindow
import com.github.devapro.pttdroid.features.api.settings.LocalCloseSettingsWindow
import com.github.devapro.pttdroid.features.settings.SettingsViewModel
import com.github.devapro.pttdroid.shared.resources.settings
import org.jetbrains.compose.resources.stringResource
import com.github.devapro.pttdroid.features.history.registerHistoryScreenDi
import com.github.devapro.pttdroid.features.main.LocalRadioKeyboardShortcuts
import com.github.devapro.pttdroid.features.main.MainViewModel
import com.github.devapro.pttdroid.features.main.registerMainScreenDi
import com.github.devapro.pttdroid.features.settings.registerSettingsScreenDi
import com.github.devapro.pttdroid.features.settings.LocalDesktopShortcutSettings
import com.github.devapro.pttdroid.ui.LocalPttUiEffects
import com.github.devapro.pttdroid.ui.theme.PTTdroidTheme
import com.github.devapro.pttdroid.uishell.rememberPttHostUiEffects
import org.koin.compose.koinInject
import org.koin.core.context.startKoin
import org.koin.dsl.module

/**
 * The real shared UI, running on the JVM/desktop target.
 *
 * As of Phase 6, audio works here too: [com.github.devapro.pttdroid.audio.DesktopVoiceRecorder]
 * and [com.github.devapro.pttdroid.audio.DesktopVoicePlayer] (see `di/SharedDiDesktop.kt`) are
 * real `javax.sound.sampled` implementations of the same contracts the Android app's
 * `VoiceRecorder`/`VoicePlayer` implement — this connects to a relay, shows peers, requests the
 * floor, and captures/plays PCM, all through the same network layer, reducers and screens the
 * Android app runs.
 *
 * There is no Android `Activity`/`Application` here, so this module starts Koin itself rather
 * than relying on one being started for it, and there is no runtime microphone permission to wait
 * for, so the session is kicked off unconditionally instead of from a permission callback.
 */
fun main() {
    startKoin {
        modules(
            sharedModule,
            sharedDesktopModule,
            // The feature DI bindings behind the Voyager destinations — each register*ScreenDi()
            // owns its feature's whole MVI stack (view model as a process `single`, processor,
            // reducers) plus its ScreenFactory. From here on the hosts only need these to start
            // the graph; nothing here resolves screens or threads their arguments any more.
            module {
                registerMainScreenDi()
                registerSettingsScreenDi()
                registerHistoryScreenDi()
            },
        )
    }

    application {
        val repository = koinInject<SettingsRepository>()
        val audioController=koinInject<com.github.devapro.pttdroid.domain.PttController>()
        DisposableEffect(audioController){onDispose { audioController.shutdown() }}
        val settings by repository.settings.collectAsState(initial = AppSettings())
        val settingsViewModel = koinInject<SettingsViewModel>()
        val updateControls = remember { com.github.devapro.pttdroid.ui.UpdateControls() }
        var showSettings by remember { mutableStateOf(false) }
        var settingsFrame by remember { mutableStateOf<java.awt.Frame?>(null) }
        var globalShortcut by remember { mutableStateOf<GlobalPttShortcut?>(null) }
        fun closeSettings() { showSettings = false; settingsFrame = null }
        LaunchedEffect(settings.childMode) {
            if (settings.childMode && showSettings) { settingsViewModel.onAction(SettingsAction.Close); closeSettings() }
        }
        remember(settings.languageMode) { applyLanguagePreference(settings.languageMode) }
        Window(onCloseRequest = ::exitApplication, title = "Walkie Talkie",
            state = rememberWindowState(width = 480.dp, height = 820.dp),
            icon = painterResource(Res.drawable.family_app_icon)) {
            // Not `koinViewModel()` — desktop has no `ViewModelStoreOwner` for a bare `Window`
            // to bind one to, and since the Voyager step it would not even be the right tool:
            // the feature DI modules register the view models as Koin `single`s, so *any*
            // resolution site (this one, above `key(language)`, or a screen root below it)
            // provably gets the same instance. Resolving here rather than letting the root
            // `Navigator` sit under a recreated VM on a language change is still deliberate —
            // the view models front the session, and `key(language)` must not rebuild them.
            val mainViewModel = koinInject<MainViewModel>()
            val globalPtt = remember(window) { GlobalPttShortcut(window) }
            SideEffect { globalShortcut = globalPtt }
            val radioKeyboard = remember(window, globalPtt) { DesktopRadioKeyboardShortcuts(window, globalPtt) }
            DisposableEffect(globalPtt) { onDispose { globalPtt.close() } }
            DisposableEffect(window, settings.childMode) {
                val constraint = if (settings.childMode) ChildWindowRatio(window) else null
                onDispose { constraint?.close() }
            }
            val snackbarHostState = remember { SnackbarHostState() }
            val effects = rememberPttHostUiEffects(snackbarHostState)

            // The Android app does this from MainActivity.onStart(), gated on a runtime
            // permission result; desktop has no such permission, so it happens once, up front —
            // and since a grant in onMicPermissionResult dispatches InitConnection itself, this
            // is what starts the session (through DesktopPttSessionLauncher straight into
            // PttController.start()).
            LaunchedEffect(Unit) { mainViewModel.onMicPermissionResult(granted = true) }

            val language = settings.languageMode
            // Applied during composition, not from a LaunchedEffect: an effect runs *after* the
            // first pass has already resolved every string against the old locale.
            remember(language) { applyLanguagePreference(language) }
            key(language) {
                PTTdroidTheme(darkTheme = settings.themeMode.isDark(isSystemInDarkTheme())) {
                    // Voyager Navigator, same as the other two hosts. History stays reachable
                    // (its icon is on the shared MainScreen) though its list stays empty on
                    // desktop by decision: capture is inert while always foreground — see
                    // `ForegroundProvider` in di/SharedDiDesktop.kt. Desktop has no system back
                    // (Voyager's BackHandler actual is a no-op on JVM), so the in-screen arrows
                    // remain the only route out of Settings/History here — behaviour identical to
                    // the pre-Voyager router on this platform.
                    CompositionLocalProvider(
                        LocalPttUiEffects provides effects,
                        LocalRadioKeyboardShortcuts provides radioKeyboard,
                        LocalOpenSettingsWindow provides {
                            if (showSettings) { settingsFrame?.let { it.extendedState = it.extendedState and java.awt.Frame.ICONIFIED.inv(); it.toFront(); it.requestFocus() } }
                            else if (!settings.childMode) showSettings = true
                        },
                    ) {
                        Navigator(MainScreen)
                        val controller = koinInject<com.github.devapro.pttdroid.domain.PttController>()
                        val multiRx = koinInject<com.github.devapro.pttdroid.domain.MultiRxCoordinator>()
                        val radio by controller.state.collectAsState()
                        val rx by multiRx.state.collectAsState()
                        DesktopUpdatePrompt(repository, updateControls, settings.childMode,
                            radio.isTransmitting || radio.isRequestingFloor || radio.isReceiving || rx.busy || radio.historyPlayingId != null,
                            { exitApplication() })
                    }
                }
            }
        }
        if (showSettings && !settings.childMode) {
            val shortcut = globalShortcut
            if (shortcut != null) {
                Window(onCloseRequest = { settingsViewModel.onAction(SettingsAction.Close); closeSettings() },
                    title = stringResource(Res.string.settings),
                    state = rememberWindowState(width = 1000.dp, height = 750.dp),
                    icon = painterResource(Res.drawable.family_app_icon)) {
                    SideEffect { settingsFrame = window }
                    DisposableEffect(window) {
                        window.minimumSize = java.awt.Dimension(660, 480)
                        onDispose { settingsFrame = null }
                    }
                    val snackbar = remember { SnackbarHostState() }
                    val effects = rememberPttHostUiEffects(snackbar)
                    PTTdroidTheme(darkTheme = settings.themeMode.isDark(isSystemInDarkTheme())) {
                        CompositionLocalProvider(
                            LocalPttUiEffects provides effects,
                            LocalCloseSettingsWindow provides { closeSettings() },
                            LocalDesktopShortcutSettings provides { shortcut.Settings() },
                            com.github.devapro.pttdroid.ui.LocalUpdateControls provides updateControls,
                        ) { SettingsScreen.Content() }
                    }
                }
            }
        }
    }
}
