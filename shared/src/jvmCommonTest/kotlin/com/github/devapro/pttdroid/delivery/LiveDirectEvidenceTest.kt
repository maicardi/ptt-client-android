package com.github.devapro.pttdroid.delivery

import kotlin.test.*

class LiveDirectEvidenceTest {
    @Test fun evidenceIsScopedToRecipientAndExactBytes() {
        val cache=LiveDirectEvidence()
        val d=IncomingDelivery("id","MOBILE",1000,"hash",1280,"sender","Marco","DIRECT")
        val m=StagedDelivery("family","phone",d)
        assertFalse(cache.matches(m))
        cache.remember("family","phone","id","MOBILE","sender","hash",1280)
        assertTrue(cache.matches(m))
        assertFalse(cache.matches(m.copy(tenant="other")))
        assertFalse(cache.matches(m.copy(deviceId="other")))
        assertFalse(cache.matches(m.copy(delivery=d.copy(sha256="different"))))
        assertFalse(cache.matches(m.copy(delivery=d.copy(bytes=2560))))
        assertFalse(cache.matches(m.copy(delivery=d.copy(slot="DESKTOP"))))
    }
}
