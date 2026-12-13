package com.github.devapro.pttdroid.network

import kotlin.test.*

class InviteQrTest {
    @Test fun shortInvitesNormalizeAndRoundTrip() {
        assertEquals("K7MR9X4T", normalizeShortInvite("k7mr-9x4t"))
        assertTrue(validInviteCode("K7MR9X4T"))
        assertFalse(validInviteCode("O7MR9X4T"))
        val code = "K7MR9X4T"
        val matrix = assertNotNull(InviteQr.encode(code))
        val scale = 8
        val size = matrix.size * scale
        val pixels = IntArray(size * size) { i -> if (matrix[(i % size) / scale, (i / size) / scale]) 0xff000000.toInt() else 0xffffffff.toInt() }
        assertEquals(code, InviteQr.decode(pixels, size, size))
    }
    @Test fun invitation_round_trips() {
        val code = "Ab_-0123456789".repeat(4).take(43)
        val matrix = assertNotNull(InviteQr.encode(code))
        val scale = 8
        val size = matrix.size * scale
        val pixels = IntArray(size * size) { i -> if (matrix[(i % size) / scale, (i / size) / scale]) 0xff000000.toInt() else 0xffffffff.toInt() }
        assertEquals(code, InviteQr.decode(pixels, size, size))
        assertNull(InviteQr.encode("https://example.com"))
    }
}
