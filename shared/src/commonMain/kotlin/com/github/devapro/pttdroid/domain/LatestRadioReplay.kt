package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.audio.AudioConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Independent of the archive policy. Only complete incoming bursts become replayable. */
class LatestRadioReplay(
    private val now:()->Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
    private val maxFrames:Int=7500,
    private val maxActiveFrames:Int=15000,
) {
    data class Source(val tenant:String?,val channel:Int?,val direct:Boolean=false)
    data class Message(val id:String?,val endedAt:Long,val pcm:ByteArray)
    private class Burst(val key:String,val id:String?,val frames:MutableList<ByteArray> = mutableListOf(),var overflow:Boolean=false)
    private val lock=Mutex()
    private val active=mutableMapOf<Source,Burst>()
    private val _latest=MutableStateFlow<Message?>(null)
    val latest=_latest.asStateFlow()
    suspend fun begin(source:Source,key:String,id:String?)=lock.withLock {
        if(active[source]?.key!=key) {
            active.remove(source)
            if(active.size<64)active[source]=Burst(key,id)
        }
    }
    suspend fun frame(source:Source,pcm:ByteArray)=lock.withLock {
        val burst=active[source] ?: return@withLock
        if(burst.overflow)return@withLock
        if(pcm.size!=AudioConfig.FRAME_BYTES || burst.frames.size>=maxFrames || active.values.sumOf { it.frames.size }>=maxActiveFrames) {
            burst.frames.clear();burst.overflow=true;return@withLock
        }
        burst.frames.add(pcm.copyOf())
    }
    suspend fun finish(source:Source,complete:Boolean=true,expectedKey:String?=null)=lock.withLock {
        val burst=active[source] ?: return@withLock
        if(expectedKey!=null && burst.key!=expectedKey)return@withLock
        active.remove(source)
        if(!complete || burst.overflow || burst.frames.isEmpty())return@withLock
        val pcm=ByteArray(burst.frames.size*AudioConfig.FRAME_BYTES)
        burst.frames.forEachIndexed { index,frame -> frame.copyInto(pcm,index*AudioConfig.FRAME_BYTES) }
        _latest.value=Message(burst.id,now(),pcm)
    }
    suspend fun discardAll()=lock.withLock { active.clear() }
}
