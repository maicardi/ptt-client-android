package com.github.devapro.pttdroid.network

import kotlin.test.*

class TenantProfileTest {
    private val other = "35f6457c-61db-44a5-b335-ea7b414f07a1"
    @Test fun compound_selection_and_roundtrip() {
        val f = TenantChannel("family", 1)
        val a = TenantChannel(other, 1)
        val p = TenantProfile().select(f).select(a).copy(rx = setOf(f, a))
        assertEquals(a, p.active)
        assertEquals(2, p.rx.size)
        assertEquals(f, p.forTenant("family"))
        assertEquals(p, TenantProfile.decode(p.encode()))
    }
    @Test fun migration_preserves_compatible_channels_and_flags_unmapped() {
        val p = LegacyTenantMigration.plan(4, setOf(1, 21, 99))
        assertEquals(TenantChannel("family", 4), p.profile.active)
        assertEquals(setOf(TenantChannel("family", 1)), p.profile.rx)
        assertEquals(setOf(21, 99), p.unmapped)
        assertNull(LegacyTenantMigration.plan(21, emptySet()).profile.active)
    }
}
