package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.github.devapro.pttdroid.domain.RadioAudioSample
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.AudioOutput
import com.github.devapro.pttdroid.domain.ConnectionStatus
import com.github.devapro.pttdroid.domain.PttState
import com.github.devapro.pttdroid.features.api.main.MainAction
import com.github.devapro.pttdroid.features.api.main.MainState
import com.github.devapro.pttdroid.shared.resources.*
// PttUiStatus and ui/components/ stayed in :shared in Phase 2 (they move to :core in a later
// phase) — this import is the seam between the moved screen and the foundation it still reads.
import com.github.devapro.pttdroid.ui.PttUiStatus
import com.github.devapro.pttdroid.ui.components.AudioOutputControl
import com.github.devapro.pttdroid.ui.components.ChannelSelector
import com.github.devapro.pttdroid.ui.components.ErrorBanner
import com.github.devapro.pttdroid.ui.components.PTTButton
import com.github.devapro.pttdroid.ui.components.StatusCard
import com.github.devapro.pttdroid.ui.theme.PTTdroidTheme
import org.jetbrains.compose.resources.stringResource

/**
 * The radio.
 *
 * Laid out around one claim: the button is the screen. Everything above it is a readout that
 * has to be legible in a glance and then stop competing for attention, and the button itself
 * sits in the bottom half where a thumb actually lands — the previous layout stacked everything
 * from the top and left the reachable third of the phone empty.
 *
 * In landscape the readout moves beside the button instead of above it, because the vertical
 * stack squeezed a 240.dp disc into whatever was left, which was not enough.
 *
 * [audioOutput] and [playbackVolume] come from the host's `SettingsRepository` collection, the
 * same way [endpoint] does, rather than from `PttState`: they are stored preferences the screen
 * renders, not session state `PttController` derives. [canRouteAudioOutput] defaults to this
 * platform's own capability so desktop drops the speaker/earpiece keys and keeps the slider —
 * see `domain/PlatformCapabilities.kt`.
 *
 * The screen renders its own [MainState]. [historyUnread] is passed in rather than read from
 * state — the badge's
 * derivation lives in `:shared`'s `HistoryBadge`, and this keeps the
 * `:features:main -> :features:history` edge from ever existing. The gear and history buttons
 * call [onOpenSettings]/[onOpenHistory] rather than dispatching nav actions: navigation is host
 * state, not screen state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: MainState,
    endpoint: String,
    snackbarHostState: SnackbarHostState,
    onAction: (MainAction) -> Unit,
    historyUnread: Boolean,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier,
    audioOutput: AudioOutput = AudioOutput.DEFAULT,
    playbackVolume: Float = AppSettings.DEFAULT_PLAYBACK_VOLUME,
    canRouteAudioOutput: Boolean = com.github.devapro.pttdroid.domain.canRouteAudioOutput,
    childMode: Boolean = false,
    onToggleChildMode: (() -> Unit)? = null,
    voxEnabled: Boolean = false,
    onToggleVox: (() -> Unit)? = null,
    voxGate: (@Composable () -> Unit)? = null,
    feedbackBlocked: Boolean = false,
    channelName: String = "",
    availableChannels: List<Int>? = null,
    channelAccess: (@Composable () -> Unit)? = null,
    channelNames: Map<Int, String> = emptyMap(),
    rxPanel: (@Composable () -> Unit)? = null,
    pttToggle: Boolean = false,
    childDisplayName: String = "",
    occupiedChannels: Map<Int, List<String>> = emptyMap(),
    tenantSelector: (@Composable () -> Unit)? = null,
    directSelector: (@Composable () -> Unit)? = null,
    phoneControl: (@Composable (Modifier) -> Unit)? = null,
    radioNotice: com.github.devapro.pttdroid.domain.RadioAlertNotice? = null,
    onCall: (() -> Unit)? = null,
    callEnabled: Boolean = false,
    callResult: Int? = null,
    onReplay: (() -> Unit)? = null,
    replayEnabled: Boolean = false,
    replayPlaying: Boolean = false,
    childTenantName: String = "",
    unheardCount: Int = 0,
    childBacklogCount:Int=0,
    onPlayBacklog:(()->Unit)?=null,
    dnd: Boolean = false,
    dndChangeEnabled: Boolean = true,
    onToggleDnd: (() -> Unit)? = null,
    onTogglePttMode: (() -> Unit)? = null,
    txMeter: RadioAudioSample? = null,
    rxMeter: RadioAudioSample? = null,
    playbackMeter: RadioAudioSample? = null,
    deviceVolume:Float?=null,
    autoDeviceVolume:Boolean=false,
    automaticVolumeAvailable:Boolean=false,
) {
    val ptt = state.ptt
    val status = PttUiStatus.of(ptt)
    val canPress = status.isControlLive && state.micPermissionGranted && !ptt.automaticDnd && !ptt.phone.busy && !ptt.phoneMode
    val historyPlaying = ptt.historyPlayingId != null && !ptt.isTransmitting && !ptt.isRecordingDirect
    val meterSample = when {
        ptt.isTransmitting || ptt.isRecordingDirect -> txMeter
        historyPlaying -> playbackMeter
        else -> rxMeter
    }

    Box(modifier = modifier.fillMaxSize()) {
    if (childMode) ChildRadioBody(Modifier.fillMaxSize())
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = if (childMode) Color.Transparent else MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (childMode) Color.Transparent else MaterialTheme.colorScheme.background,
                    scrolledContainerColor = if (childMode) Color.Transparent else MaterialTheme.colorScheme.background,
                    titleContentColor = if (childMode) Color(0xFF20252A) else MaterialTheme.colorScheme.onBackground,
                    actionIconContentColor = if (childMode) Color(0xFF20252A) else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                actions = {
                    if (onToggleVox != null) {
                        TextButton(onClick = onToggleVox, enabled = state.micPermissionGranted || voxEnabled) {
                            Text(stringResource(when {
                                !voxEnabled -> Res.string.vox_off
                                feedbackBlocked -> Res.string.vox_feedback_short
                                ptt.voxListening && ptt.isTransmitting -> Res.string.vox_tx_short
                                ptt.voxListening -> Res.string.vox_on
                                else -> Res.string.vox_paused
                            }), color = if (voxEnabled && ptt.voxListening) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (onToggleChildMode != null) {
                        IconButton(onClick = onToggleChildMode) {
                            Icon(
                                painter = painterResource(if (childMode) Res.drawable.ic_family_locked else Res.drawable.ic_family_unlocked),
                                contentDescription = stringResource(if (childMode) Res.string.family_unlock else Res.string.family_lock),
                            )
                        }
                    }
                    if (!childMode) {
                    // Left of Settings, which it competes with for attention only when a
                    // record actually arrived: the badge is the whole cue — no notification.
                    BadgedBox(
                        badge = {
                            if (unheardCount > 0) {
                                Badge(containerColor = MaterialTheme.colorScheme.error) { Text(unheardCount.toString()) }
                            } else if (historyUnread) {
                                Badge(containerColor = MaterialTheme.colorScheme.error)
                            }
                        },
                    ) {
                        IconButton(onClick = { onOpenHistory() }) {
                            Icon(
                                painter = painterResource(Res.drawable.ic_history),
                                contentDescription = stringResource(Res.string.cd_history),
                            )
                        }
                    }
                    IconButton(onClick = { onOpenSettings() }) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_settings),
                            contentDescription = stringResource(Res.string.cd_settings),
                        )
                    }
                    }
                },
            )
        },
    ) { insets ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .padding(horizontal = 20.dp),
        ) {
            // Captured here: inside the Row/Column below, `maxWidth` is no longer in scope.
            val availableWidth = maxWidth
            val availableHeight = maxHeight

            if (childMode) {
                Column(
                    modifier = Modifier.fillMaxSize().widthIn(max = READOUT_MAX_WIDTH).align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    ChildRadioName(childDisplayName)
                    if (childTenantName.isNotBlank()) Text(childTenantName)
                    Spacer(Modifier.height(12.dp))
                    Header(status, ptt, endpoint, onAction, childMode = true)
                    Spacer(Modifier.height(12.dp))
                    channelAccess?.invoke()
                    if (ptt.directTarget == null && !ptt.phoneMode) Text(if (channelName.isBlank()) stringResource(Res.string.main_channel_number, ptt.channel) else ptt.channel.toString().padStart(2, '0') + " – " + channelName,
                        style = MaterialTheme.typography.titleMedium, color = Color(0xFF20252A))
                    directSelector?.invoke()
                    if(onPlayBacklog!=null && childBacklogCount>0) {
                        TextButton(onClick=onPlayBacklog,enabled=!ptt.isReceiving && !ptt.isTransmitting && !ptt.isRequestingFloor && !ptt.isRecordingDirect && ptt.historyPlayingId==null) {
                            Text(stringResource(Res.string.child_play_backlog,childBacklogCount),color=Color(0xFF20252A))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    if(ptt.phoneMode && phoneControl!=null)phoneControl(Modifier.fillMaxWidth()) else TalkControl(
                        status = status, enabled = canPress,
                        diameter = minOf(discDiameter(availableWidth * 0.65f, availableHeight * 0.50f), 240.dp),
                        micPermissionGranted = state.micPermissionGranted,
                        isTransmitting = ptt.isTransmitting || ptt.isRequestingFloor || ptt.isRecordingDirect,
                        toggleMode = pttToggle, onAction = onAction, childMode = true,
                        meterSample = meterSample,
                        historyPlaying = historyPlaying,
                        onCall = onCall,
                        callEnabled = callEnabled,
                        callResult = callResult,
                        onReplay = onReplay,
                        replayEnabled = replayEnabled,
                        replayPlaying = replayPlaying,
                    )
                }
            } else if (availableWidth > availableHeight) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Header(status, ptt, endpoint, onAction)
                        radioNotice?.let { notice -> Text(stringResource(if(notice.call) Res.string.radio_call_from else Res.string.radio_message_from,notice.sender),color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.titleMedium) }
                        if(ptt.automaticDnd)Text(stringResource(Res.string.audio_call_dnd_active),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.height(16.dp))
                        AudioOut(
                            output = audioOutput,
                            volume = playbackVolume,
                            deviceVolume=deviceVolume,
                            autoDeviceVolume=autoDeviceVolume,
                            automaticVolumeAvailable=automaticVolumeAvailable,
                            canRoute = canRouteAudioOutput,
                            onAction = onAction,
                            // Capped like the status card above it: this column is half a
                            // tablet wide, and a slider that long makes every small change a
                            // large gesture.
                            modifier = Modifier.widthIn(max = READOUT_MAX_WIDTH),
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        channelAccess?.invoke()
                        if (voxEnabled) voxGate?.invoke()
                        tenantSelector?.invoke()
                        directSelector?.invoke()
                        if (ptt.directTarget == null && !ptt.phoneMode) ChannelSelector(
                            channel = ptt.channel,
                            channelName = channelName,
                            channelNames = channelNames,
                            occupiedChannels = occupiedChannels,
                            availableChannels = availableChannels,
                            enabled = !ptt.phone.busy && !ptt.isTransmitting && !ptt.isRequestingFloor && !ptt.isRecordingDirect,
                            onChannelChange = { onAction(MainAction.SetChannel(it)) },
                        )
                        rxPanel?.invoke()
                    }
                    if(ptt.phoneMode && phoneControl!=null)phoneControl(Modifier.weight(1f).fillMaxHeight()) else TalkControl(
                        status = status,
                        enabled = canPress,
                        diameter = (availableWidth * 0.40f).coerceIn(100.dp, 340.dp),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        fitAvailableHeight = true,
                        micPermissionGranted = state.micPermissionGranted,
                        isTransmitting = ptt.isTransmitting || ptt.isRequestingFloor || ptt.isRecordingDirect,
                        toggleMode = pttToggle,
                        onAction = onAction,
                        dnd = dnd,
                        dndChangeEnabled = dndChangeEnabled,
                        onToggleDnd = onToggleDnd,
                        onTogglePttMode = onTogglePttMode,
                        meterSample = meterSample,
                        historyPlaying = historyPlaying,
                        onCall = onCall,
                        callEnabled = callEnabled,
                        callResult = callResult,
                        onReplay = onReplay,
                        replayEnabled = replayEnabled,
                        replayPlaying = replayPlaying,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = READOUT_MAX_WIDTH)
                        .align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Measure the readout first; reserve the bottom controls and let the disc
                    // take only the remaining height. Scroll the readout on small windows.
                    val reserve = if (state.micPermissionGranted) 230.dp else 300.dp
                    val readoutMax = (availableHeight - reserve).coerceAtLeast(availableHeight * 0.28f)
                    Column(Modifier.fillMaxWidth().heightIn(max = readoutMax).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Header(status, ptt, endpoint, onAction)
                        radioNotice?.let { notice -> Text(stringResource(if(notice.call) Res.string.radio_call_from else Res.string.radio_message_from,notice.sender),color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.titleMedium) }
                        if(ptt.automaticDnd)Text(stringResource(Res.string.audio_call_dnd_active),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(6.dp))
                        AudioOut(
                            output = audioOutput,
                            volume = playbackVolume,
                            deviceVolume=deviceVolume,
                            autoDeviceVolume=autoDeviceVolume,
                            automaticVolumeAvailable=automaticVolumeAvailable,
                            canRoute = canRouteAudioOutput,
                            onAction = onAction,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
    
                        channelAccess?.invoke()
                        if (voxEnabled) voxGate?.invoke()
                        tenantSelector?.invoke()
                            directSelector?.invoke()
                        if (ptt.directTarget == null && !ptt.phoneMode) ChannelSelector(
                            channel = ptt.channel,
                            channelName = channelName,
                            channelNames = channelNames,
                            occupiedChannels = occupiedChannels,
                            availableChannels = availableChannels,
                            // Switching channels mid-transmission would strand the floor.
                            enabled = !ptt.phone.busy && !ptt.isTransmitting && !ptt.isRequestingFloor && !ptt.isRecordingDirect,
                            onChannelChange = { onAction(MainAction.SetChannel(it)) },
                        )
                        rxPanel?.invoke()
    
                    }
                    if(ptt.phoneMode && phoneControl!=null)phoneControl(Modifier.weight(1f).fillMaxWidth()) else TalkControl(
                        status = status,
                        enabled = canPress,
                        diameter = (availableWidth * 0.86f).coerceIn(100.dp, 340.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 6.dp),
                        fitAvailableHeight = true,
                        micPermissionGranted = state.micPermissionGranted,
                        isTransmitting = ptt.isTransmitting || ptt.isRequestingFloor || ptt.isRecordingDirect,
                        toggleMode = pttToggle,
                        onAction = onAction,
                        dnd = dnd,
                        dndChangeEnabled = dndChangeEnabled,
                        onToggleDnd = onToggleDnd,
                        onTogglePttMode = onTogglePttMode,
                        meterSample = meterSample,
                        historyPlaying = historyPlaying,
                        onCall = onCall,
                        callEnabled = callEnabled,
                        callResult = callResult,
                        onReplay = onReplay,
                        replayEnabled = replayEnabled,
                        replayPlaying = replayPlaying,
                    )
                }
            }
        }
    }
}

}

/** The readout: what the channel is doing, and anything that has gone wrong. */
@Composable
private fun Header(
    status: PttUiStatus,
    ptt: PttState,
    endpoint: String,
    onAction: (MainAction) -> Unit,
    modifier: Modifier = Modifier,
    childMode: Boolean = false,
) {
    // Capped, not stretched: on a tablet a full-width status card is a metre of empty surface
    // with two words in the corner.
    Column(modifier = modifier.widthIn(max = READOUT_MAX_WIDTH)) {
    ErrorBanner(
        message = ptt.lastError,
        onDismiss = { onAction(MainAction.DismissError) },
        modifier = Modifier.padding(bottom = 12.dp),
    )

    StatusCard(
        status = status,
        peers = ptt.peers,
        holderName = ptt.directSenderName ?: ptt.floorHolderName,
        endpoint = endpoint,
        onConnect = { onAction(MainAction.InitConnection) },
        onDisconnect = { onAction(MainAction.Disconnect) },
        showConnectionControl = !childMode,
        listeners = if (ptt.isConnected) ptt.listeners else emptyList(),
        codecLabel = if (!childMode && ptt.isConnected) (ptt.activeEncoding ?: ptt.nextEncoding)?.let { if (it == "opus") "OPUS" else if (it == "pcm16le") "PCM" else null } else null,
    )
    }
}

