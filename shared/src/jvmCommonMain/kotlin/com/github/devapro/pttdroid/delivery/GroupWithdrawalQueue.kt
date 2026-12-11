package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.validTenantId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class PendingGroupWithdrawal(val deviceId:String,val tenant:String,val sessionId:String,val at:Long)

/** Small, device-bound durable command queue independent of recordings. */
class GroupWithdrawalQueue(private val directory:File) {
    private val json=Json { ignoreUnknownKeys=true }
    init { check(directory.isDirectory || directory.mkdirs()) }
    private fun file(id:String):File {
        require(UUID.fromString(id).toString()==id)
        return File(directory,"$id.json")
    }
    private fun read(f:File):PendingGroupWithdrawal {
        require(f.length() in 1..8192)
        val r=json.decodeFromString<PendingGroupWithdrawal>(f.readText())
        require(file(r.sessionId).name==f.name && validTenantId(r.tenant) && r.deviceId.isNotBlank() && r.at>=0)
        return r
    }
    @Synchronized fun remember(r:PendingGroupWithdrawal):PendingGroupWithdrawal {
        require(validTenantId(r.tenant) && r.deviceId.isNotBlank() && r.at>=0)
        val target=file(r.sessionId)
        if(target.exists()) {
            val old=read(target)
            check(old.deviceId==r.deviceId && old.tenant==r.tenant)
            if(old.at<=r.at) return old
        }
        val tmp=File.createTempFile("withdraw-",".tmp",directory)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(PendingGroupWithdrawal.serializer(),r).encodeToByteArray());out.fd.sync()
            }
            check(tmp.renameTo(target))
        } finally { if(tmp.exists()) tmp.delete() }
        return r
    }
    @Synchronized fun pending(owner:String):List<PendingGroupWithdrawal> =
        (directory.listFiles() ?: error("Cannot list withdrawal queue")).filter { it.isFile && it.name.endsWith(".json") }
            .map(::read).filter { it.deviceId==owner }.sortedWith(compareBy({it.at},{it.sessionId}))
    @Synchronized fun complete(r:PendingGroupWithdrawal):Boolean {
        val f=file(r.sessionId)
        return f.exists() && read(f)==r && f.delete()
    }
}
