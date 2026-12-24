package com.github.devapro.pttdroid.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

/**
 * Settings backed by DataStore, replacing the old `PrefManager` wrapper over the deprecated
 * `android.preference.PreferenceManager`.
 *
 * Takes the `DataStore<Preferences>` directly rather than an Android `Context`, so this class
 * lives in commonMain: the platform DI modules (`di/SharedDiAndroid.kt`, `di/SharedDiDesktop.kt`)
 * build the actual store — `data/settings/SettingsDataStore.android.kt` and
 * `SettingsDataStore.desktop.kt` — and bind it into the graph before this class is constructed.
 * See those files for the android/desktop file locations, and `docs/architecture.md` for why they
 * have to match what the old `preferencesDataStore(name = "ptt_settings")` delegate produced.
 */
class SettingsRepository(private val dataStore: DataStore<Preferences>) {

    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        val storedHost = prefs[KEY_HOST]
        val storedPort = prefs[KEY_PORT]
        val mode = ServerMode.restore(prefs[KEY_SERVER_MODE], storedHost, storedPort)
        val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
        val active = profile.active?.takeIf { profile.enabled && !mode.isCustom && prefs[KEY_HOST_SERVER] != true }
        AppSettings(
            serverMode = mode,
            customHost = storedHost ?: AppSettings.DEFAULT_HOST,
            customPort = storedPort ?: AppSettings.DEFAULT_PORT,
            channel = active?.channel ?: AppSettings.clampChannel(
                prefs[KEY_CHANNEL] ?: AppSettings.DEFAULT_CHANNEL,
            ),
            displayName = prefs[KEY_NAME] ?: AppSettings.DEFAULT_NAME,
            broadcastStartBipEnabled = prefs[KEY_BROADCAST_START_BIP]
                ?: AppSettings.DEFAULT_BROADCAST_START_BIP_ENABLED,
            floatingButtonEnabled = prefs[KEY_FLOATING] ?: false,
            hardwareButtonsEnabled = prefs[KEY_HARDWARE_BUTTONS] ?: false,
            themeMode = ThemeMode.fromStorage(prefs[KEY_THEME]),
            languageMode = LanguageMode.fromStorage(prefs[KEY_LANGUAGE]),
            hostServerEnabled = prefs[KEY_HOST_SERVER] ?: false,
            useTls = if (active != null) true else prefs[KEY_USE_TLS] ?: AppSettings.DEFAULT_TLS,
            certificateSha256 = prefs[KEY_CERT_SHA256].orEmpty(),
            accessToken = prefs[KEY_ACCESS_TOKEN].orEmpty(),
            audioOutput = AudioOutput.fromStorage(prefs[KEY_AUDIO_OUTPUT]),
            playbackVolume = AppSettings.clampVolume(
                prefs[KEY_RX_DEVICE_TARGET] ?: if(prefs[KEY_AUTO_VOLUME] ?: com.github.devapro.pttdroid.domain.canUseHardwareButtons) (prefs[KEY_PLAYBACK_VOLUME] ?: 0.6f).coerceAtMost(0.6f) else prefs[KEY_PLAYBACK_VOLUME] ?: AppSettings.DEFAULT_PLAYBACK_VOLUME,
            ),
            autoDeviceVolume = prefs[KEY_AUTO_VOLUME] ?: com.github.devapro.pttdroid.domain.canUseHardwareButtons,
            pauseOtherMedia = prefs[KEY_PAUSE_MEDIA] ?: com.github.devapro.pttdroid.domain.canUseHardwareButtons,
            resumeOtherMedia = prefs[KEY_RESUME_MEDIA] ?: false,
            audioReleaseSeconds = (prefs[KEY_AUDIO_RELEASE] ?: 5).coerceIn(0,30),
            autoCallDnd = prefs[KEY_CALL_DND] ?: com.github.devapro.pttdroid.domain.canUseHardwareButtons,
            familyPinVerifier = prefs[KEY_FAMILY_PIN].orEmpty(),
            childMode = prefs[KEY_CHILD_MODE] ?: false,
            microphoneSource=MicrophoneSource.fromStorage(prefs[KEY_MIC_SOURCE]),
            txGainDb=(prefs[KEY_TX_GAIN] ?: 0).coerceIn(-12,24),
            txAgcEnabled=prefs[KEY_TX_AGC] ?: false,
            rxAgcEnabled = prefs[KEY_RX_AGC] ?: true,
            rxMaxGainDb = (prefs[KEY_RX_GAIN] ?: 24).coerceIn(6, 30),
            rxNoiseGate = prefs[KEY_RX_GATE] ?: true,
            voxEnabled = prefs[KEY_VOX] ?: false,
            voxSensitivity = (prefs[KEY_VOX_SENSITIVITY] ?: 65).coerceIn(0, 100),
            voxHangMs = (prefs[KEY_VOX_HANG] ?: 1000).coerceIn(200, 3000),
            voxBackground = prefs[KEY_VOX_BACKGROUND] ?: false,
            antiFeedback = prefs[KEY_ANTI_FEEDBACK] ?: false,
            echoCancellation = prefs[KEY_AEC] ?: true,
            speechGate = prefs[KEY_SPEECH_GATE] ?: true,
            feedbackHoldMs = (prefs[KEY_FEEDBACK_HOLD] ?: 2000).coerceIn(500, 5000),
            multiRxEnabled = if (active != null) profile.rx.isNotEmpty() else prefs[KEY_MULTI_RX_ENABLED] ?: false,
            tenantId = active?.tenantId,
            tenantRx = if (active != null) profile.rx else emptySet(),
            pttToggle = prefs[KEY_PTT_TOGGLE] ?: false,
            radioAlerts = com.github.devapro.pttdroid.domain.RadioAlertSettings(
                prefs[KEY_ALERT_VIB] ?: true, prefs[KEY_ALERT_DND_VIB] ?: true, (prefs[KEY_ALERT_PATTERN] ?: 2).coerceIn(0,4),
                (prefs[KEY_ALERT_TONE] ?: 0).coerceIn(0,5), (prefs[KEY_ALERT_VOLUME] ?: 70).coerceIn(0,100), prefs[KEY_ALERT_DND_TONE] ?: false, prefs[KEY_ALERT_VISUAL] ?: true, prefs[KEY_ALERT_FOREGROUND_MUTE] ?: true),
            doNotDisturb = prefs[KEY_CHILD_MODE] != true && prefs[KEY_DND] == true,
            replayDirectAlreadyListened = prefs[KEY_REPLAY_DIRECT_LISTENED] ?: true,
            offlineGroupRecordingEnabled = prefs[KEY_OFFLINE_GROUP] ?: true,
            historyRecordLimit = (prefs[KEY_HISTORY_LIMIT] ?: 500).coerceIn(50,2000),
            ignoreSameName = prefs[KEY_IGNORE_SAME_NAME] ?: false,
            screenTimeoutMinutes = (prefs[KEY_SCREEN_TIMEOUT] ?: 0).takeIf { it in listOf(-1, 0, 1, 3, 5, 10) } ?: 0,
            screenDimEnabled = prefs[KEY_SCREEN_DIM] ?: true,
            screenDimPercent = (prefs[KEY_SCREEN_DIM_PERCENT] ?: 15).coerceIn(5, 50),
            rxChannels = prefs[KEY_RX_CHANNELS].orEmpty().split(',').mapNotNull { it.toIntOrNull() }.filter { it in AppSettings.CHANNEL_RANGE }.toSet(),
            floatingButtonX = prefs[KEY_FLOATING_X] ?: 0,
            floatingButtonY = prefs[KEY_FLOATING_Y] ?: 300,
        )
    }

    /**
     * Writes every user-editable field in one transaction.
     *
     * Field-at-a-time writes meant the settings screen committed six times, emitting six
     * `AppSettings` values; a reconnect racing that could read a new host with the old port.
     * The floating-button position is deliberately not written here — the overlay owns it and
     * updates it as the user drags. [AppSettings.audioOutput]/[AppSettings.playbackVolume] are
     * left out for the same reason: the main screen owns them, changes them mid-conversation,
     * and has its own single-field setters below. This form has no control for either, so
     * writing them here could only ever write back a stale copy.
     */
    suspend fun save(settings: AppSettings) = edit { prefs ->
        val alerts=settings.radioAlerts
        prefs[KEY_ALERT_FOREGROUND_MUTE]=alerts.muteVibrationInForeground; prefs[KEY_ALERT_VIB]=alerts.vibration; prefs[KEY_ALERT_DND_VIB]=alerts.vibrationInDnd; prefs[KEY_ALERT_PATTERN]=alerts.pattern
        prefs[KEY_ALERT_TONE]=alerts.tone; prefs[KEY_ALERT_VOLUME]=alerts.toneVolume; prefs[KEY_ALERT_DND_TONE]=alerts.toneInDnd; prefs[KEY_ALERT_VISUAL]=alerts.visual
        prefs[KEY_SERVER_MODE] = settings.serverMode.name
        // The custom address is written in both modes: it is what Custom comes back to.
        prefs[KEY_HOST] = settings.customHost.trim()
        prefs[KEY_PORT] = settings.customPort.coerceIn(AppSettings.PORT_RANGE)
        val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
        if (!profile.enabled || settings.serverMode.isCustom || settings.hostServerEnabled) prefs[KEY_CHANNEL] = AppSettings.clampChannel(settings.channel)
        prefs[KEY_NAME] = settings.displayName.trim().take(AppSettings.MAX_NAME_LENGTH)
            .ifEmpty { AppSettings.DEFAULT_NAME }
        prefs[KEY_BROADCAST_START_BIP] = settings.broadcastStartBipEnabled
        prefs[KEY_FLOATING] = settings.floatingButtonEnabled
        prefs[KEY_HARDWARE_BUTTONS] = settings.hardwareButtonsEnabled
        prefs[KEY_HOST_SERVER] = settings.hostServerEnabled
        prefs[KEY_THEME] = settings.themeMode.name
        prefs[KEY_LANGUAGE] = settings.languageMode.name
        prefs[KEY_USE_TLS] = settings.useTls
        // Stored normalized, so what is compared at handshake time never depends on how the
        // fingerprint happened to be pasted.
        prefs[KEY_CERT_SHA256] = CertificatePin.normalize(settings.certificateSha256)
        prefs[KEY_ACCESS_TOKEN] = settings.accessToken.trim().take(AppSettings.MAX_TOKEN_LENGTH)
        if(prefs[KEY_CHILD_MODE]!=true) {
            prefs[KEY_MIC_SOURCE]=settings.microphoneSource.name
            prefs[KEY_TX_GAIN]=settings.txGainDb.coerceIn(-12,24)
            prefs[KEY_TX_AGC]=settings.txAgcEnabled
        }
        prefs[KEY_AUTO_VOLUME] = settings.autoDeviceVolume
        prefs[KEY_PAUSE_MEDIA] = settings.pauseOtherMedia
        prefs[KEY_RESUME_MEDIA] = settings.resumeOtherMedia
        prefs[KEY_AUDIO_RELEASE] = settings.audioReleaseSeconds.coerceIn(0,30)
        prefs[KEY_CALL_DND] = settings.autoCallDnd
        prefs[KEY_RX_AGC] = settings.rxAgcEnabled
        prefs[KEY_RX_GAIN] = settings.rxMaxGainDb.coerceIn(6, 30)
        prefs[KEY_RX_GATE] = settings.rxNoiseGate
        prefs[KEY_VOX] = settings.voxEnabled
        prefs[KEY_VOX_SENSITIVITY] = settings.voxSensitivity.coerceIn(0, 100)
        prefs[KEY_VOX_HANG] = settings.voxHangMs.coerceIn(200, 3000)
        prefs[KEY_VOX_BACKGROUND] = settings.voxBackground
        prefs[KEY_ANTI_FEEDBACK] = settings.antiFeedback
        if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_PTT_TOGGLE] = settings.pttToggle
        if (prefs[KEY_CHILD_MODE] != true) {
            prefs[KEY_REPLAY_DIRECT_LISTENED] = settings.replayDirectAlreadyListened
            prefs[KEY_OFFLINE_GROUP] = settings.offlineGroupRecordingEnabled
            prefs[KEY_HISTORY_LIMIT] = settings.historyRecordLimit.coerceIn(50,2000)
            prefs[KEY_IGNORE_SAME_NAME] = settings.ignoreSameName
            prefs[KEY_SCREEN_TIMEOUT] = settings.screenTimeoutMinutes.takeIf { it in listOf(-1, 0, 1, 3, 5, 10) } ?: 0
            prefs[KEY_SCREEN_DIM] = settings.screenDimEnabled
            prefs[KEY_SCREEN_DIM_PERCENT] = settings.screenDimPercent.coerceIn(5, 50)
        }
        prefs[KEY_AEC] = settings.echoCancellation
        prefs[KEY_SPEECH_GATE] = settings.speechGate
        prefs[KEY_FEEDBACK_HOLD] = settings.feedbackHoldMs.coerceIn(500, 5000)
    }

    /** Set up the family profile in a single transaction. */
    suspend fun completeFamilySetup(name: String, pin: String, child: Boolean) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.length <= AppSettings.MAX_NAME_LENGTH)
        val verifier = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FamilyPin.create(pin) }
        edit { prefs ->
            prefs[KEY_NAME] = cleanName
            prefs[KEY_FAMILY_PIN] = verifier
            prefs[KEY_CHILD_MODE] = child
            prefs[KEY_SERVER_MODE] = ServerMode.DEFAULT.name
            prefs[KEY_USE_TLS] = true
            prefs[KEY_CHANNEL] = AppSettings.DEFAULT_CHANNEL
            prefs[KEY_AUDIO_OUTPUT] = AudioOutput.SPEAKER.name
            prefs[KEY_PLAYBACK_VOLUME] = 1f
            prefs[KEY_HOST_SERVER] = false
            prefs[KEY_FLOATING] = false
            prefs[KEY_HARDWARE_BUTTONS] = false
            prefs[KEY_CERT_SHA256] = ""
            prefs[KEY_ACCESS_TOKEN] = ""
        }
    }

    /** Initial parental PIN is independent of device and server administration. */
    suspend fun configureChildMode(pin: String): Boolean {
        val verifier = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FamilyPin.create(pin) }
        var accepted = false
        edit { prefs ->
            if (prefs[KEY_CHILD_MODE] != true && prefs[KEY_FAMILY_PIN].isNullOrEmpty()) {
                prefs[KEY_FAMILY_PIN] = verifier
                prefs[KEY_CHILD_MODE] = true
                prefs[KEY_AUDIO_OUTPUT] = AudioOutput.SPEAKER.name
                prefs[KEY_PLAYBACK_VOLUME] = 1f
                accepted = true
            }
        }
        return accepted
    }

    suspend fun enableChildMode() = edit { prefs ->
        if (!prefs[KEY_FAMILY_PIN].isNullOrEmpty()) {
            prefs[KEY_CHILD_MODE] = true
            prefs[KEY_AUDIO_OUTPUT] = AudioOutput.SPEAKER.name
            prefs[KEY_PLAYBACK_VOLUME] = 1f
        }
    }

    suspend fun unlockChildMode(pin: String): Boolean {
        val verifier = settings.first().familyPinVerifier
        if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FamilyPin.verify(pin, verifier) }) return false
        edit { prefs -> prefs[KEY_CHILD_MODE] = false }
        return true
    }

    // VOX on/off is intentionally available to children as well.
    suspend fun setVoxSensitivity(value: Int) = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_VOX_SENSITIVITY] = value.coerceIn(0, 100)
    }

    suspend fun setPttToggle(enabled: Boolean) = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_PTT_TOGGLE] = enabled
    }

    suspend fun setDoNotDisturb(enabled: Boolean) = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_DND] = enabled
    }

    val lastReleaseNotes: Flow<String> = dataStore.data.map { it[KEY_RELEASE_NOTES].orEmpty() }
    suspend fun markReleaseNotes(version: String) = edit { it[KEY_RELEASE_NOTES] = version }

    suspend fun setVoxEnabled(enabled: Boolean) = edit { prefs ->
        prefs[KEY_VOX] = enabled
    }

    // Only an encrypted blob (Android) or a Secret Service marker (desktop) may live here.
    suspend fun readTenantCredentialBlob(purpose: String = "device"): String? = dataStore.data.first()[tenantSecretKey(purpose)]
    private fun tenantSecretKey(purpose: String): Preferences.Key<String> {
        require(purpose == "device" || purpose == "probe" || purpose == "super-admin-v1" || purpose.matches(Regex("pin_(family|[0-9a-f-]{36})_([1-9]|1[0-9]|20)")))
        return stringPreferencesKey(if (purpose == "device") "tenant_credential_blob" else "tenant_secret_$purpose")
    }
    suspend fun writeTenantCredentialBlob(value: String?, purpose: String = "device") = edit { prefs ->
        val key = tenantSecretKey(purpose)
        if (value == null) prefs.remove(key) else prefs[key] = value
    }

    // Non-secret tenant selection. Do not overwrite or delete the legacy configuration during staging.
    val tenantProfile: Flow<com.github.devapro.pttdroid.network.TenantProfile> = dataStore.data.map { prefs ->
        com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
    }
    suspend fun activateTenantMode(channel: com.github.devapro.pttdroid.network.TenantChannel, name: String? = null): Boolean {
        var accepted = false
        edit { prefs -> if (prefs[KEY_CHILD_MODE] != true) {
            val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
            prefs[KEY_TENANT_PROFILE] = profile.activate(channel).encode()
            if (name != null) prefs[KEY_NAME] = name.trim().take(AppSettings.MAX_NAME_LENGTH).ifEmpty { AppSettings.DEFAULT_NAME }
            prefs[KEY_SERVER_MODE] = ServerMode.DEFAULT.name
            prefs[KEY_USE_TLS] = true
            prefs[KEY_HOST_SERVER] = false
            accepted = true
        } }
        return accepted
    }
    suspend fun selectTenantChannel(channel: com.github.devapro.pttdroid.network.TenantChannel): Boolean {
        var accepted = false
        edit { prefs -> if (prefs[KEY_CHILD_MODE] != true) {
            val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
            prefs[KEY_TENANT_PROFILE] = profile.select(channel).encode()
            accepted = true
        } }
        return accepted
    }
    suspend fun setTenantRx(channels: Set<com.github.devapro.pttdroid.network.TenantChannel>): Boolean {
        var accepted = false
        edit { prefs -> if (prefs[KEY_CHILD_MODE] != true) {
            val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
            prefs[KEY_TENANT_PROFILE] = profile.copy(rx = channels).encode()
            accepted = true
        } }
        return accepted
    }
    suspend fun stageLegacyTenantSelection(): Boolean {
        var accepted = false
        edit { prefs ->
            if (prefs[KEY_TENANT_PROFILE] == null) {
                val current = prefs[KEY_CHANNEL] ?: AppSettings.DEFAULT_CHANNEL
                val rx = prefs[KEY_RX_CHANNELS].orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet()
                val plan = com.github.devapro.pttdroid.network.LegacyTenantMigration.plan(current, rx)
                if (plan.unmapped.isEmpty()) {
                    prefs[KEY_TENANT_PROFILE] = plan.profile.encode()
                    accepted = true
                }
            }
        }
        return accepted
    }

    suspend fun readChannelCatalog(): String? = dataStore.data.first()[stringPreferencesKey("channel_catalog_cache")]
    suspend fun writeChannelCatalog(json: String) = edit { prefs -> prefs[stringPreferencesKey("channel_catalog_cache")] = json }

    // Only opaque ciphertext or a keyring marker may be stored here, never a clear PIN.
    suspend fun readChannelPinBlob(channel: Int): String? = dataStore.data.first()[stringPreferencesKey("channel_pin_blob_$channel")]
    suspend fun writeChannelPinBlob(channel: Int, value: String?) = edit { prefs ->
        val key = stringPreferencesKey("channel_pin_blob_$channel")
        if (value == null) prefs.remove(key) else prefs[key] = value
    }

    /** Enable only after a live server-side verification; never persist the administrative PIN. */
    suspend fun enableMultiRx(directory: com.github.devapro.pttdroid.network.ChannelDirectoryClient, pin: String) {
        val current = settings.first()
        require(!current.childMode && directory.supported(current))
        require(pin.length == 6 && pin.all { it in '0'..'9' })
        directory.login(current, pin)
        edit { prefs -> if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_MULTI_RX_ENABLED] = true }
    }

    suspend fun disableMultiRx() = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true) prefs[KEY_MULTI_RX_ENABLED] = false
    }

    suspend fun setRxChannels(channels: Set<Int>) = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true && prefs[KEY_MULTI_RX_ENABLED] == true) {
            prefs[KEY_RX_CHANNELS] = channels.filter { it in AppSettings.CHANNEL_RANGE }.sorted().joinToString(",")
        }
    }

    suspend fun setChannel(channel: Int) = edit { prefs ->
        if (prefs[KEY_CHILD_MODE] != true) {
            val profile = com.github.devapro.pttdroid.network.TenantProfile.decode(prefs[KEY_TENANT_PROFILE])
            val mode = ServerMode.restore(prefs[KEY_SERVER_MODE], prefs[KEY_HOST], prefs[KEY_PORT])
            val active = profile.active?.takeIf { profile.enabled && !mode.isCustom && prefs[KEY_HOST_SERVER] != true }
            if (active != null) prefs[KEY_TENANT_PROFILE] = profile.select(active.copy(channel = channel.coerceIn(1,20))).encode()
            else prefs[KEY_CHANNEL] = AppSettings.clampChannel(channel)
        }
    }

    suspend fun setDisplayName(name: String) = edit { prefs ->
        prefs[KEY_NAME] = name.trim().take(AppSettings.MAX_NAME_LENGTH)
            .ifEmpty { AppSettings.DEFAULT_NAME }
    }

    suspend fun setFloatingButtonEnabled(enabled: Boolean) = edit { prefs ->
        prefs[KEY_FLOATING] = enabled
    }

    suspend fun setHostServerEnabled(enabled: Boolean) = edit { prefs ->
        prefs[KEY_HOST_SERVER] = enabled
    }

    suspend fun setAudioOutput(output: AudioOutput) = edit { prefs ->
        prefs[KEY_AUDIO_OUTPUT] = output.name
    }

    /**
     * Written once when the slider is let go, not on every value it passes through — a drag
     * across the whole track would otherwise be a hundred DataStore transactions, each of them
     * a full re-serialisation of the preferences file.
     */
    suspend fun setPlaybackVolume(volume: Float) = edit { prefs ->
        prefs[KEY_RX_DEVICE_TARGET] = AppSettings.clampVolume(volume)
        prefs[KEY_PLAYBACK_VOLUME] = AppSettings.clampVolume(volume)
    }

    suspend fun setFloatingButtonPosition(x: Int, y: Int) = edit { prefs ->
        prefs[KEY_FLOATING_X] = x
        prefs[KEY_FLOATING_Y] = y
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        dataStore.edit(block)
    }

    private companion object {
        val KEY_ALERT_FOREGROUND_MUTE=booleanPreferencesKey("radio_alert_foreground_mute")
        val KEY_ALERT_VIB=booleanPreferencesKey("radio_alert_vibration")
        val KEY_ALERT_DND_VIB=booleanPreferencesKey("radio_alert_vibration_dnd")
        val KEY_ALERT_PATTERN=intPreferencesKey("radio_alert_pattern")
        val KEY_ALERT_TONE=intPreferencesKey("radio_alert_tone")
        val KEY_ALERT_VOLUME=intPreferencesKey("radio_alert_volume")
        val KEY_ALERT_DND_TONE=booleanPreferencesKey("radio_alert_tone_dnd")
        val KEY_ALERT_VISUAL=booleanPreferencesKey("radio_alert_visual")
        val KEY_TENANT_PROFILE = stringPreferencesKey("tenant_profile_v1")
        val KEY_ANTI_FEEDBACK = booleanPreferencesKey("anti_feedback")
        val KEY_AEC = booleanPreferencesKey("echo_cancellation")
        val KEY_SPEECH_GATE = booleanPreferencesKey("speech_gate")
        val KEY_FEEDBACK_HOLD = intPreferencesKey("feedback_hold_ms")
        val KEY_MULTI_RX_ENABLED = booleanPreferencesKey("multi_rx_enabled")
        val KEY_PTT_TOGGLE = booleanPreferencesKey("ptt_toggle")
        val KEY_DND = booleanPreferencesKey("do_not_disturb")
        val KEY_REPLAY_DIRECT_LISTENED = booleanPreferencesKey("replay_direct_listened")
        val KEY_OFFLINE_GROUP = booleanPreferencesKey("offline_group_recording")
        val KEY_HISTORY_LIMIT = intPreferencesKey("history_record_limit")
        val KEY_RELEASE_NOTES = stringPreferencesKey("last_release_notes")
        val KEY_IGNORE_SAME_NAME = booleanPreferencesKey("ignore_same_name")
        val KEY_SCREEN_TIMEOUT = intPreferencesKey("screen_timeout_minutes")
        val KEY_SCREEN_DIM = booleanPreferencesKey("screen_dim_enabled")
        val KEY_SCREEN_DIM_PERCENT = intPreferencesKey("screen_dim_percent")
        val KEY_RX_CHANNELS = stringPreferencesKey("rx_channels")
        val KEY_MIC_SOURCE=stringPreferencesKey("mic_source")
        val KEY_TX_GAIN=intPreferencesKey("tx_gain_db")
        val KEY_TX_AGC=booleanPreferencesKey("tx_agc_enabled")
        val KEY_AUTO_VOLUME = booleanPreferencesKey("auto_device_volume")
        val KEY_PAUSE_MEDIA = booleanPreferencesKey("pause_other_media")
        val KEY_RESUME_MEDIA = booleanPreferencesKey("resume_other_media")
        val KEY_AUDIO_RELEASE = intPreferencesKey("audio_release_seconds")
        val KEY_CALL_DND = booleanPreferencesKey("auto_call_dnd")
        val KEY_RX_AGC = booleanPreferencesKey("rx_agc_enabled")
        val KEY_RX_GAIN = intPreferencesKey("rx_max_gain_db")
        val KEY_RX_GATE = booleanPreferencesKey("rx_noise_gate")
        val KEY_VOX = booleanPreferencesKey("vox_enabled")
        val KEY_VOX_SENSITIVITY = intPreferencesKey("vox_sensitivity")
        val KEY_VOX_HANG = intPreferencesKey("vox_hang_ms")
        val KEY_VOX_BACKGROUND = booleanPreferencesKey("vox_background")
        val KEY_FAMILY_PIN = stringPreferencesKey("family_pin_verifier")
        val KEY_CHILD_MODE = booleanPreferencesKey("child_mode_enabled")
        val KEY_SERVER_MODE = stringPreferencesKey("server_mode")
        val KEY_HOST = stringPreferencesKey("server_host")
        val KEY_PORT = intPreferencesKey("server_port")
        val KEY_CHANNEL = intPreferencesKey("channel")
        val KEY_NAME = stringPreferencesKey("display_name")
        val KEY_BROADCAST_START_BIP = booleanPreferencesKey("broadcast_start_bip_enabled")
        val KEY_FLOATING = booleanPreferencesKey("floating_button_enabled")
        val KEY_HARDWARE_BUTTONS = booleanPreferencesKey("hardware_buttons_enabled")
        val KEY_THEME = stringPreferencesKey("theme_mode")
        val KEY_LANGUAGE = stringPreferencesKey("language_mode")
        val KEY_HOST_SERVER = booleanPreferencesKey("host_server_enabled")
        val KEY_USE_TLS = booleanPreferencesKey("use_tls")
        val KEY_CERT_SHA256 = stringPreferencesKey("certificate_sha256")
        val KEY_ACCESS_TOKEN = stringPreferencesKey("access_token")
        val KEY_AUDIO_OUTPUT = stringPreferencesKey("audio_output")
        val KEY_RX_DEVICE_TARGET = floatPreferencesKey("rx_device_target")
        val KEY_PLAYBACK_VOLUME = floatPreferencesKey("playback_volume")
        val KEY_FLOATING_X = intPreferencesKey("floating_button_x")
        val KEY_FLOATING_Y = intPreferencesKey("floating_button_y")
    }
}