/**
 * The audio-out pill, with the three actions it can raise already bound.
 *
 * A local wrapper rather than three lambdas repeated in each orientation branch — the landscape
 * and portrait layouts place the same control in two different columns, and the two copies
 * drifting apart is exactly the class of bug `ui/PttUiStatus` exists to prevent elsewhere.
 */
@Composable
private fun AudioOut(
    output: AudioOutput,
    volume: Float,
    canRoute: Boolean,
    onAction: (MainAction) -> Unit,
    modifier: Modifier = Modifier,
    deviceVolume:Float?=null,
    autoDeviceVolume:Boolean=false,
    automaticVolumeAvailable:Boolean=false,
) {
    AudioOutputControl(
        output = output,
        volume = volume,
        canRoute = canRoute,
        onOutputChange = { onAction(MainAction.SetAudioOutput(it)) },
        onVolumeChange = { onAction(MainAction.SetPlaybackVolume(it)) },
        onVolumeCommit = { onAction(MainAction.SavePlaybackVolume(it)) },
        deviceVolume=deviceVolume,
        autoDeviceVolume=autoDeviceVolume,
        automaticVolumeAvailable=automaticVolumeAvailable,
        modifier = modifier,
    )
}

/** The button, plus the one line that says why it will not do anything. */
@Composable
private fun TalkControl(
    status: PttUiStatus,
    enabled: Boolean,
    diameter: Dp,
    micPermissionGranted: Boolean,
    isTransmitting: Boolean,
    onAction: (MainAction) -> Unit,
    toggleMode: Boolean = false,
    childMode: Boolean = false,
    dnd: Boolean = false,
    dndChangeEnabled: Boolean = true,
    onToggleDnd: (() -> Unit)? = null,
    onTogglePttMode: (() -> Unit)? = null,
    meterSample: RadioAudioSample? = null,
    historyPlaying: Boolean = false,
    modifier: Modifier = Modifier,
    fitAvailableHeight: Boolean = false,
    onCall: (() -> Unit)? = null,
    callEnabled: Boolean = false,
    callResult: Int? = null,
    onReplay: (() -> Unit)? = null,
    replayEnabled: Boolean = false,
    replayPlaying: Boolean = false,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val showModes = !childMode && (onTogglePttMode != null || onToggleDnd != null)
        val disc: @Composable (Dp) -> Unit = { actualDiameter ->
        PTTButton(
            status = status,
            enabled = enabled,
            diameter = actualDiameter,
            onPressStart = { onAction(MainAction.Speak) },
            onPressStop = { onAction(MainAction.StopSpeak) },
            onToggle = { onAction(if (isTransmitting) MainAction.StopSpeak else MainAction.Speak) },
            toggleMode = toggleMode,
        )
        }
        val quickButtons = onCall != null || onReplay != null
        val bell: @Composable (Modifier) -> Unit = { position ->
            onCall?.let { click ->
                RadioModeButton(position, false, callEnabled && !isTransmitting,
                    Res.drawable.ic_call_bell, stringResource(Res.string.radio_call), click)
            }
        }
        val replay: @Composable (Modifier) -> Unit = { position ->
            onReplay?.let { click ->
                RadioModeButton(position, replayPlaying, replayEnabled || replayPlaying,
                    Res.drawable.ic_radio_replay, stringResource(if(replayPlaying) Res.string.radio_replay_stop else Res.string.radio_replay_last), click)
            }
        }
        if (fitAvailableHeight) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if(quickButtons) {
                    // Reserve real touch-target clearance, even when the desktop window is narrow.
                    val dx=(maxWidth.value/2-24).coerceAtLeast(0f)
                    val dy=(maxHeight.value/2-24).coerceAtLeast(0f)
                    val safe=(2*kotlin.math.sqrt(dx*dx+dy*dy)-64).coerceAtLeast(0f).dp
                    val fitted=minOf(diameter,maxWidth,maxHeight,safe)
                    if(fitted>=100.dp) {
                        if(fitted>0.dp)disc(fitted)
                        bell(Modifier.align(Alignment.TopStart))
                        replay(Modifier.align(Alignment.TopEnd))
                    } else {
                        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { bell(Modifier);replay(Modifier) }
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                                val compact=minOf(diameter,maxWidth,maxHeight)
                                if(compact>0.dp)disc(compact)
                            }
                        }
                    }
                } else {
                    val fitted = minOf(diameter, maxWidth, maxHeight)
                    if (fitted > 0.dp) disc(fitted)
                }
            }
        } else {
            if(quickButtons)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){bell(Modifier);replay(Modifier)}
            disc(diameter)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.width(diameter + if (showModes) 64.dp else 0.dp).height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (showModes) onTogglePttMode?.let { click ->
                RadioModeButton(Modifier, toggleMode, !isTransmitting,
                    if (toggleMode) Res.drawable.ic_ptt_mode_on else Res.drawable.ic_ptt_mode,
                    stringResource(if (toggleMode) Res.string.quick_ptt_toggle else Res.string.quick_ptt_hold), click)
            }
            AudioLevelMeter(meterSample, status, historyPlaying, Modifier.weight(1f).padding(horizontal = 8.dp))
            if (showModes) onToggleDnd?.let { click ->
                RadioModeButton(Modifier, dnd, !isTransmitting && dndChangeEnabled,
                    Res.drawable.ic_dnd, stringResource(if (dnd) Res.string.quick_dnd_on else Res.string.quick_dnd_off), click)
            }
        }
        Spacer(Modifier.height(6.dp))
        if (callResult != null) {
            Text(stringResource(when {
                callResult > 0 -> Res.string.radio_call_sent
                callResult == 0 -> Res.string.radio_call_offline
                else -> Res.string.radio_call_unavailable
            }), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2)
        }

        // Say why the control is unusable rather than hiding the interface, which is what the
        // original build did whenever the socket was down.
        Text(
            text = stringResource(
                when {
                    !micPermissionGranted -> Res.string.permission_mic_required
                    status == PttUiStatus.OFFLINE -> Res.string.ptt_offline
                    status == PttUiStatus.CONNECTING -> Res.string.status_connecting
                    status == PttUiStatus.RECEIVING -> Res.string.ptt_blocked
                    status == PttUiStatus.REQUESTING -> Res.string.ptt_requesting
                    (status == PttUiStatus.DIRECT_READY || status == PttUiStatus.GROUP_OFFLINE_READY) && toggleMode -> Res.string.ptt_tap_to_talk
                    (status == PttUiStatus.DIRECT_READY || status == PttUiStatus.GROUP_OFFLINE_READY) -> Res.string.direct_hold
                    status == PttUiStatus.DIRECT_RECORDING && toggleMode -> Res.string.ptt_tap_to_stop
                    status == PttUiStatus.DIRECT_RECORDING -> Res.string.direct_release
                    status == PttUiStatus.TRANSMITTING && toggleMode -> Res.string.ptt_tap_to_stop
                    status == PttUiStatus.TRANSMITTING -> Res.string.ptt_release_to_stop
                    toggleMode -> Res.string.ptt_tap_to_talk
                    else -> Res.string.ptt_hold_to_talk
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (childMode) Color(0xFF343A40) else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            minLines = 1,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        // The dead-button case that actually has a fix: offer the fix.
        if (!micPermissionGranted) {
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = { onAction(MainAction.InitConnection) },
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(stringResource(Res.string.permission_grant))
            }
        }
    }
}

