package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.data.settings.AppSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

/**
 * PulseAudio and PipeWire's Pulse server expose the same pactl interface.
 * One persistent subscription observes the mixer; bounded commands only occur at a session edge
 * or on a user volume commit. Never spawn a process for each PCM frame.
 */
internal class LinuxAudioPriority(private val scope:CoroutineScope):AudioPriorityBackend {
    private val linux=System.getProperty("os.name").startsWith("Linux",true)
    private val pid=ProcessHandle.current().pid().toString()
    private val call=MutableStateFlow(false)
    val callActivity=call.asStateFlow()
    @Volatile private var detectCalls=false
    private var monitor:Job?=null
    @Volatile private var subscriber:Process?=null
    private data class Sink(val name:String,val index:Int,val values:List<Int>,val muted:Boolean,val port:String)
    private fun deadline(ms:Long=250)=System.nanoTime()+ms*1_000_000L
    private fun command(end:Long,vararg args:String):String? {
        if(!linux || System.nanoTime()>=end)return null
        val process=runCatching { ProcessBuilder(*args).apply {
            environment()["LC_ALL"]="C"
            redirectError(ProcessBuilder.Redirect.DISCARD)
        }.start() }.getOrNull()?:return null
        val read=CompletableFuture.supplyAsync { process.inputStream.use { it.readNBytes(1_048_577) } }
        return try {
            val remaining=(end-System.nanoTime())/1_000_000
            if(remaining<=0 || !process.waitFor(remaining,TimeUnit.MILLISECONDS)||process.exitValue()!=0)null
            else {
                val data=read.get(maxOf(1,(end-System.nanoTime())/1_000_000),TimeUnit.MILLISECONDS)
                if(data.size>1_048_576)null else data.toString(Charsets.UTF_8).trim()
            }
        } catch(_:Exception){null} finally { if(process.isAlive)process.destroyForcibly() }
    }
    private fun obj(e:JsonElement?):JsonObject?=e as? JsonObject
    private fun str(e:JsonElement?):String?=(e as? JsonPrimitive)?.contentOrNull
    private fun int(e:JsonElement?):Int?=(e as? JsonPrimitive)?.intOrNull
    private fun bool(e:JsonElement?):Boolean?=(e as? JsonPrimitive)?.booleanOrNull
    private fun list(end:Long,type:String):List<JsonObject>? =
        command(end,"pactl","-f","json","list",type)?.let { data ->
            runCatching { Json.parseToJsonElement(data).jsonArray.map { it.jsonObject } }.getOrNull()
        }
    private fun sink(end:Long,name:String?=null,requireOwn:Boolean=false):Sink? {
        val ownIndexes=if(name==null)list(end,"sink-inputs")?.filter(::own)?.mapNotNull { int(it["sink"]) }?.distinct().orEmpty() else emptyList()
        if(name==null && (ownIndexes.size>1 || (requireOwn && ownIndexes.isEmpty())))return null
        val ownIndex=ownIndexes.singleOrNull()
        val wanted=name?:if(ownIndex==null)command(end,"pactl","get-default-sink")?:return null else null
        val s=list(end,"sinks")?.firstOrNull { if(ownIndex!=null)int(it["index"])==ownIndex else str(it["name"])==wanted }?:return null
        val channels=obj(s["volume"])?.values?.map { int(obj(it)?.get("value"))?:return null }?:return null
        if(channels.isEmpty())return null
        val port=str(s["active_port"])?:str(obj(s["active_port"])?.get("name")).orEmpty()
        return Sink(str(s["name"])?:return null,int(s["index"])?:return null,channels,bool(s["mute"])?:return null,port)
    }
    private fun average(s:Sink)=if(s.muted)0f else (s.values.average()/65536).toFloat().coerceIn(0f,1f)
    override fun readVolume()=sink(deadline())?.let(::average)
    private fun set(end:Long,s:Sink,values:List<Int>):Boolean =
        command(end,"pactl","set-sink-volume",s.name,*values.map { it.toString() }.toTypedArray())!=null
    private fun wanted(s:Sink,target:Float):List<Int> {
        val max=s.values.maxOrNull()?:0
        val level=(target.coerceIn(0f,1f)*65536).roundToInt()
        return s.values.map { if(max==0)level else (it.toDouble()/max*level).roundToInt() }
    }
    private fun own(stream:JsonObject)=str(obj(stream["properties"])?.get("application.process.id"))==pid
    private fun competing(end:Long,s:Sink):Boolean {
        val inputs=list(end,"sink-inputs")?:return true
        // Missing/malformed corked flags fail closed rather than amplifying another application.
        return inputs.any { (int(it["sink"])==null||int(it["sink"])==s.index) && !own(it) && bool(it["corked"])!=true }
    }
    private fun updateCalls() {
        if(!detectCalls){call.value=false;return}
        val end=deadline()
        fun phone(stream:JsonObject):Boolean {
            // An unidentified stream can be our own native audio backend. Do not infer a call from it.
            val owner=str(obj(stream["properties"])?.get("application.process.id"))?.toLongOrNull() ?: return false
            if(owner<=0 || own(stream)||bool(stream["corked"])!=false)return false
            if(ProcessHandle.of(owner).orElse(null)?.let { process -> generateSequence(process){it.parent().orElse(null)}.any{it.pid().toString()==pid} }==true)return false
            val role=str(obj(stream["properties"])?.get("media.role"))?.lowercase()
            return role=="phone" || role=="communication"
        }
        val playback=list(end,"sink-inputs")
        val capture=list(end,"source-outputs")
        call.value=playback.orEmpty().any(::phone)||capture.orEmpty().any(::phone)
    }
    fun configure(settings:AppSettings) {
        if(detectCalls!=settings.autoCallDnd) {
            detectCalls=settings.autoCallDnd
            scope.launch(Dispatchers.IO){updateCalls()}
        }
    }
    fun monitor(changed:()->Unit) {
        if(!linux||monitor?.isActive==true)return
        monitor=scope.launch(Dispatchers.IO) {
            changed();updateCalls()
            while(isActive) {
                val p=runCatching { ProcessBuilder("pactl","subscribe").apply {
                    environment()["LC_ALL"]="C"
                    redirectError(ProcessBuilder.Redirect.DISCARD)
                }.start() }.getOrNull()?:break
                subscriber=p
                try {
                    p.inputStream.bufferedReader().use { reader ->
                        while(isActive) {
                            val event=reader.readLine()?:break
                            if(event.contains(" on sink #")||event.contains(" on server #")||event.contains(" on sink-input #"))changed()
                            if(detectCalls&&(event.contains(" on sink-input #")||event.contains(" on source-output #")))updateCalls()
                        }
                    }
                } finally { p.destroy();subscriber=null }
                if(isActive)delay(2000)
            }
        }
    }
    fun close(){monitor?.cancel();subscriber?.destroy()}
    override fun acquire(settings:AppSettings,target:Float):AudioPriorityLease? {
        // A slow DBus player or mixer must not hold up the beginning of a radio message.
        val end=deadline(100)
        val paused=mutableListOf<String>()
        var original:Sink?=null
        var applied:List<Int>?=null
        if(settings.pauseOtherMedia) {
            val players=command(end,"playerctl","-l").orEmpty().lineSequence().filter { it.isNotBlank() }.take(12)
            for(name in players) {
                if(command(end,"playerctl","-p",name,"status")=="Playing" &&
                    command(end,"playerctl","-p",name,"pause")!=null)paused.add(name)
            }
        }
        if(settings.autoDeviceVolume && !call.value) {
            val s=sink(end,requireOwn=true)
            if(s!=null && !s.muted && !competing(end,s)) {
                val values=wanted(s,target)
                if(s.values!=values && set(end,s,values)){original=s;applied=values}
            }
        }
        return AudioPriorityLease {
            // Always address the original named sink, and preserve the user's external changes.
            val old=original
            if(old!=null) {
                val finish=deadline()
                val current=sink(finish,old.name)
                if(current!=null && current.index==old.index && current.port==old.port && current.values==applied && !current.muted) {
                    set(finish,current,old.values)
                }
            }
            val resumeEnd=deadline(100)
            if(settings.resumeOtherMedia && !call.value)for(name in paused) {
                val finish=resumeEnd
                if(command(finish,"playerctl","-p",name,"status")=="Paused")command(finish,"playerctl","-p",name,"play")
            }
        }
    }
}
