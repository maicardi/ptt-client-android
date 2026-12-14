package com.github.devapro.pttdroid.features.api.settings

import com.github.devapro.pttdroid.data.settings.LanguageMode
import com.github.devapro.pttdroid.data.settings.ServerMode
import com.github.devapro.pttdroid.data.settings.ThemeMode

/**
 * One field of the settings form changing — the Settings slice's edit vocabulary.
 *
 * One action and one reducer for the whole form, rather than one pair per field: the form's
 * validation and merge rules live in [SettingsFormState], not scattered across a dozen reducers
 * that would all do the same `state.copy(form = ...)`. Carried by
 * [SettingsAction.EditSettings][SettingsAction.EditSettings] and applied by
 * [SettingsFormState.apply].
 *
 * Lives here, next to the form it edits, since the per-feature split made Settings the only
 * feature that speaks it.
 */
sealed interface SettingsEdit {
    data class ScreenTimeout(val minutes: Int) : SettingsEdit
    data class ScreenDim(val enabled: Boolean) : SettingsEdit
    data class ScreenDimPercent(val percent: Int) : SettingsEdit
    data class IgnoreSameName(val enabled: Boolean) : SettingsEdit
    data class PttToggle(val enabled: Boolean) : SettingsEdit
    data class OfflineGroup(val enabled:Boolean):SettingsEdit
    data class ReplayDirect(val enabled:Boolean):SettingsEdit
    data class HistoryLimit(val count:Int):SettingsEdit
    data class MicSource(val source:com.github.devapro.pttdroid.data.settings.MicrophoneSource):SettingsEdit
    data class TxGain(val db:Int):SettingsEdit
    data class TxAgc(val enabled:Boolean):SettingsEdit
    data object ResetMic:SettingsEdit
    data class AutoDeviceVolume(val enabled:Boolean):SettingsEdit
    data class PauseOtherMedia(val enabled:Boolean):SettingsEdit
    data class ResumeOtherMedia(val enabled:Boolean):SettingsEdit
    data class AudioReleaseSeconds(val seconds:Int):SettingsEdit
    data class RadioAlerts(val value:com.github.devapro.pttdroid.domain.RadioAlertSettings):SettingsEdit
    data class AutoCallDnd(val enabled:Boolean):SettingsEdit
    data class RxAgc(val enabled: Boolean) : SettingsEdit
    data class RxGain(val db: Int) : SettingsEdit
    data class RxNoiseGate(val enabled: Boolean) : SettingsEdit
    data class Vox(val enabled: Boolean) : SettingsEdit
    data class VoxSensitivity(val value: Int) : SettingsEdit
    data class VoxHang(val ms: Int) : SettingsEdit
    data class VoxBackground(val enabled: Boolean) : SettingsEdit
    data class AntiFeedback(val enabled: Boolean) : SettingsEdit
    data class EchoCancellation(val enabled: Boolean) : SettingsEdit
    data class SpeechGate(val enabled: Boolean) : SettingsEdit
    data class FeedbackHold(val ms: Int) : SettingsEdit
    data class Mode(val value: ServerMode) : SettingsEdit
    data class Address(val value: String) : SettingsEdit
    data class DisplayName(val value: String) : SettingsEdit
    data class Channel(val value: String) : SettingsEdit
    data class BroadcastStartBip(val enabled: Boolean) : SettingsEdit
    data class FloatingButton(val enabled: Boolean) : SettingsEdit
    data class HardwareButtons(val enabled: Boolean) : SettingsEdit
    data class HostServer(val enabled: Boolean) : SettingsEdit
    data class Theme(val value: ThemeMode) : SettingsEdit
    data class Language(val value: LanguageMode) : SettingsEdit
    data class Tls(val enabled: Boolean) : SettingsEdit
    data class Fingerprint(val value: String) : SettingsEdit
    data class AccessToken(val value: String) : SettingsEdit
    data class AccessTokenVisible(val visible: Boolean) : SettingsEdit
}
