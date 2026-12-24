package com.github.devapro.pttdroid.features.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import com.github.devapro.pttdroid.domain.ContactPresence
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.network.ChannelDirectoryClient
import com.github.devapro.pttdroid.network.TenantChannel
import com.github.devapro.pttdroid.network.TenantProfile
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import com.github.devapro.pttdroid.data.settings.FamilyPin
import com.github.devapro.pttdroid.data.settings.AudioOutput
import com.github.devapro.pttdroid.domain.PttController
import com.github.devapro.pttdroid.domain.MultiRxCoordinator
import com.github.devapro.pttdroid.network.ChannelAccessIssue
import com.github.devapro.pttdroid.features.api.main.MainAction
import kotlinx.coroutines.launch
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.features.api.history.HistoryScreen
import com.github.devapro.pttdroid.features.api.main.MainScreenFactory
import com.github.devapro.pttdroid.features.api.settings.SettingsScreen
import com.github.devapro.pttdroid.features.api.settings.LocalOpenSettingsWindow
import com.github.devapro.pttdroid.history.HistoryBadge
import com.github.devapro.pttdroid.ui.LocalPttUiEffects
import com.github.devapro.pttdroid.ui.rememberPttUiEvents
import org.koin.compose.koinInject

/**
 * The Main screen's root: everything the pre-Voyager host used to thread in is resolved here.
 *
 * [MainViewModel] comes from Koin (registered `single` by [registerMainScreenDi], which is what
 * makes one instance per process the rule rather than a coincidence of who happened to resolve it
 * first), the endpoint / `audioOutput` / `playbackVolume` readouts and the `historyUnread` badge
 * come from `:shared`'s `SettingsRepository` and `HistoryBadge` singles, and the two nav callbacks
 * push this slice's own destinations — the `:features-api:*` `Screen` markers, which is the only
 * thing `:features:main` is allowed to know about Settings and History (no `:features:x` →
 * `:features:y` edge exists, and none is needed to push a screen).
 *
 * The host's [com.github.devapro.pttdroid.ui.PttUiEffects] is where this screen's one-shot events
 * go: [rememberPttUiEvents] collects **this view model's** event channel, so
 * `RequestMicPermission` (from `InitConnectionReducer`/`StartSpeakReducer` when the microphone is
 * not granted yet) reaches the platform prompt. [MainScreen] itself stays a pure function of its
 * arguments — previews and `MainScreenTest` drive it directly, with no Koin or Navigator around.
 */
