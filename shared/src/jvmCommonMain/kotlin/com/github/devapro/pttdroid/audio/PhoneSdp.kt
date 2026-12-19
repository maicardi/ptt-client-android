package com.github.devapro.pttdroid.audio

/** The phone protocol uses a single audio m-line and non-trickle ICE.
 * Include observed candidates even when a native wrapper exposes a stale local SDP.
 * Never log SDP, candidate addresses or TURN credentials. */
internal fun completePhoneSdp(sdp:String,observed:List<String>):String {
    val lines=sdp.lineSequence().map{it.trimEnd('\r')}.filter{it.isNotBlank()}.toMutableList()
    require(lines.firstOrNull()=="v=0")
    val media=lines.filter{it.startsWith("m=")}
    require(media.size==1 && media.single().startsWith("m=audio "))
    val candidates=observed.map{it.removePrefix("a=")}.filter{
        it.startsWith("candidate:") && it.length<=2048 && '\r' !in it && '\n' !in it
    }.distinct().take(64)
    val existing=lines.filter{it.startsWith("a=candidate:")}.toSet()
    val missing=candidates.map{"a=$it"}.filterNot{it in existing}
    if(missing.isNotEmpty()){
        val end=lines.indexOf("a=end-of-candidates").let{if(it<0)lines.size else it}
        lines.addAll(end,missing)
    }
    check(lines.any{it.startsWith("a=candidate:")}){"No ICE candidates gathered"}
    return lines.joinToString("\r\n",postfix="\r\n").also{require(it.length<=12000)}
}
