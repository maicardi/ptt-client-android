package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.PttEndpoint
import com.github.devapro.pttdroid.network.TenantApiException
import com.github.devapro.pttdroid.network.TenantCredential
import com.github.devapro.pttdroid.network.createPttHttpClient
import com.github.devapro.pttdroid.network.validTenantId
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.UUID

@Serializable data class DeliveryCapabilities(val version: Int, val direct: Boolean, val group: Boolean, val maxSeconds: Int, val retentionDays: Int,val liveDirect:Boolean=false,val opus:Boolean=false)
@Serializable data class DirectContact(val nickname: String, val mobile: Boolean, val desktop: Boolean,
    val presenceKnown:Boolean=false,val mobileOnline:Boolean=false,val desktopOnline:Boolean=false,val recentlyOffline:Boolean=false,val dndState:String?=null,val dndSinceMs:Long?=null,val directUnheardCount:Int?=null,val recipientId:String?=null)
@Serializable data class DeliveryUploadAck(val id: String, val sha256: String)
@Serializable data class IncomingDelivery(val id: String, val slot: String, val createdAt: Long, val sha256: String,
    val bytes: Int, val senderId: String, val destination: String, val kind: String,
    val senderName: String? = null, val otherClassListened: Boolean = false,val codec:String=PCM_CODEC)
@Serializable data class DeliverySlotStatus(val slot: String, val deliveredBy: String?, val deliveredAt: Long?, val listenedAt: Long?)
@Serializable data class SentDeliveryStatus(val id: String, val expiresAt: Long, val slots: List<DeliverySlotStatus>)

