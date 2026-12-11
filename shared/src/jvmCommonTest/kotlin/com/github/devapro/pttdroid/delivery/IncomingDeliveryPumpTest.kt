package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.TenantApiException
import com.github.devapro.pttdroid.network.TenantCredential
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class IncomingDeliveryPumpTest {
    private val credential=TenantCredential("phone","token")
    private val pcm=ByteArray(1280){42}
    private fun delivery()=IncomingDelivery(UUID.randomUUID().toString(),"MOBILE",1000,deliveryDigest(pcm),pcm.size,"sender","Marco","DIRECT","Giulia")

    @Test fun lostAckIsRecoveredAfterRestartWithoutPendingListing() = runBlocking {
        val dir=Files.createTempDirectory("receive-restart").toFile()
        try {
            val d=delivery()
            var acked=false
            var saved=0
            val first=PersistentDeliveryInbox(dir)
            val pump=IncomingDeliveryPump(first,{_,_->listOf(d)},{_,_,_->pcm},{_,_,_->
                acked=true
                error("Lost ACK response")
            },{_,_->saved++;true})
            assertEquals(0,pump.receive("family",credential))
            assertTrue(acked)
            assertEquals(0,saved)
            val restarted=PersistentDeliveryInbox(dir)
            val second=IncomingDeliveryPump(restarted,{_,_->emptyList()},{_,_,_->error("No second download")},{_,_,_->assertTrue(acked)},{m,bytes->
                assertEquals(d,m.delivery);assertContentEquals(pcm,bytes);saved++;true
            })
            assertEquals(1,second.receive("family",credential))
            assertEquals(1,saved)
            assertTrue(restarted.entries().isEmpty())
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun noHistoryIfAnotherDeviceWinsOrDiskFull() = runBlocking {
        val dir=Files.createTempDirectory("receive-race").toFile()
        try {
            val d=delivery()
            val inbox=PersistentDeliveryInbox(dir)
            var acks=0
            val pump=IncomingDeliveryPump(inbox,{_,_->listOf(d)},{_,_,_->pcm},{_,_,_->acks++;throw TenantApiException(409)},{_,_->error("Loser must not be published")})
            assertEquals(0,pump.receive("family",credential))
            assertEquals(1,acks)
            assertTrue(inbox.entries().isEmpty())
            val tiny=PersistentDeliveryInbox(dir,10)
            val blocked=IncomingDeliveryPump(tiny,{_,_->listOf(d)},{_,_,_->pcm},{_,_,_->acks++},{_,_->error("Disk full")})
            assertEquals(0,blocked.receive("family",credential))
            assertEquals(1,acks)
        } finally { dir.deleteRecursively() }
        Unit
    }
    @Test fun canonicalReceiveWaitsForActiveLivePreviewWithoutAcknowledgingEarly() = runBlocking {
        val dir=Files.createTempDirectory("live-pump").toFile()
        try {
            val d=delivery()
            val m=StagedDelivery("family",credential.deviceId,d)
            val proof=LiveDirectEvidence()
            var downloads=0
            var acks=0
            var saved=0
            val inbox=PersistentDeliveryInbox(dir)
            val pump=IncomingDeliveryPump(inbox,{_,_->listOf(d)},{_,_,_->downloads++;pcm},
                {_,_,_->acks++},{metadata,bytes->
                    assertTrue(proof.matches(metadata))
                    assertContentEquals(pcm,bytes)
                    saved++;true
                },proof::inProgress)
            proof.begin(m.tenant,m.deviceId,d.id,d.slot,d.senderId)
            assertEquals(0,pump.receive(m.tenant,credential))
            assertEquals(0,downloads);assertEquals(0,acks)
            proof.remember(m.tenant,m.deviceId,d.id,d.slot,d.senderId,d.sha256,d.bytes)
            proof.end(m.tenant,m.deviceId,d.id,d.slot,d.senderId)
            assertEquals(1,pump.receive(m.tenant,credential))
            assertEquals(1,downloads);assertEquals(1,acks);assertEquals(1,saved)
            assertTrue(inbox.entries().isEmpty())
        } finally {dir.deleteRecursively()}
        Unit
    }

}