class MainScreenFactoryImpl : MainScreenFactory {
    @Composable
    override fun CreateMainScreen() {
        val viewModel = koinInject<MainViewModel>()
        val settingsRepository = koinInject<SettingsRepository>()
        val historyBadge = koinInject<HistoryBadge>()
        val effects = LocalPttUiEffects.current
        val navigator = LocalNavigator.currentOrThrow
        val openSettingsWindow = LocalOpenSettingsWindow.current

        val state by viewModel.state.collectAsState()
        val loadedSettings by settingsRepository.settings.collectAsState(initial = null)
        val settings = loadedSettings ?: return
        val historyUnread by historyBadge.unread.collectAsState()
        val unheardCount by historyBadge.unheardCount.collectAsState()

        rememberPttUiEvents(viewModel.event, effects)

        val scope = rememberCoroutineScope()
        val controller = koinInject<PttController>()
        val directContacts by controller.directContacts.collectAsState()
        val directPresence by controller.directPresence.collectAsState()
        val backlog by controller.manualBacklog.collectAsState()
        val historyRecords by koinInject<com.github.devapro.pttdroid.history.HistoryStore>().records.collectAsState(initial=emptyList())
        val unreadIds=historyRecords.filter { it.unheard }.map { it.id }.toSet()
        var showDirect by remember { mutableStateOf(false) }
        var showPhoneChoices by remember { mutableStateOf(false) }
        val phoneTenants by controller.phoneTenants.collectAsState()
        val phoneSupported=settings.tenantId?.let { it in phoneTenants }==true
        val phone=state.ptt.phone
        PhoneCallDialog(phone,controller,state.micPermissionGranted)
        val directChoices = directContacts[settings.tenantId].orEmpty().sortedWith(compareBy({ directPresence[it]?.status?.ordinal ?: ContactPresence.UNKNOWN.ordinal },{it.nickname.lowercase()}))
        LaunchedEffect(showDirect,settings.tenantId) { if(showDirect) controller.refreshDirectPresence() }
        val directory = koinInject<ChannelDirectoryClient>()
        val legacyCatalog by directory.catalog.collectAsState()
        val tenantCatalogs by directory.tenantCatalogs.collectAsState()
        val memberships by directory.tenantMemberships.collectAsState()
        val profile by settingsRepository.tenantProfile.collectAsState(initial = TenantProfile())
        val catalog = if (settings.tenantId == null) legacyCatalog else tenantCatalogs[settings.tenantId]
        val activeTenant = memberships.firstOrNull { it.tenant.id == settings.tenantId }?.tenant
        val tenantRxAvailable = settings.tenantId != null && memberships.any { it.mayMultiRx }
        var presence by remember(settings.tenantId) { mutableStateOf<Map<Int, List<String>>>(emptyMap()) }
        LaunchedEffect(settings.tenantId, state.ptt.tenantId, settings.childMode, settings.serverHost, settings.serverPort, settings.useTls, state.ptt.isConnected) {
            presence = emptyMap()
            if (!settings.childMode && state.ptt.isConnected && state.ptt.tenantId == settings.tenantId && directory.supported(settings)) {
                while (true) {
                    try { presence = directory.presence(settings) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { presence = emptyMap() }
                    kotlinx.coroutines.delay(3000)
                }
            }
        }
        val issue by controller.channelIssue.collectAsState()
        var showPin by remember { mutableStateOf(false) }
        LaunchedEffect(issue) { showPin = issue?.code in setOf("channel_pin_required", "channel_pin_invalid") }
        val micDb by controller.micDb.collectAsState()
        val micPeakDb by controller.micPeakDb.collectAsState()
        val feedbackBlocked by controller.feedbackBlocked.collectAsState()
        var tuning by remember { mutableStateOf<Int?>(null) }
        DisposableEffect(Unit) { onDispose { controller.previewVoxSensitivity(null) } }
        LaunchedEffect(settings.voxEnabled, settings.childMode) {
            if (!settings.voxEnabled || settings.childMode) {
                tuning = null
                controller.previewVoxSensitivity(null)
            }
        }
        var unlock by remember { mutableStateOf(false) }
        if (settings.requiresInvite && inviteWizardAvailable) {
            if (settings.childMode) {
                FamilyUnlock(onDismiss = {}, onVerify = { settingsRepository.unlockChildMode(it) })
            } else {
                InviteSetup(settingsRepository, settings.displayName, onActivated = {
                    controller.switchTenant()
                    viewModel.onAction(MainAction.InitConnection)
                }, onCustom = { navigator.push(SettingsScreen) })
            }
            return
        }
        if (unlock) {
            FamilyUnlock(onDismiss = { unlock = false }, onVerify = { pin ->
                val ok = settingsRepository.unlockChildMode(pin)
                if (ok) unlock = false
                ok
            })
        }
        val currentIssue = issue?.takeIf { it.tenantId == settings.tenantId }
        com.github.devapro.pttdroid.ui.ReleaseNotesOnLaunch(settingsRepository, !settings.childMode && !showPin && !unlock)
        if (showPin && currentIssue != null) {
            ChannelPinDialog(currentIssue, catalog?.channels?.firstOrNull { it.id == currentIssue.channel },
                onDismiss = { showPin = false }, onSubmit = { pin, remember ->
                    val saved = directory.enter(currentIssue.channel, pin, remember, currentIssue.tenantId)
                    showPin = false
                    saved
                })
        }
        val currentCatalog = catalog.takeIf { directory.supported(settings) }
        val multiRx = koinInject<MultiRxCoordinator>()
        val rxState by multiRx.state.collectAsState()
        val txMeter by controller.txMeter.collectAsState()
        val primaryMeter by controller.rxMeter.collectAsState()
        val playbackMeter by controller.playbackMeter.collectAsState()
        val multiMeter by multiRx.rxMeter.collectAsState()
        var showRx by remember { mutableStateOf(false) }
        var rxPin by remember { mutableStateOf<ChannelAccessIssue?>(null) }
        LaunchedEffect(settings.childMode, showPin, settings.multiRxEnabled, settings.tenantId) {
            if (settings.childMode || showPin || (settings.tenantId == null && !settings.multiRxEnabled)) { showRx = false; rxPin = null }
        }
        if (!settings.childMode && settings.tenantId != null && showRx) {
            val allPresence = com.github.devapro.pttdroid.ui.rememberTenantRxPresence(directory, settings, memberships)
            val primary = TenantChannel(settings.tenantId!!, settings.channel)
            val primaryPresence = if (state.ptt.isConnected && state.ptt.tenantId == settings.tenantId && state.ptt.channel == primary.channel) mapOf(primary to state.ptt.listeners) else emptyMap()
            TenantMultiRxDialog(memberships, tenantCatalogs, primary, settings.tenantRx, rxState,
                onDismiss = { showRx = false }, onSave = { selected -> showRx = false; scope.launch { settingsRepository.setTenantRx(selected) } },
                onPin = { access -> showRx = false; rxPin = access }, presence = allPresence + primaryPresence)
        } else if (!settings.childMode && settings.multiRxEnabled && showRx) {
            MultiRxDialog(currentCatalog?.channels.orEmpty(), settings.channel, settings.rxChannels, rxState,
                onDismiss = { showRx = false }, onSave = { selected ->
                    showRx = false
                    scope.launch { settingsRepository.setRxChannels(selected) }
                }, onPin = { access -> showRx = false; rxPin = access },
                presence = presence + (if (state.ptt.isConnected) mapOf(state.ptt.channel to state.ptt.listeners) else emptyMap()))
        }
        if (!settings.childMode && (settings.multiRxEnabled || settings.tenantId != null)) rxPin?.let { access ->
            ChannelPinDialog(access, (if (access.tenantId == null) currentCatalog else tenantCatalogs[access.tenantId])?.channels?.firstOrNull { it.id == access.channel },
                onDismiss = { rxPin = null }, onSubmit = { pin, remember ->
                    val saved = directory.enter(access.channel, pin, remember, access.tenantId)
                    rxPin = null
                    saved
                })
        }
        if(showDirect) AlertDialog(
            onDismissRequest={showDirect=false},
            title={Text(stringResource(if(showPhoneChoices)Res.string.phone_select else Res.string.direct_select))},
            text={Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())) {
                if(!showPhoneChoices)TextButton(onClick={controller.selectDirect(null);showDirect=false}) { Text(stringResource(Res.string.direct_group)) }
                directChoices.forEach { target ->
                    val presence=directPresence[target]
                    val status=presence?.status ?: ContactPresence.UNKNOWN
                    val tint=when(status) {
                        ContactPresence.ONLINE -> Color(0xFF16803C)
                        ContactPresence.RECENT -> Color(0xFFDB7900)
                        ContactPresence.OFFLINE -> Color(0xFFD23C36)
                        ContactPresence.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val label=stringResource(when(status) {
                        ContactPresence.ONLINE -> Res.string.direct_online
                        ContactPresence.RECENT -> Res.string.direct_recent
                        ContactPresence.OFFLINE -> Res.string.direct_offline
                        ContactPresence.UNKNOWN -> Res.string.direct_unknown
                    })
                    TextButton(onClick={if(showPhoneChoices)controller.selectPhone(target) else controller.selectDirect(target);showDirect=false;scope.launch { controller.refreshDirectPresence() }},modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(target.nickname,color=tint)
                            Text(label + (if(presence?.mobileOnline==true) " · "+stringResource(Res.string.direct_mobile) else "") + (if(presence?.desktopOnline==true) " · "+stringResource(Res.string.direct_desktop) else ""),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }},
            confirmButton={TextButton(onClick={showDirect=false}){Text(stringResource(Res.string.direct_close))}},
        )
        // Bind only on the radio destination, never inside settings/history or PIN dialogs.
        LocalRadioKeyboardShortcuts.current?.Bind(
            enabled = !phone.busy && !state.ptt.phoneMode && !unlock && !showPin && !showRx && !showDirect && rxPin == null,
            onStep = { direction ->
                val live = controller.state.value
                if (!settings.childMode && !live.isTransmitting && !live.isRequestingFloor && !live.isRecordingDirect) {
                    val channels = currentCatalog?.channels?.filter { it.enabled }?.map { it.id }?.sorted()
                        ?: (if (settings.tenantId != null) 1..20 else AppSettings.CHANNEL_RANGE).toList()
                    val target = if (direction > 0) channels.firstOrNull { it > live.channel }
                        else channels.lastOrNull { it < live.channel }
                    target?.let { viewModel.onAction(MainAction.SetChannel(it)) }
                }
            },
            onPress = {
                val live = controller.state.value
                if (state.micPermissionGranted && settings.pttToggle && (live.canTalk || live.isTransmitting || live.isRequestingFloor || live.isRecordingDirect)) {
                    controller.toggleTalk()
                    false // Space key-up must not release a latched transmission.
                } else if (state.micPermissionGranted && live.canTalk) {
                    controller.requestTalk()
                    true
                } else false
            },
            onRelease = { controller.releaseTalk() },
        )
        val alertNotice by controller.radioNotice.collectAsState()
        val callResult by controller.callResult.collectAsState()
        val hasReplay by controller.quickReplayAvailable.collectAsState(initial=false)
        val replayPlaying=state.ptt.historyPlayingId==com.github.devapro.pttdroid.history.HistoryPlayback.QUICK_REPLAY_ID
        MainScreen(
            state = state,
            txMeter = txMeter,
            rxMeter = if (state.ptt.isReceivingDirect || !rxState.enabled) primaryMeter else multiMeter,
            playbackMeter = playbackMeter,
            endpoint = "${settings.serverHost}:${settings.serverPort}",
            snackbarHostState = effects.snackbarHostState,
            onAction = viewModel::onAction,
            historyUnread = historyUnread,
            onOpenSettings = { if (!settings.childMode) { if (openSettingsWindow != null) openSettingsWindow() else navigator.push(SettingsScreen) } },
            onOpenHistory = { if (!settings.childMode) navigator.push(HistoryScreen) },
            childMode = settings.childMode,
            childDisplayName = settings.displayName,
            tenantSelector = if (!settings.childMode && settings.tenantId != null && memberships.size > 1) ({
                TenantSelector(memberships, settings.tenantId!!, !phone.busy && !state.ptt.isTransmitting && !state.ptt.isRequestingFloor && !state.ptt.isRecordingDirect) { id ->
                    scope.launch {
                        val remembered = profile.forTenant(id)
                        val channels = tenantCatalogs[id]?.channels?.filter { it.enabled }.orEmpty()
                        val channel = channels.firstOrNull { it.id == remembered.channel } ?: channels.firstOrNull()
                        if (channel != null && settingsRepository.selectTenantChannel(TenantChannel(id, channel.id))) controller.switchTenant()
                    }
                }
            }) else null,
            directSelector = if(settings.tenantId!=null && (directChoices.isNotEmpty() || state.ptt.directTarget!=null || state.ptt.phoneMode)) ({
                val enabled=!phone.busy && !state.ptt.isTransmitting && !state.ptt.isRequestingFloor && !state.ptt.isRecordingDirect
                val direct=state.ptt.directTarget
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(Res.string.direct_tx_destination),style=MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        val groupSelected=direct==null && !state.ptt.phoneMode
                        if(groupSelected) Button(onClick={controller.selectDirect(null)},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF166534),contentColor=Color.White)) { Text(stringResource(Res.string.direct_group),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium) }
                        else OutlinedButton(onClick={controller.selectDirect(null)},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp)) { Text(stringResource(Res.string.direct_group),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium) }
                        if(direct!=null && !state.ptt.phoneMode) Button(onClick={showPhoneChoices=false;showDirect=true},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF166534),contentColor=Color.White)) { Text(stringResource(Res.string.direct_mode),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium) }
                        else OutlinedButton(onClick={showPhoneChoices=false;showDirect=true},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp)) { Text(stringResource(Res.string.direct_mode),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium) }
                        if(phoneSupported || state.ptt.phoneMode){
                            if(state.ptt.phoneMode)Button(onClick={showPhoneChoices=true;showDirect=true},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled && phoneSupported,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF166534),contentColor=Color.White)){Text(stringResource(Res.string.phone_mode),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium)}
                            else OutlinedButton(onClick={controller.selectPhone(null);showPhoneChoices=true;showDirect=true},modifier=Modifier.weight(1f).heightIn(min=56.dp),enabled=enabled && phoneSupported,contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=6.dp,vertical=8.dp)){Text(stringResource(Res.string.phone_mode),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelMedium)}
                        }
                    }
                    if(!state.ptt.phoneMode)Text(direct?.nickname?.let { stringResource(Res.string.direct_target,it) } ?: stringResource(Res.string.main_channel_number,state.ptt.channel),maxLines=1,style=MaterialTheme.typography.bodyMedium,modifier=Modifier.height(22.dp))
                    if(direct!=null) {
                        val info=directPresence[direct]
                        val status=info?.status ?: ContactPresence.UNKNOWN
                        val statusText=stringResource(when(status) {
                            ContactPresence.ONLINE -> Res.string.direct_online
                            ContactPresence.RECENT -> Res.string.direct_recent
                            ContactPresence.OFFLINE -> Res.string.direct_offline
                            ContactPresence.UNKNOWN -> Res.string.direct_unknown
                        })
                        val mins=info?.dndSinceMs?.let { ((kotlin.time.Clock.System.now().toEpochMilliseconds()-it)/60000).coerceAtLeast(0) }
                        val dnd=when(info?.dndState) {
                            "ON","PARTIAL" -> if(mins!=null) stringResource(if(info.dndState=="PARTIAL") Res.string.direct_dnd_partial else Res.string.direct_dnd_minutes,mins.toInt()) else stringResource(Res.string.direct_dnd_on)
                            "OFF" -> stringResource(Res.string.direct_dnd_off)
                            else -> stringResource(Res.string.direct_dnd_unknown)
                        }
                        Text(statusText+" · "+dnd,style=MaterialTheme.typography.bodySmall,color=if(info?.dndState in setOf("ON","PARTIAL")) Color(0xFFB36B00) else MaterialTheme.colorScheme.onSurfaceVariant)
                        info?.directUnheardCount?.let { Text(stringResource(Res.string.direct_unheard_count,it),style=MaterialTheme.typography.bodySmall) }
                    }
                    if(!state.ptt.phoneMode)Text(stringResource(Res.string.direct_rx_both),style=MaterialTheme.typography.labelSmall)
                }
            }) else null,
            phoneControl={modifier -> PhoneDialPanel(modifier,state.ptt.phoneTarget,phone,phoneSupported && state.micPermissionGranted,controller,{showPhoneChoices=true;showDirect=true})},
            radioNotice = alertNotice,
            onCall = if (settings.tenantId != null) controller::callSelected else null,
            callEnabled = !phone.busy && state.ptt.directTarget != null && !state.ptt.automaticDnd && !state.ptt.isReceiving && !rxState.busy,
            callResult = callResult.takeIf { state.ptt.directTarget != null },
            onReplay = controller::replayLastReceived,
            replayEnabled = !phone.busy && hasReplay && !state.ptt.automaticDnd && !state.ptt.isReceiving && !state.ptt.isTransmitting && !state.ptt.isRequestingFloor && !state.ptt.isRecordingDirect && state.ptt.historyPlayingId==null && !rxState.busy,
            replayPlaying = replayPlaying,
            childTenantName = activeTenant?.name.orEmpty(),
            occupiedChannels = if (state.ptt.isConnected && state.ptt.tenantId == settings.tenantId) presence + (if (settings.tenantId == null) rxState.listeners else rxState.tenantListeners.filterKeys { it.tenantId == settings.tenantId }.mapKeys { it.key.channel }).filterValues { it.isNotEmpty() } + (state.ptt.channel to state.ptt.listeners.ifEmpty { presence[state.ptt.channel].orEmpty() }) else emptyMap(),
            voxEnabled = settings.voxEnabled,
            feedbackBlocked = feedbackBlocked,
            channelName = currentCatalog?.channels?.firstOrNull { it.id == state.ptt.channel }?.name.orEmpty(),
            availableChannels = currentCatalog?.channels?.filter { it.enabled }?.map { it.id } ?: if (settings.tenantId != null) (1..20).toList() else null,
            channelNames = currentCatalog?.channels?.associate { it.id to it.name }.orEmpty(),
            pttToggle = settings.pttToggle,
            unheardCount = unheardCount,
            childBacklogCount=backlog.count { it.id in unreadIds },
            onPlayBacklog=if(settings.childMode) controller::playNextBacklog else null,
            dnd = settings.doNotDisturb || state.ptt.automaticDnd,
            dndChangeEnabled = !state.ptt.automaticDnd && !state.ptt.isReceiving && !rxState.busy && state.ptt.historyPlayingId == null,
            onTogglePttMode = if (settings.childMode) null else ({
                val live = controller.state.value
                if (!live.isTransmitting && !live.isRequestingFloor && !live.isRecordingDirect) scope.launch { settingsRepository.setPttToggle(!settings.pttToggle) }
            }),
            onToggleDnd = if (settings.childMode) null else ({
                val live = controller.state.value
                if (!live.isTransmitting && !live.isRequestingFloor && !live.isRecordingDirect && !live.isReceiving && !rxState.busy && live.historyPlayingId == null) {
                    scope.launch { settingsRepository.setDoNotDisturb(!settings.doNotDisturb) }
                }
            }),
            rxPanel = if (settings.childMode || !directory.supported(settings)) null else if (settings.tenantId != null) {
                if (tenantRxAvailable || settings.tenantRx.isNotEmpty()) ({ TenantMultiRxPanel(settings.tenantRx, rxState) { showRx = true } }) else null
            } else if (!settings.multiRxEnabled) null else ({
                MultiRxPanel(settings.channel, settings.rxChannels, currentCatalog?.channels.orEmpty(), rxState,
                    paused = state.ptt.isTransmitting || state.ptt.isRequestingFloor,
                    onConfigure = { showRx = true })
            }),
            channelAccess = if (currentIssue == null) null else ({
                if (currentIssue.code == "unauthorized") Text(stringResource(Res.string.tenant_radio_denied))
                else if (currentIssue.code == "channel_disabled") Text(stringResource(Res.string.channel_disabled))
                else TextButton(onClick = { showPin = true }) { Text(stringResource(if (currentIssue.code == "channel_pin_rate_limited") Res.string.channel_rate_limited else Res.string.channel_enter_pin)) }
            }),
            voxGate = if (settings.childMode || !settings.voxEnabled || !FamilyPin.supported) null else ({
                VoxGate(tuning ?: settings.voxSensitivity, micDb, state.ptt.voxListening || state.ptt.isTransmitting, feedbackBlocked,
                    peak = micPeakDb,
                    onChange = { value -> tuning = value; controller.previewVoxSensitivity(value) },
                    onFinished = {
                        val value = tuning
                        if (value != null) scope.launch {
                            settingsRepository.setVoxSensitivity(value)
                            settingsRepository.settings.first { it.voxSensitivity == value || it.childMode }
                            if (tuning == value) { tuning = null; controller.previewVoxSensitivity(null) }
                        }
                    })
            }),
            onToggleVox = if (!FamilyPin.supported) null else ({
                scope.launch { settingsRepository.setVoxEnabled(!settings.voxEnabled) }
                Unit
            }),
            onToggleChildMode = if (!FamilyPin.supported || !settings.childMode) null else ({ unlock = true; Unit }),
            audioOutput = settings.audioOutput,
            playbackVolume = settings.playbackVolume,
            deviceVolume = controller.deviceVolume.collectAsState().value,
            autoDeviceVolume = settings.autoDeviceVolume,
            automaticVolumeAvailable = controller.automaticVolumeAvailable.collectAsState().value,
        )
    }
}
