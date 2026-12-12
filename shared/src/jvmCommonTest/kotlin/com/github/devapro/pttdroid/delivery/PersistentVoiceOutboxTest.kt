package com.github.devapro.pttdroid.delivery

import java.nio.file.Files
import java.util.UUID
import kotlin.test.*

class PersistentVoiceOutboxTest {
    private fun message() = OutgoingVoice(UUID.randomUUID().toString(),"server","device","family",RadioDestination.DIRECT,"Giulia",1000)

    @Test fun survivesRestartAndRequiresMatchingAck() {
        val dir=Files.createTempDirectory("voice-outbox").toFile()
        try {
            val m=message()
            val out=PersistentVoiceOutbox(dir)
            out.begin(m)
            assertTrue(out.append(m.id,ByteArray(1280){1}))
            assertTrue(out.append(m.id,ByteArray(1280){2}))
            val saved=assertNotNull(out.finish(m.id))
            val restored=PersistentVoiceOutbox(dir)
            assertEquals(saved,restored.pending().single())
            assertEquals(2560L,saved.pcmBytes)
            assertContentEquals(ByteArray(1280){1}+ByteArray(1280){2},restored.readPcm(m.id))
            assertFalse(restored.acknowledged(m.id,"incorrect"))
            assertTrue(restored.acknowledged(m.id,saved.sha256))
            assertTrue(restored.pending().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun interruptedDraftIsNotAutomaticallyQueued() {
        val dir=Files.createTempDirectory("voice-draft").toFile()
        try {
            val m=message()
            val first=PersistentVoiceOutbox(dir)
            first.begin(m)
            assertTrue(first.append(m.id,ByteArray(1280)))
            val restored=PersistentVoiceOutbox(dir)
            assertTrue(restored.pending().isEmpty())
            assertEquals(listOf(m.id),restored.interruptedDrafts())
            assertNotNull(restored.recoverInterrupted(m.id))
            assertEquals(m,restored.pending().single().message)
        } finally { dir.deleteRecursively() }
    }

    @Test fun boundsNeverEvictPendingAudio() {
        val dir=Files.createTempDirectory("voice-quota").toFile()
        try {
            val out=PersistentVoiceOutbox(dir,maxBytes=5000)
            val m=message()
            out.begin(m)
            assertTrue(out.append(m.id,ByteArray(1280)))
            assertFalse(out.append(m.id,ByteArray(5000)))
            out.finish(m.id)
            assertEquals(m,out.pending().single().message)
        } finally { dir.deleteRecursively() }
    }
    @Test fun interruptedDraftRequiresOriginalOwnerAndExplicitChoice() {
        val dir=Files.createTempDirectory("voice-recovery-owner").toFile()
        try {
            val m=message().copy(serverKey=DirectDeliveryApi.SERVER_KEY)
            val out=PersistentVoiceOutbox(dir)
            out.begin(m)
            assertTrue(out.append(m.id,ByteArray(1280){3}))
            val restored=PersistentVoiceOutbox(dir)
            assertFalse(restored.resolveInterrupted(m.id,"other",true))
            assertTrue(restored.pending().isEmpty())
            assertTrue(restored.resolveInterrupted(m.id,"device",true))
            assertEquals(m,restored.pending().single().message)
        } finally {dir.deleteRecursively()}
    }
}
