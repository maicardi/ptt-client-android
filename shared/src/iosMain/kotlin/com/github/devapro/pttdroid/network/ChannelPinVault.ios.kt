package com.github.devapro.pttdroid.network
import com.github.devapro.pttdroid.data.settings.SettingsRepository
internal actual object ChannelPinVault {
    actual suspend fun read(channel: Int, repository: SettingsRepository): String? = null
    actual suspend fun store(channel: Int, pin: String, repository: SettingsRepository): Boolean = false
    actual suspend fun remove(channel: Int, repository: SettingsRepository) {}
}
