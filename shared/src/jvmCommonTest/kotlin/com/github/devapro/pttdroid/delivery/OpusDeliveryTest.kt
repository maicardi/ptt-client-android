package com.github.devapro.pttdroid.delivery

import java.nio.file.Files
import java.util.UUID
import java.io.RandomAccessFile
import kotlin.test.*

class OpusDeliveryTest {
    @Test fun outboxPersistsOriginalPacketsAndRecoversInterruptedFrames() {
        val root=Files.createTempDirectory("opus-outbox").toFile()
        try {
            val out=PersistentVoiceOutbox(root)
            val m=OutgoingVoice(UUID.randomUUID().toString(),DirectDeliveryApi.SERVER_KEY,"device","family",RadioDestination.DIRECT,"peer",100,OPUS_CODEC)
            val enc=DeliveryOpus.Encoder()
            val packets=List(25){ frame ->
                val pcm=ByteArray(1280)
                for(i in 0 until 640) {
                    val sample=(kotlin.math.sin((i+frame*640)*0.07)*7000).toInt()
                    pcm[2*i]=sample.toByte();pcm[2*i+1]=(sample ushr 8).toByte()
                }
                DeliveryOpus.frame(enc.encode(pcm))
            }
            out.begin(m);packets.forEach { assertTrue(out.append(m.id,it)) }
            val q=assertNotNull(out.finish(m.id))
            val payload=packets.fold(ByteArray(0)){a,p->a+p}
            assertEquals(1000L,q.durationMs)
            assertTrue(q.pcmBytes<32000/4)
            assertContentEquals(payload,PersistentVoiceOutbox(root).readPcm(m.id))
            assertEquals(deliveryDigest(payload),q.sha256)
            assertEquals(32000,DeliveryOpus.pcm(payload,OPUS_CODEC).size)
            val interrupted=m.copy(id=UUID.randomUUID().toString())
            out.begin(interrupted);assertTrue(out.append(interrupted.id,packets.first()))
            RandomAccessFile(root.resolve(interrupted.id+".part"),"rw").use { f -> f.seek(f.length()); f.writeByte(0) }
            val recovered=assertNotNull(PersistentVoiceOutbox(root).recoverInterrupted(interrupted.id))
            assertEquals(40L,recovered.durationMs)
            assertEquals(deliveryDigest(packets.first()),recovered.sha256)
            assertTrue(out.acknowledged(m.id,q.sha256))
        } finally {root.deleteRecursively()}
    }

    @Test fun previewProofMatchesEncodedBytesNotDecodedPcm() {
        val packet=DeliveryOpus.frame(DeliveryOpus.Encoder().encode(ByteArray(1280)))
        val id=UUID.randomUUID().toString()
        val sha=deliveryDigest(packet)
        val evidence=LiveDirectEvidence()
        evidence.remember("family","owner",id,"DESKTOP","sender",sha,packet.size,OPUS_CODEC)
        val d=IncomingDelivery(id,"DESKTOP",100,sha,packet.size,"sender","owner","DIRECT",codec=OPUS_CODEC)
        assertTrue(evidence.matches(StagedDelivery("family","owner",d)))
        assertFalse(evidence.matches(StagedDelivery("family","owner",d.copy(codec=PCM_CODEC))))
        assertFailsWith<IllegalArgumentException>{DeliveryOpus.packets(packet.copyOf(packet.size-1)).toList()}
    }
}
