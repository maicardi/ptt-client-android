package com.github.devapro.pttdroid.audio

import kotlin.test.*

class PhoneSdpTest {
    private val base="v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=mid:0\r\n"
    private val candidate="candidate:1 1 udp 100 192.0.2.1 5000 typ host"
    @Test fun fillsMissingCandidatesWithoutDuplicates(){
        val sdp=completePhoneSdp(base+"a=end-of-candidates\r\n",listOf(candidate,candidate))
        assertEquals(1,sdp.lineSequence().count{it.startsWith("a=candidate:")})
        assertTrue(sdp.indexOf("a=candidate:")<sdp.indexOf("a=end-of-candidates"))
        assertEquals(sdp,completePhoneSdp(sdp,listOf(candidate)))
    }
    @Test fun refusesEmptyGathering(){assertFailsWith<IllegalStateException>{completePhoneSdp(base,emptyList())}}
    @Test fun refusesExtraMedia(){assertFailsWith<IllegalArgumentException>{completePhoneSdp(base+"m=video 9 UDP/TLS/RTP/SAVPF 96\r\n",listOf(candidate))}}
}
