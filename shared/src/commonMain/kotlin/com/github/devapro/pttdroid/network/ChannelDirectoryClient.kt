package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json

@Serializable data class ChannelInfo(val id: Int, val name: String = "", val enabled: Boolean = true, @SerialName("protected") val requiresPin: Boolean = false) {
    fun label(): String = id.toString().padStart(2, '0') + if (name.isBlank()) "" else " – " + name
}
@Serializable data class ChannelPresence(val id: Int, val listeners: List<String> = emptyList())
@Serializable data class PresenceCatalog(val channels: List<ChannelPresence>)
@Serializable data class ChannelCatalog(val revision: Long, val channels: List<ChannelInfo>)
@Serializable data class ChannelEdit(val id: Int, val name: String, val enabled: Boolean, val pin: String? = null)
@Serializable data class ChannelUpdate(val revision: Long, val channels: List<ChannelEdit>)
class ChannelAccessException(val code: String) : Exception(code)
data class ChannelAccessIssue(val channel: Int, val code: String, val attempt: Long = 0L)

internal expect object ChannelPinVault {
    suspend fun read(channel: Int, repository: SettingsRepository): String?
    suspend fun store(channel: Int, pin: String, repository: SettingsRepository): Boolean
    suspend fun remove(channel: Int, repository: SettingsRepository)
}

/** Family credentials only ever travel to the fixed trusted WSS/HTTPS relay. */
class ChannelDirectoryClient(private val repository: SettingsRepository) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _catalog = MutableStateFlow<ChannelCatalog?>(null)
    val catalog = _catalog.asStateFlow()
    private val mutex = Mutex()
    private val apiMutex = Mutex()
    private val pins = mutableMapOf<Int,String>()
    private val loaded = mutableSetOf<Int>()
    private val _retry = MutableStateFlow(0L)
    val retry = _retry.asStateFlow()
    fun supported(settings: AppSettings): Boolean =
        settings.useTls && settings.serverHost == "ptt.0lim.it" && settings.serverPort == 443 &&
            !settings.hostServerEnabled && settings.endpoint().accessToken.isNotBlank()

    suspend fun endpoint(settings: AppSettings): PttEndpoint {
        val endpoint = settings.endpoint()
        if (!supported(settings)) return endpoint
        val pin = mutex.withLock {
            if (loaded.add(settings.channel)) {
                ChannelPinVault.read(settings.channel, repository)?.let { pins[settings.channel] = it }
            }
            pins[settings.channel].orEmpty()
        }
        return endpoint.copy(channelPin = pin)
    }
    suspend fun enter(channel: Int, pin: String, remember: Boolean): Boolean {
        require(channel in AppSettings.CHANNEL_RANGE && pin.length == 4 && pin.all { it in '0'..'9' })
        val saved = mutex.withLock {
            loaded.add(channel)
            pins[channel] = pin
            if (remember) ChannelPinVault.store(channel, pin, repository)
            else { ChannelPinVault.remove(channel, repository); true }
        }
        _retry.update { it + 1 }
        return saved
    }
    suspend fun reject(channel: Int, attempted: String) = mutex.withLock {
        // Do not discard a new PIN typed while an older handshake was finishing.
        if (pins[channel] == attempted) {
            pins.remove(channel); loaded.add(channel); ChannelPinVault.remove(channel, repository)
        }
    }
    suspend fun awaitRetry(version: Long) { retry.first { it != version } }

    private suspend fun call(settings: AppSettings, admin: String? = null, update: ChannelUpdate? = null): ChannelCatalog? {
        check(supported(settings)) { "Family server requires HTTPS and the relay token" }
        val endpoint = settings.endpoint()
        val http = createPttHttpClient(endpoint)
        try {
            return withTimeout(12_000) {
                val url = "https://ptt.0lim.it/api/channels" + if (update == null && admin != null) "/admin" else ""
                val response = if (update == null) http.get(url) {
                    header(PttEndpoint.TOKEN_HEADER, endpoint.accessToken)
                    if (admin != null) header("X-PTT-Admin", admin)
                } else http.put(url) {
                    header(PttEndpoint.TOKEN_HEADER, endpoint.accessToken)
                    header("X-PTT-Admin", requireNotNull(admin))
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(ChannelUpdate.serializer(), update))
                }
                when (response.status.value) {
                    200 -> json.decodeFromString<ChannelCatalog>(response.bodyAsText()).also { catalog ->
                        require(catalog.channels.size <= 99 && catalog.channels.all { it.id in AppSettings.CHANNEL_RANGE })
                        require(catalog.channels.map { it.id }.distinct().size == catalog.channels.size)
                        _catalog.value = catalog
                        repository.writeChannelCatalog(json.encodeToString(ChannelCatalog.serializer(), catalog))
                    }
                    404 -> if (update == null) null else error("Channel API unavailable")
                    403,401 -> error("Authentication failed")
                    409 -> error("Configuration changed; reload before saving")
                    else -> error("Server error: ${response.status.value}")
                }
            }
        } finally { http.close() }
    }

    suspend fun presence(settings: AppSettings): Map<Int, List<String>> {
        if (!supported(settings)) return emptyMap()
        val endpoint = settings.endpoint()
        val http = createPttHttpClient(endpoint)
        try {
            return withTimeout(12_000) {
                val credentials = mutex.withLock {
                    for (id in _catalog.value?.channels.orEmpty().filter { it.enabled && it.requiresPin }.map { it.id }) {
                        if (loaded.add(id)) ChannelPinVault.read(id, repository)?.let { pins[id] = it }
                    }
                    pins.filter { (id, pin) -> id in AppSettings.CHANNEL_RANGE && pin.length == 4 && pin.all { it in '0'..'9' } }
                        .entries.joinToString(",") { "${it.key}:${it.value}" }
                }
                val response = http.get("https://ptt.0lim.it/api/channels/presence") {
                    header(PttEndpoint.TOKEN_HEADER, endpoint.accessToken)
                    if (credentials.isNotEmpty()) header("X-PTT-Presence-Pins", credentials)
                }
                if (response.status.value != 200) emptyMap() else json.decodeFromString<PresenceCatalog>(response.bodyAsText()).channels.filter { it.id in AppSettings.CHANNEL_RANGE }.associate { it.id to it.listeners }
            }
        } finally { http.close() }
    }

    suspend fun refresh(settings: AppSettings): ChannelCatalog? = apiMutex.withLock {
        if (!supported(settings)) { _catalog.value = null; return@withLock null }
        if (_catalog.value == null) {
            _catalog.value = repository.readChannelCatalog()?.let { runCatching { json.decodeFromString<ChannelCatalog>(it) }.getOrNull() }
        }
        call(settings)
    }

    suspend fun login(settings: AppSettings, password: String): ChannelCatalog = apiMutex.withLock {
        require(password.length == 6 && password.all { it in '0'..'9' }) { "Administrative PIN must have six digits" }
        requireNotNull(call(settings, password)) { "Channel administration API unavailable" }
    }
    suspend fun save(settings: AppSettings, password: String, update: ChannelUpdate): ChannelCatalog = apiMutex.withLock {
        requireNotNull(call(settings, password, update))
    }
}
