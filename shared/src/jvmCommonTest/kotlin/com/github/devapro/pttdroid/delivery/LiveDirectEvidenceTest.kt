package com.github.devapro.pttdroid.delivery

import kotlin.test.*
import java.nio.file.Files

class LiveDirectEvidenceTest {
    private val hash="a".repeat(64)
    @Test fun evidenceIsScopedToRecipientAndExactBytes() {
        val cache=LiveDirectEvidence()
        val d=IncomingDelivery("id","MOBILE",1000,hash,1280,"sender","Marco","DIRECT")
        val m=StagedDelivery("family","phone",d)
        assertFalse(cache.matches(m))
        cache.begin("family","phone","id","MOBILE","sender")
        assertTrue(cache.inProgress(m))
        assertFalse(cache.inProgress(m.copy(deviceId="other")))
        cache.remember("family","phone","id","MOBILE","sender",hash,1280)
        cache.end("family","phone","id","MOBILE","sender")
        assertFalse(cache.inProgress(m))
        assertTrue(cache.matches(m))
        assertFalse(cache.matches(m.copy(tenant="other")))
        assertFalse(cache.matches(m.copy(deviceId="other")))
        assertFalse(cache.matches(m.copy(delivery=d.copy(sha256="b".repeat(64)))))
        assertFalse(cache.matches(m.copy(delivery=d.copy(bytes=2560))))
        assertFalse(cache.matches(m.copy(delivery=d.copy(slot="DESKTOP"))))
    }

    @Test fun completeEvidenceSurvivesRestartButActiveAndCorruptProofDoNot() {
        val dir=Files.createTempDirectory("live-proof").toFile()
        try {
            var now=1000L
            val file=dir.resolve("proof.json")
            val d=IncomingDelivery("id","MOBILE",1000,hash,1280,"sender","Marco","DIRECT")
            val m=StagedDelivery("family","phone",d)
            val first=LiveDirectEvidence(file){now}
            first.begin("family","phone","id","MOBILE","sender")
            assertFalse(LiveDirectEvidence(file){now}.matches(m))
            first.remember("family","phone","id","MOBILE","sender",hash,1280)
            val restored=LiveDirectEvidence(file){now}
            assertTrue(restored.matches(m));assertFalse(restored.inProgress(m))
            now+=31L*86400000
            assertFalse(LiveDirectEvidence(file){now}.matches(m))
            file.writeText("invalid")
            assertFalse(LiveDirectEvidence(file){1000}.matches(m))
        } finally {dir.deleteRecursively()}
    }
}
