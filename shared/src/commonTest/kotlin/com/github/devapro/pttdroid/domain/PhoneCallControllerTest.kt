package com.github.devapro.pttdroid.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallControllerTest {
    private class Media:PhoneMedia {
        override val status=MutableStateFlow(PhoneMediaStatus.CONNECTING)
        var closed=false
        var micMuted=false
        override suspend fun offer()="v=0"
        override suspend fun answer(sdp:String)="v=0"
        override suspend fun applyAnswer(sdp:String){status.value=PhoneMediaStatus.CONNECTED}
        override fun mute(muted:Boolean){micMuted=muted}
        override fun speaker(speaker:Boolean){}
        override fun close(){closed=true}
    }
    @Test fun incomingOpensMediaOnlyAfterAcceptanceAndResumes()=runTest {
        val media=Media()
        var opened=0
        var state=PhoneState()
        var restored=0
        val sent=mutableListOf<PhoneSignal>()
        val c=PhoneCallController(backgroundScope,PhoneMediaFactory{opened++;media},
            {sent.add(it);true},{true},{true},{restored++},{state=it},{})
        c.event(PhoneSignal("t","id","phone_ring","caller"))
        runCurrent()
        assertEquals(PhonePhase.RINGING,state.phase)
        assertEquals(0,opened)
        c.accept("stale");runCurrent()
        assertTrue(sent.isEmpty())
        c.accept("id");runCurrent()
        assertEquals("phone_accept",sent.last().type)
        c.event(PhoneSignal("t","id","phone_accepted"))
        c.event(PhoneSignal("t","id","phone_offer",sdp="v=0"))
        runCurrent()
        assertEquals(1,opened)
        assertEquals("phone_answer",sent.last().type)
        media.status.value=PhoneMediaStatus.CONNECTED;runCurrent()
        assertEquals(PhonePhase.CONNECTED,state.phase)
        c.toggleMute();runCurrent();assertTrue(media.micMuted)
        c.event(PhoneSignal("t","","phone_disconnected"))
        assertEquals(PhonePhase.RECONNECTING,state.phase)
        assertFalse(media.closed)
        advanceTimeBy(3000)
        c.event(PhoneSignal("t","id","phone_resumed"))
        assertEquals(PhonePhase.CONNECTED,state.phase)
        c.end("id");runCurrent()
        assertTrue(media.closed)
        assertEquals(1,restored)
        assertEquals(PhonePhase.IDLE,state.phase)
    }
}
