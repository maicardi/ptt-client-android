package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The channel number alone is never a unique address in a multi-tenant relay. */
@Serializable data class TenantChannel(val tenantId: String, val channel: Int) {
    init { require(validTenantId(tenantId) && channel in 1..20) }
}
internal fun validTenantId(id: String) = id == "family" ||
    id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))

@Serializable data class TenantInfo(val id: String, val name: String, val maxDevices: Int = 50, val memberInvites: Boolean = false, val suspended: Boolean = false)
@Serializable enum class TenantRole { MEMBER, ADMIN }
@Serializable data class TenantAccess(val tenant: TenantInfo, val role: TenantRole, val mayInvite: Boolean, val mayMultiRx: Boolean = false)
@Serializable data class DeviceDescription(val platform: String, val manufacturer: String = "", val model: String = "") {
    fun label(): String = listOf(listOf(manufacturer, model).filter { it.isNotBlank() }.distinct().joinToString(" "), platform).filter { it.isNotBlank() }.joinToString(" · ")
}
@Serializable data class TenantDevice(val id: String, val name: String, val role: TenantRole, val mayInvite: Boolean, val mayMultiRx: Boolean = false, val description: DeviceDescription? = null)
@Serializable data class TenantInviteInfo(val id: String, val expiresAt: Long)
@Serializable data class TenantInvite(val id: String, val code: String, val expiresAt: Long) {
    override fun toString() = "TenantInvite(id=$id, code=<redacted>, expiresAt=$expiresAt)"
}
@Serializable data class TenantCredential(val deviceId: String, val token: String) {
    override fun toString() = "TenantCredential(deviceId=$deviceId, token=<redacted>)"
}
@Serializable data class TenantAdminSession(val token: String, val expiresAt: Long) {
    override fun toString() = "TenantAdminSession(token=<redacted>, expiresAt=$expiresAt)"
}
@Serializable data class TenantAudit(val at: Long, val actor: String, val tenantId: String, val action: String)
@Serializable data class TenantConfiguration(val name: String, val maxDevices: Int, val memberInvites: Boolean, val suspended: Boolean)
@Serializable private data class PinRequest(val pin: String)
@Serializable private data class PinStatus(val configured: Boolean)
@Serializable private data class OwnRadioRequest(val name: String, val deviceToken: String? = null) {
    override fun toString() = "OwnRadioRequest(credentials=<redacted>)"
}
@Serializable private data class MemberInviteRequest(val allowed: Boolean)
@Serializable private data class NameRequest(val name: String)
@Serializable private data class InviteRequest(val role: TenantRole, val mayInvite: Boolean)
@Serializable data class UserMembership(val tenantId: String, val role: TenantRole = TenantRole.MEMBER, val mayInvite: Boolean = false, val mayMultiRx: Boolean = false)
@Serializable data class UserIdentity(val id: String, val name: String, val memberships: List<UserMembership>, val maxDevices: Int? = 3, val selfPair: Boolean = true, val suspended: Boolean = false, val legacy: Boolean = false)
@Serializable data class UserDevice(val id: String, val description: DeviceDescription? = null, val current: Boolean = false)
@Serializable data class UserProfile(val user: UserIdentity, val devices: List<UserDevice>)
@Serializable data class IssuedUserInvite(val userId: String, val invite: TenantInvite)
@Serializable enum class GuestDestination { CHANNEL, DIRECT }
@Serializable data class GuestInviteInfo(val id: String, val name: String, val kind: GuestDestination, val destination: String, val expiresAt: Long, val pending: Boolean = false, val durationHours: Long? = null)
@Serializable data class IssuedGuestInvite(val invite: GuestInviteInfo, val token: String) {
    override fun toString() = "IssuedGuestInvite(invite=$invite, token=<redacted>)"
}
@Serializable private data class GuestCreateRequest(val name: String, val kind: GuestDestination, val destination: String, val hours: Long)
@Serializable private data class ShortActivationRequest(val code: String) {
    override fun toString() = "ShortActivationRequest(code=<redacted>)"
}
@Serializable private data class ActivateRequest(val code: String, val name: String, val pin: String)
class TenantApiException(val status: Int) : Exception("Tenant API returned HTTP $status")

