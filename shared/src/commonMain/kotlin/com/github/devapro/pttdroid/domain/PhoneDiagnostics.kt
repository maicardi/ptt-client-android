package com.github.devapro.pttdroid.domain

data class PhoneStat(val id:String,val type:String,val props:Map<String,Any?>)
data class PhoneDiagnostics(val rttMs:Double?=null,val jitterMs:Double?=null,val bufferMs:Double?=null,val lossPercent:Double?=null,val codec:String?=null,val transport:String?=null,val path:String?=null)
fun phoneDiagnostics(rows:List<PhoneStat>,previous:List<PhoneStat>):PhoneDiagnostics {
    fun Map<String,Any?>.n(key:String)=(get(key) as? Number)?.toDouble()
    val byId=rows.associateBy{it.id}
    val audio=rows.firstOrNull{it.type=="inbound-rtp" && (it.props["kind"]=="audio" || it.props["mediaType"]=="audio")}
    val a=audio?.props.orEmpty()
    val old=previous.firstOrNull{it.id==audio?.id}?.props.orEmpty()
    fun delta(key:String):Double? { val x=a.n(key) ?: return null; val y=old.n(key) ?: return null; return (x-y).takeIf{it>=0} }
    val count=delta("jitterBufferEmittedCount")
    val delay=delta("jitterBufferDelay")
    val received=delta("packetsReceived")
    val lost=delta("packetsLost")
    val pairId=rows.firstOrNull{it.type=="transport" && it.props["selectedCandidatePairId"]!=null}?.props?.get("selectedCandidatePairId")
    val pair=byId[pairId as? String]?.props.orEmpty()
    val local=byId[pair["localCandidateId"] as? String]?.props.orEmpty()
    val remote=byId[pair["remoteCandidateId"] as? String]?.props.orEmpty()
    val codec=byId[a["codecId"] as? String]?.props?.get("mimeType") as? String
    return PhoneDiagnostics(pair.n("currentRoundTripTime")?.times(1000),a.n("jitter")?.times(1000),
        if(count!=null && count>0 && delay!=null)delay/count*1000 else null,
        if(received!=null && lost!=null && received+lost>0)100*lost/(received+lost) else null,
        codec,local["protocol"] as? String,
        if(local["candidateType"]!=null && remote["candidateType"]!=null) "${local["candidateType"]} / ${remote["candidateType"]}" else null)
}