internal fun deliveryDigest(pcm: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(pcm)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

/** Same fixed trusted origin as TenantApi; no redirects, no secrets in URLs. */
class DirectDeliveryApi {
    companion object { const val SERVER_KEY = "https://ptt.0lim.it/api/v3" }
    private val trust = PttEndpoint("wss://ptt.0lim.it")
    private val json = Json { ignoreUnknownKeys = true }
    private fun path(tenant: String): String {
        require(validTenantId(tenant))
        return SERVER_KEY + "/tenants/$tenant/delivery"
    }
    private fun item(id: String): String {
        require(UUID.fromString(id).toString() == id)
        return id
    }
    private fun slot(value: String): String {
        require(value == "MOBILE" || value == "DESKTOP" || value.matches(Regex("device:[0-9a-f-]{36}")))
        return value
    }
    private suspend fun call(method: HttpMethod, url: String, credential: TenantCredential,
        headers: Map<String,String> = emptyMap(), pcm: ByteArray? = null, maxResponse: Int = 65536): ByteArray {
        require(url.startsWith(SERVER_KEY + "/tenants/"))
        val http = createPttHttpClient(trust)
        try {
            return withTimeoutOrNull(60_000) {
                http.prepareRequest(url) {
                    this.method = method
                    header(PttEndpoint.TOKEN_HEADER,credential.token)
                    for ((key,value) in headers) header(key,value)
                    if(pcm!=null) { contentType(ContentType.Application.OctetStream); setBody(pcm) }
                }.execute { response ->
                    if(response.status.value !in 200..299) throw TenantApiException(response.status.value)
                    val input=response.bodyAsChannel()
                    val out=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(8192)
                    while(true) {
                        val n=input.readAvailable(buffer,0,buffer.size)
                        if(n<0) break
                        if(n==0) continue
                        check(n<=maxResponse-out.size()) { "Delivery response exceeds bound" }
                        out.write(buffer,0,n)
                    }
                    out.toByteArray()
                }
            } ?: throw java.io.IOException("Delivery request timed out")
        } finally { http.close() }
    }
    private inline fun <reified T> decode(raw: ByteArray): T = json.decodeFromString<T>(raw.decodeToString())
    suspend fun capabilities(tenant: String, credential: TenantCredential): DeliveryCapabilities =
        decode(call(HttpMethod.Get,path(tenant)+"/capabilities",credential))
    suspend fun withdraw(tenant:String, credential:TenantCredential, sessionId:String, at:Long) {
        require(at>=0)
        call(HttpMethod.Post,path(tenant)+"/presence/"+item(sessionId)+"/withdraw",credential,
            mapOf("X-PTT-Withdrawn-Ms" to at.toString()))
    }
    suspend fun reportDnd(tenant:String,credential:TenantCredential,active:Boolean) {
        call(HttpMethod.Post,path(tenant)+"/presence/dnd",credential,mapOf("X-PTT-DND" to active.toString()))
    }
    suspend fun contacts(tenant: String, credential: TenantCredential): List<DirectContact> =
        decode(call(HttpMethod.Get,path(tenant)+"/contacts",credential))
    suspend fun upload(queued: QueuedVoice, credential: TenantCredential, pcm: ByteArray): DeliveryUploadAck {
        val m=queued.message
        require(m.serverKey==SERVER_KEY && m.senderDeviceId==credential.deviceId)
        require(pcm.size.toLong()==queued.pcmBytes && deliveryDigest(pcm)==queued.sha256)
        val headers=mutableMapOf("X-PTT-Created-Ms" to m.createdAtMs.toString(),"X-PTT-SHA256" to queued.sha256)
        val route=when(m.kind) {
            RadioDestination.DIRECT -> {
                require(m.destination.length in 1..32 && m.destination.none { it.isISOControl() })
                headers["X-PTT-Recipient-Encoded"]=m.destination.encodeURLParameter()
                m.recipientId?.let { headers["X-PTT-Recipient-Id"]=item(it) }
                "/direct/"
            }
            RadioDestination.GROUP -> {
                val channel=m.destination.toInt()
                require(channel in 1..20 && channel.toString()==m.destination)
                "/group/$channel/"
            }
        }
        val result=decode<DeliveryUploadAck>(call(HttpMethod.Put,path(m.tenantId)+(if(m.codec==OPUS_CODEC) "/opus" else "")+route+item(m.id),credential,headers,pcm))
        check(result.id==m.id && result.sha256==queued.sha256) { "Invalid server ACK" }
        return result
    }
    suspend fun pending(tenant: String, credential: TenantCredential): List<IncomingDelivery> =
        decode(call(HttpMethod.Get,path(tenant)+"/pending",credential,mapOf(DELIVERY_OPUS_HEADER to "1")))
    private fun incomingPath(tenant: String, delivery: IncomingDelivery): String =
        path(tenant)+"/messages/"+item(delivery.id)+"/"+slot(delivery.slot)
    suspend fun audio(tenant: String, credential: TenantCredential, delivery: IncomingDelivery): ByteArray {
        require(delivery.kind in setOf("DIRECT","GROUP") && delivery.bytes in 2..115200000 && (delivery.codec==OPUS_CODEC || delivery.codec==PCM_CODEC && delivery.bytes%2==0))
        val pcm=call(HttpMethod.Get,incomingPath(tenant,delivery)+"/audio",credential,headers=if(delivery.codec==OPUS_CODEC) mapOf(DELIVERY_OPUS_HEADER to "1") else emptyMap(),maxResponse=delivery.bytes)
        check(pcm.size==delivery.bytes && deliveryDigest(pcm)==delivery.sha256) { "Incomplete or invalid audio" }
        return pcm
    }
    suspend fun acknowledge(tenant: String, credential: TenantCredential, delivery: IncomingDelivery) {
        call(HttpMethod.Post,incomingPath(tenant,delivery)+"/ack",credential,mapOf("X-PTT-SHA256" to delivery.sha256))
    }
    suspend fun listened(tenant: String, credential: TenantCredential, delivery: IncomingDelivery) {
        call(HttpMethod.Post,incomingPath(tenant,delivery)+"/listened",credential)
    }
    suspend fun status(tenant: String, credential: TenantCredential, id: String): SentDeliveryStatus =
        decode(call(HttpMethod.Get,path(tenant)+"/sent/"+item(id),credential))
}
