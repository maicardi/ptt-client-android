package com.github.devapro.pttdroid.domain

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

@Serializable
data class PhoneCallEntry(val id:String,val tenant:String,val peer:String,val incoming:Boolean,
    val startedAt:Long,val endedAt:Long,val connectedAt:Long?,val reason:String)

class PhoneCallLog(private val store:DataStore<Preferences>){
    private val key=stringPreferencesKey("phone_call_log_v1")
    private fun decode(raw:String?)=runCatching{Json.decodeFromString<List<PhoneCallEntry>>(raw.orEmpty())}.getOrDefault(emptyList())
    val entries=store.data.map{decode(it[key])}
    suspend fun append(state:PhoneState,reason:String){
        val row=PhoneCallEntry(state.id,state.tenant,state.peer,state.incoming,state.startedAt,
            Clock.System.now().toEpochMilliseconds(),state.connectedAt,reason)
        store.edit{p->p[key]=Json.encodeToString((listOf(row)+decode(p[key]).filterNot{it.id==row.id && it.tenant==row.tenant}).take(200))}
    }
    suspend fun clear(tenant:String){store.edit{p->p[key]=Json.encodeToString(decode(p[key]).filterNot{it.tenant==tenant})}}
}
