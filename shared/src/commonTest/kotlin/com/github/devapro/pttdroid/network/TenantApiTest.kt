package com.github.devapro.pttdroid.network

import kotlin.test.*

class TenantApiTest {
    private val friends = "35f6457c-61db-44a5-b335-ea7b414f07a1"
    @Test fun same_channel_number_has_distinct_identity() {
        assertNotEquals(TenantChannel("family", 1), TenantChannel(friends, 1))
        assertFailsWith<IllegalArgumentException> { TenantChannel("family", 21) }
        assertFailsWith<IllegalArgumentException> { TenantChannel("../family", 1) }
    }
    @Test fun endpoint_never_embeds_credentials_and_scopes_channel() {
        val token = "secret-token"
        val api = TenantApi()
        val a = api.endpoint(TenantChannel("family", 1), token, "A & B", "0042")
        val b = api.endpoint(TenantChannel(friends, 1), token, "A & B", "0042")
        assertNotEquals(a.url, b.url)
        assertTrue(a.url.startsWith("wss://ptt.0lim.it/api/v3/tenants/family/channel/1?"))
        assertFalse(a.url.contains(token))
        assertFalse(a.url.contains("0042"))
        assertFalse(a.toString().contains(token))
        assertEquals(token, a.accessToken)
        assertFalse(TenantCredential("d", token).toString().contains(token))
        assertFalse(TenantAdminSession(token, 0).toString().contains(token))
        assertFalse(TenantInvite("i", token, 0).toString().contains(token))
    }
}
