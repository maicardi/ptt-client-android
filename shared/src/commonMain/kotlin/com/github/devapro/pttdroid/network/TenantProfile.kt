package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Non-secret settings staged separately from the legacy radio. Never infer access from this file. */
@Serializable data class TenantProfile(
    val active: TenantChannel? = null,
    val lastChannels: Map<String, Int> = emptyMap(),
    val rx: Set<TenantChannel> = emptySet(),
    val enabled: Boolean = false,
) {
    init {
        require(lastChannels.all { (id, ch) -> validTenantId(id) && ch in 1..20 })
        require(lastChannels.size <= 4 && rx.size <= 80)
        require(!enabled || active != null)
    }
    fun select(channel: TenantChannel): TenantProfile =
        copy(active = channel, lastChannels = lastChannels + (channel.tenantId to channel.channel))
    fun activate(channel: TenantChannel) = select(channel).copy(enabled = true)
    fun forTenant(id: String) = TenantChannel(id, lastChannels[id] ?: 1)
    fun encode(): String = json.encodeToString(serializer(), this)
    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(value: String?): TenantProfile =
            if (value == null) TenantProfile() else json.decodeFromString<TenantProfile>(value)
    }
}

data class LegacyTenantMigration(val profile: TenantProfile, val unmapped: Set<Int>) {
    companion object {
        /** Never silently clamp old channels above 20, and never consume a legacy credential. */
        fun plan(active: Int, rx: Set<Int>): LegacyTenantMigration {
            val current = active.takeIf { it in 1..20 }?.let { TenantChannel("family", it) }
            val profile = TenantProfile(
                active = current, lastChannels = current?.let { mapOf("family" to it.channel) }.orEmpty(),
                rx = rx.filter { it in 1..20 }.map { TenantChannel("family", it) }.toSet(),
            )
            return LegacyTenantMigration(profile, (rx + active).filterNot { it in 1..20 }.toSet())
        }
    }
}

/** Encrypted per-tenant channel PIN storage. Legacy PIN 01 is not reused automatically. */
class TenantPins(private val repository: SettingsRepository) {
    private fun purpose(key: TenantChannel) = "pin_${key.tenantId}_${key.channel}"
    suspend fun read(key: TenantChannel): String? =
        TenantCredentialVault.read(repository, purpose(key))?.takeIf { valid(it) }
    suspend fun store(key: TenantChannel, pin: String): Boolean {
        require(valid(pin))
        return TenantCredentialVault.store(repository, pin, purpose(key))
    }
    suspend fun remove(key: TenantChannel) = TenantCredentialVault.remove(repository, purpose(key))
    private fun valid(pin: String) = pin.length == 4 && pin.all { it in '0'..'9' }
}