internal expect object TenantCredentialVault {
    suspend fun read(repository: SettingsRepository, purpose: String = "device"): String?
    suspend fun store(repository: SettingsRepository, value: String, purpose: String = "device"): Boolean
    suspend fun remove(repository: SettingsRepository, purpose: String = "device")
}

/** The dedicated device credential is not the old shared relay token.
 * Session elevation stays in memory; no PIN or admin session is persisted here.
 */
class TenantCredentials(private val repository: SettingsRepository) {
    private val json = Json { ignoreUnknownKeys = true }
    suspend fun read(): TenantCredential? = TenantCredentialVault.read(repository)?.let {
        runCatching { json.decodeFromString<TenantCredential>(it) }.getOrNull()
    }
    suspend fun store(value: TenantCredential): Boolean =
        TenantCredentialVault.store(repository, json.encodeToString(TenantCredential.serializer(), value))
    suspend fun clear() = TenantCredentialVault.remove(repository)
    // Dedicated keychain entry, never a device radio credential or an elevated session.
    suspend fun readSuperAdminToken(): String? = TenantCredentialVault.read(repository, "super-admin-v1")
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64,128}")) }
    suspend fun storeSuperAdminToken(token: String): Boolean {
        require(token.matches(Regex("[0-9a-fA-F]{64,128}")))
        return TenantCredentialVault.store(repository, token, "super-admin-v1") && readSuperAdminToken() == token
    }
    suspend fun forgetSuperAdminToken() {
        TenantCredentialVault.remove(repository, "super-admin-v1")
        check(readSuperAdminToken() == null) { "Unable to remove the super administrator credential" }
    }
    suspend fun canStore(): Boolean {
        if (!TenantCredentialVault.store(repository, "probe", "probe")) return false
        return try { TenantCredentialVault.read(repository, "probe") == "probe" }
        finally { TenantCredentialVault.remove(repository, "probe") }
    }
}

/** Typed transport for the staged tenant API. Not yet wired to the live legacy radio.
 * Credentials are sent only to the fixed trusted HTTPS/WSS endpoint, never in URLs.
 */
