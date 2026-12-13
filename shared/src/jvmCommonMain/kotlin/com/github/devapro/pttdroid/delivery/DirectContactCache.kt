package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.domain.DirectTarget
import com.github.devapro.pttdroid.network.validTenantId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class CachedDirectContacts(
    val owner: String,
    val contacts: Map<String,List<String>>,
    val maxSeconds: Map<String,Int>,
    val recipientIds: Map<String,List<String?>> = emptyMap(),
)

/** Non-secret, app-private last-known roster. Never applies to another radio credential. */
class DirectContactCache(private val file: File) {
    private val json=Json { ignoreUnknownKeys=true }
    internal fun read(owner: String): CachedDirectContacts? = runCatching {
        if(!file.isFile || file.length()>256_000L) return null
        val row=json.decodeFromString<CachedDirectContacts>(file.readText())
        require(row.owner==owner && row.contacts.size<=4 && row.contacts.keys.all(::validTenantId))
        require(row.contacts.values.all { names -> names.size<=1000 && names.all { it.length in 1..32 && it.none(Char::isISOControl) } })
        require(row.maxSeconds.keys==row.contacts.keys && row.maxSeconds.values.all { it in 1..3600 })
        require(row.recipientIds.all { (tenant, ids) -> ids.size == row.contacts[tenant]?.size &&
            ids.all { it == null || runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false) } })
        row
    }.getOrNull()

    internal fun write(owner: String, contacts: Map<String,List<DirectTarget>>, seconds: Map<String,Int>): Boolean = runCatching {
        val dir=checkNotNull(file.parentFile)
        check(dir.isDirectory || dir.mkdirs())
        val row=CachedDirectContacts(owner,contacts.mapValues { (_,targets) -> targets.map { it.nickname } },
            contacts.keys.associateWith { seconds[it] ?: 300 }, contacts.mapValues { (_,targets) -> targets.map { it.recipientId } })
        val bytes=json.encodeToString(CachedDirectContacts.serializer(),row).encodeToByteArray()
        require(bytes.size<=256_000)
        val temp=File.createTempFile("contacts-",".tmp",dir)
        try {
            java.io.FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            check(temp.renameTo(file))
        } finally { if(temp.exists()) temp.delete() }
    }.isSuccess
}
