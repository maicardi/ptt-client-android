package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual object ChannelPinVault {
    private const val ALIAS = "walkietalkie.family.channel.pin"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    actual suspend fun read(channel: Int, repository: SettingsRepository): String? = withContext(Dispatchers.IO) {
        val blob = repository.readChannelPinBlob(channel) ?: return@withContext null
        runCatching {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0,12)))
            cipher.updateAAD(channel.toString().toByteArray())
            cipher.doFinal(bytes.copyOfRange(12,bytes.size)).decodeToString()
        }.getOrNull()?.takeIf { it.length == 4 && it.all { c -> c in '0'..'9' } }
    }
    actual suspend fun store(channel: Int, pin: String, repository: SettingsRepository): Boolean = withContext(Dispatchers.IO) {
        val blob = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(channel.toString().toByteArray())
            require(cipher.iv.size == 12)
            Base64.encodeToString(cipher.iv + cipher.doFinal(pin.encodeToByteArray()), Base64.NO_WRAP)
        }.getOrNull()
        repository.writeChannelPinBlob(channel, blob)
        blob != null
    }
    actual suspend fun remove(channel: Int, repository: SettingsRepository) { repository.writeChannelPinBlob(channel, null) }
}