class TenantApi {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val origin = "https://ptt.0lim.it/api/"
    private val trust = PttEndpoint("wss://ptt.0lim.it")
    private fun path(id: String): String { require(validTenantId(id)); return "/tenants/$id" }
    private fun item(id: String): String {
        require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
        return id
    }
    private suspend fun call(method: HttpMethod, path: String, token: String? = null,
        session: TenantAdminSession? = null, body: String? = null, pins: String? = null, version: Int = 3): String {
        val http = createPttHttpClient(trust)
        try {
            return withTimeout(12_000) {
                val response = http.request(origin + "v" + version + path) {
                    this.method = method
                    if (token != null) header(PttEndpoint.TOKEN_HEADER, token)
                    if (session != null) header("X-PTT-Admin-Session", session.token)
                    if (!pins.isNullOrEmpty()) header("X-PTT-Presence-Pins", pins)
                    if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
                }
                if (response.status.value !in 200..299) throw TenantApiException(response.status.value)
                response.bodyAsText()
            }
        } finally { http.close() }
    }
    private inline fun <reified T> decode(raw: String): T = json.decodeFromString<T>(raw)
    suspend fun activate(code: String, name: String, pin: String = "", existing: TenantCredential? = null): TenantCredential =
        decode(call(HttpMethod.Post, "/activate", existing?.token, body = json.encodeToString(ActivateRequest.serializer(), ActivateRequest(code, name, pin))))
    suspend fun activateNamed(code: String): TenantCredential {
        val normalized = requireNotNull(normalizeShortInvite(code))
        return decode(call(HttpMethod.Post, "/activate", body = json.encodeToString(ShortActivationRequest.serializer(), ShortActivationRequest(normalized)), version = 4))
    }
    suspend fun myUser(token: String): UserProfile =
        decode(call(HttpMethod.Get, "/me", token, version = 4))
    suspend fun pairDevice(token: String): TenantInvite =
        decode(call(HttpMethod.Post, "/me/devices/invite", token, version = 4))
    suspend fun revokeOwnDevice(token: String, device: String) {
        call(HttpMethod.Delete, "/me/devices/" + item(device), token, version = 4)
    }
    suspend fun inviteNamedUser(token: String, session: TenantAdminSession, tenant: String, name: String): IssuedUserInvite =
        decode(call(HttpMethod.Post, path(tenant) + "/users/invite", token, session,
            json.encodeToString(NameRequest.serializer(), NameRequest(name)), version = 4))
    suspend fun inviteGuest(token: String, session: TenantAdminSession, tenant: String, name: String, kind: GuestDestination, destination: String, hours: Long): IssuedGuestInvite =
        decode(call(HttpMethod.Post, path(tenant) + "/guest-invites", token, session,
            json.encodeToString(GuestCreateRequest.serializer(), GuestCreateRequest(name, kind, destination, hours)), version = 4))
    suspend fun enrollOwnRadio(token: String, session: TenantAdminSession, tenant: String, name: String, existing: TenantCredential?): TenantCredential =
        decode(call(HttpMethod.Post, "/super" + path(tenant) + "/own-radio", token, session,
            json.encodeToString(OwnRadioRequest.serializer(), OwnRadioRequest(name, existing?.token))))
    suspend fun describeDevice(token: String, description: DeviceDescription) {
        call(HttpMethod.Put, "/device/description", token, body = json.encodeToString(DeviceDescription.serializer(), description))
    }
    suspend fun memberships(token: String): List<TenantAccess> = decode(call(HttpMethod.Get, "/tenants", token))
    suspend fun adminPinConfigured(token: String): Boolean = decode<PinStatus>(call(HttpMethod.Get, "/admin/pin", token)).configured
    suspend fun enrollAdminPin(token: String, pin: String) { call(HttpMethod.Post, "/admin/pin", token, body = json.encodeToString(PinRequest.serializer(), PinRequest(pin))) }
    suspend fun elevate(token: String, pin: String): TenantAdminSession =
        decode(call(HttpMethod.Post, "/admin/session", token, body = json.encodeToString(PinRequest.serializer(), PinRequest(pin))))
    suspend fun endElevation(token: String, session: TenantAdminSession) { call(HttpMethod.Delete, "/admin/session", token, session) }
    suspend fun catalog(token: String, tenant: String): ChannelCatalog = decode(call(HttpMethod.Get, path(tenant) + "/channels", token))
    suspend fun presence(token: String, tenant: String, pins: Map<Int,String> = emptyMap()): PresenceCatalog {
        require(pins.all { (id, pin) -> id in 1..20 && pin.length == 4 && pin.all { it in '0'..'9' } })
        return decode(call(HttpMethod.Get, path(tenant) + "/presence", token, pins = pins.entries.joinToString(",") { "${it.key}:${it.value}" }))
    }
    suspend fun updateChannels(token: String, session: TenantAdminSession, tenant: String, update: ChannelUpdate): ChannelCatalog =
        decode(call(HttpMethod.Put, path(tenant) + "/channels", token, session, json.encodeToString(ChannelUpdate.serializer(), update)))
    suspend fun invite(token: String, session: TenantAdminSession, tenant: String, role: TenantRole = TenantRole.MEMBER, mayInvite: Boolean = false): TenantInvite =
        decode(call(HttpMethod.Post, path(tenant) + "/invites", token, session, json.encodeToString(InviteRequest.serializer(), InviteRequest(role, mayInvite))))
    suspend fun invites(token: String, session: TenantAdminSession, tenant: String): List<TenantInviteInfo> =
        decode(call(HttpMethod.Get, path(tenant) + "/invites", token, session))
    suspend fun revokeInvite(token: String, session: TenantAdminSession, tenant: String, id: String) {
        call(HttpMethod.Delete, path(tenant) + "/invites/" + item(id), token, session)
    }
    suspend fun devices(token: String, session: TenantAdminSession, tenant: String): List<TenantDevice> =
        decode(call(HttpMethod.Get, path(tenant) + "/devices", token, session))
    suspend fun disconnectDevice(token: String, session: TenantAdminSession, tenant: String, id: String) {
        call(HttpMethod.Post, path(tenant) + "/devices/" + item(id) + "/disconnect", token, session)
    }
    suspend fun setMultiRx(token: String, session: TenantAdminSession, tenant: String, id: String, allowed: Boolean) {
        call(HttpMethod.Put, path(tenant) + "/devices/" + item(id) + "/multirx-permission", token, session, json.encodeToString(MemberInviteRequest.serializer(), MemberInviteRequest(allowed)))
    }
    suspend fun setMemberInvite(token: String, session: TenantAdminSession, tenant: String, id: String, allowed: Boolean) {
        call(HttpMethod.Put, path(tenant) + "/devices/" + item(id) + "/invite-permission", token, session, json.encodeToString(MemberInviteRequest.serializer(), MemberInviteRequest(allowed)))
    }
    suspend fun revokeDevice(token: String, session: TenantAdminSession, tenant: String, id: String) {
        call(HttpMethod.Delete, path(tenant) + "/devices/" + item(id), token, session)
    }
    suspend fun audit(token: String, session: TenantAdminSession, tenant: String): List<TenantAudit> =
        decode(call(HttpMethod.Get, path(tenant) + "/audit", token, session))
    suspend fun rename(token: String, session: TenantAdminSession, tenant: String, name: String): TenantInfo =
        decode(call(HttpMethod.Put, path(tenant) + "/name", token, session, json.encodeToString(NameRequest.serializer(), NameRequest(name))))
    suspend fun allTenants(token: String, session: TenantAdminSession): List<TenantInfo> =
        decode(call(HttpMethod.Get, "/super/tenants", token, session))
    suspend fun createTenant(token: String, session: TenantAdminSession, name: String): TenantInfo =
        decode(call(HttpMethod.Post, "/super/tenants", token, session, json.encodeToString(NameRequest.serializer(), NameRequest(name))))
    suspend fun configureTenant(token: String, session: TenantAdminSession, tenant: String, config: TenantConfiguration): TenantInfo =
        decode(call(HttpMethod.Put, "/super" + path(tenant), token, session, json.encodeToString(TenantConfiguration.serializer(), config)))
    suspend fun deleteTenant(token: String, session: TenantAdminSession, tenant: String) {
        call(HttpMethod.Delete, "/super" + path(tenant), token, session)
    }
    suspend fun setRole(token: String, session: TenantAdminSession, tenant: String, device: String, role: TenantRole, mayInvite: Boolean) {
        call(HttpMethod.Put, "/super" + path(tenant) + "/devices/" + item(device), token, session, json.encodeToString(InviteRequest.serializer(), InviteRequest(role, mayInvite)))
    }
    fun endpoint(channel: TenantChannel, token: String, name: String, channelPin: String = "", ignoreSameName: Boolean = false): PttEndpoint {
        require(token.isNotBlank())
        require(channelPin.isEmpty() || (channelPin.length == 4 && channelPin.all { it in '0'..'9' }))
        val url = "wss://ptt.0lim.it/api/v3" + path(channel.tenantId) + "/channel/${channel.channel}?v=1&name=${name.encodeURLParameter()}"
        return PttEndpoint(url, accessToken = token, channelPin = channelPin, ignoreSameName = ignoreSameName, displayName = name.trim())
    }
}