@Composable
private fun AudioLevelMeter(sample: RadioAudioSample?, status: PttUiStatus, historyPlaying: Boolean, modifier: Modifier = Modifier) {
    var fresh by remember(sample) { mutableStateOf(sample?.fresh() == true) }
    LaunchedEffect(sample) {
        delay(250)
        fresh = false
    }
    val tx = status == PttUiStatus.TRANSMITTING || status == PttUiStatus.DIRECT_RECORDING
    val active = tx || historyPlaying || fresh
    val level = if (fresh && active) sample?.level ?: 0f else 0f
    val color = Color(when {
        tx -> PttUiStatus.TRANSMITTING.argb
        historyPlaying -> 0xFF9333EAL
        else -> PttUiStatus.RECEIVING.argb
    })
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.15f)
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            val count = 16
            val step = size.width / count
            for (i in 0 until count) {
                val h = size.height * (0.25f + 0.75f * (i + 1) / count)
                drawRoundRect(
                    color = if (level * count >= i + 1) color else neutral,
                    topLeft = androidx.compose.ui.geometry.Offset(i * step, (size.height - h) / 2),
                    size = androidx.compose.ui.geometry.Size(step * 0.65f, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(step * 0.25f),
                )
            }
        }
        Text(if (tx) "TX" else if (historyPlaying) stringResource(Res.string.audio_meter_playback) else if (active) "RX" else "–",
            style = MaterialTheme.typography.labelSmall,
            color = if (active) color else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RadioModeButton(modifier: Modifier, active: Boolean, enabled: Boolean,
    glyph: org.jetbrains.compose.resources.DrawableResource, description: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Amber must stay unmistakable in both light and dark themes, even when a busy radio
    // temporarily prevents changes. Inactive buttons use the neutral surface and outline.
    val fill = if (active) Color(0xFFFFC107) else colors.surfaceVariant
    val ink = if (active) Color(0xFF302100) else colors.onSurfaceVariant
    IconButton(onClick = onClick, enabled = enabled,
        modifier = modifier.size(48.dp).background(fill, CircleShape)
            .border(1.dp, if (active) Color(0xFFB88400) else colors.outline, CircleShape)) {
        Icon(painterResource(glyph), contentDescription = description,
            tint = ink.copy(alpha = if (enabled || active) 1f else 0.55f))
    }
}

/**
 * Fit the disc to whatever is actually left over. Clamped at both ends: below ~150.dp it stops
 * being a hold target you can hit without looking, above ~320.dp it stops looking deliberate.
 */
private fun discDiameter(widthBudget: Dp, heightBudget: Dp): Dp =
    minOf(widthBudget, heightBudget).coerceIn(150.dp, 340.dp)

/**
 * Neither the readout nor the controls get wider than this. Past it the status card becomes a
 * long empty bar and the channel stepper's two buttons drift apart, which is the layout this
 * redesign replaced.
 */
private val READOUT_MAX_WIDTH = 520.dp

@Preview(name = "Ready", widthDp = 380, heightDp = 800)
@Composable
private fun MainScreenReadyPreview() {
    PTTdroidTheme {
        MainScreen(
            state = MainState(
                ptt = PttState(status = ConnectionStatus.Connected, channel = 4, peers = 3),
                micPermissionGranted = true,
            ),
            endpoint = "10.0.2.2:8000",
            snackbarHostState = remember { SnackbarHostState() },
            onAction = {},
            historyUnread = false,
            onOpenSettings = {},
            onOpenHistory = {},
        )
    }
}

@Preview(name = "On air", widthDp = 380, heightDp = 800)
@Composable
private fun MainScreenOnAirPreview() {
    PTTdroidTheme {
        MainScreen(
            state = MainState(
                ptt = PttState(
                    status = ConnectionStatus.Connected,
                    channel = 4,
                    peers = 3,
                    isTransmitting = true,
                ),
                micPermissionGranted = true,
            ),
            endpoint = "10.0.2.2:8000",
            snackbarHostState = remember { SnackbarHostState() },
            onAction = {},
            historyUnread = true,
            onOpenSettings = {},
            onOpenHistory = {},
        )
    }
}

@Preview(name = "Offline with error", widthDp = 380, heightDp = 800)
@Composable
private fun MainScreenOfflinePreview() {
    PTTdroidTheme {
        MainScreen(
            state = MainState(
                ptt = PttState(lastError = "Connection refused"),
                micPermissionGranted = true,
            ),
            endpoint = AppSettings().let { "${it.serverHost}:${it.serverPort}" },
            snackbarHostState = remember { SnackbarHostState() },
            onAction = {},
            historyUnread = false,
            onOpenSettings = {},
            onOpenHistory = {},
        )
    }
}
