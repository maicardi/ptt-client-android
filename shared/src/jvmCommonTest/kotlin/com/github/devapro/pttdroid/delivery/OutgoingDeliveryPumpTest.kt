package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.network.TenantCredential
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class OutgoingDeliveryPumpTest {
    @Test fun neverDeletesBeforeMatchingAckAndDurableHistory() = runBlocking {
        val dir=Files.createTempDirectory("delivery-pump").toFile()
        try {
            val out=PersistentVoiceOutbox(dir)
            val m=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,"device","family",RadioDestination.DIRECT,"Marco",1000)
            out.begin(m)
            assertTrue(out.append(m.id,ByteArray(1280){42}))
            val saved=assertNotNull(out.finish(m.id))
            var uploads=0
            var durableHistory=false
            val pump=OutgoingDeliveryPump(out, { q,_,_ ->
                uploads++
                DeliveryUploadAck(q.message.id,if(uploads==1) "wrong" else q.sha256)
            }, { _,_ -> durableHistory })
            val credential=TenantCredential("device","token")
            assertEquals(OutgoingAttemptState.RETRY_PENDING,pump.flush(credential,setOf("family")).single().state)
            assertEquals(saved,out.pending().single())
            assertEquals(OutgoingAttemptState.RETRY_PENDING,pump.flush(credential,setOf("family")).single().state)
            assertEquals(saved,out.pending().single())
            durableHistory=true
            assertEquals(OutgoingAttemptState.ACKNOWLEDGED,pump.flush(credential,setOf("family")).single().state)
            assertTrue(out.pending().isEmpty())
            assertEquals(3,uploads)
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun doesNotUploadForOtherIdentityOrTenant() = runBlocking {
        val dir=Files.createTempDirectory("delivery-owner").toFile()
        try {
            val out=PersistentVoiceOutbox(dir)
            val m=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,"device","family",RadioDestination.DIRECT,"Marco",1000)
            out.begin(m); out.append(m.id,ByteArray(1280)); out.finish(m.id)
            val pump=OutgoingDeliveryPump(out,{ _,_,_ -> error("Must not upload") },{ _,_ -> error("Must not save") })
            assertTrue(pump.flush(TenantCredential("different","token"),setOf("family")).isEmpty())
            assertTrue(pump.flush(TenantCredential("device","token"),emptySet()).isEmpty())
            assertEquals(m,out.pending().single().message)
        } finally { dir.deleteRecursively() }
        Unit
    }
}
