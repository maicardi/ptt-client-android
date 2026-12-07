package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository

// iOS is not part of this deployment; fail closed until Keychain support is implemented.
internal actual object TenantCredentialVault {
    actual suspend fun read(repository: SettingsRepository, purpose: String): String? = null
    actual suspend fun store(repository: SettingsRepository, value: String, purpose: String): Boolean = false
    actual suspend fun remove(repository: SettingsRepository, purpose: String) = Unit
}
