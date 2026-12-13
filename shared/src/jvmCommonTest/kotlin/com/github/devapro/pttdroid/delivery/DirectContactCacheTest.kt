package com.github.devapro.pttdroid.delivery

import com.github.devapro.pttdroid.domain.DirectTarget
import java.nio.file.Files
import kotlin.test.*

class DirectContactCacheTest {
    @Test fun offlineRosterIsScopedToDeviceAndRetainsLimit() {
        val dir=Files.createTempDirectory("direct-roster").toFile()
        try {
            val file=dir.resolve("contacts.json")
            val cache=DirectContactCache(file)
            assertTrue(cache.write("phone",mapOf("family" to listOf(DirectTarget("family","Giulia"))),mapOf("family" to 600)))
            val restored=DirectContactCache(file)
            assertNull(restored.read("other"))
            val row=assertNotNull(restored.read("phone"))
            assertEquals(listOf("Giulia"),row.contacts["family"])
            assertEquals(600,row.maxSeconds["family"])
            val a="00000000-0000-0000-0000-000000000001"
            val b="00000000-0000-0000-0000-000000000002"
            assertTrue(cache.write("phone",mapOf("family" to listOf(DirectTarget("family","Marco",a),DirectTarget("family","Marco",b))),mapOf("family" to 600)))
            val identities=assertNotNull(restored.read("phone"))
            assertEquals(listOf("Marco","Marco"),identities.contacts["family"])
            assertEquals(listOf(a,b),identities.recipientIds["family"])
            assertTrue(cache.write("phone",emptyMap(),emptyMap()))
            assertTrue(assertNotNull(restored.read("phone")).contacts.isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
