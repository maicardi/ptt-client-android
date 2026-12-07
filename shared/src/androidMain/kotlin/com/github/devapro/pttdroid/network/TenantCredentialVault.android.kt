package com.github.devapro.pttdroid.network

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal actual object TenantCredentialVault {
    private const val ALIAS = "walkietalkie.tenant.device.v1"
    private val lock = Mutex()
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    actual suspend fun read(repository: SettingsRepository, purpose: String): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            val blob = repository.readTenantCredentialBlob(purpose) ?: return@withLock null
            runCatching {
                val bytes = Base64.decode(blob, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0,12)))
                cipher.updateAAD((if (purpose == "device") ALIAS else "$ALIAS:$purpose").encodeToByteArray())
                cipher.doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()
            }.getOrNull()
        }
    }
    actual suspend fun store(repository: SettingsRepository, value: String, purpose: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val blob = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.updateAAD((if (purpose == "device") ALIAS else "$ALIAS:$purpose").encodeToByteArray())
                require(cipher.iv.size == 12)
                Base64.encodeToString(cipher.iv + cipher.doFinal(value.encodeToByteArray()), Base64.NO_WRAP)
            }.getOrNull() ?: return@withLock false
            repository.writeTenantCredentialBlob(blob, purpose)
            true
        }
    }
    actual suspend fun remove(repository: SettingsRepository, purpose: String) { lock.withLock { repository.writeTenantCredentialBlob(null, purpose) } }
}
