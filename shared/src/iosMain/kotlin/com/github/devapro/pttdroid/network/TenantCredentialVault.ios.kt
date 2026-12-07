package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository

// iOS is not part of this deployment; fail closed until Keychain support is implemented.
internal actual object TenantCredentialVault {
    actual suspend fun read(repository: SettingsRepository): String? = null
    actual suspend fun store(repository: SettingsRepository, value: String): Boolean = false
    actual suspend fun remove(repository: SettingsRepository) = Unit
}
