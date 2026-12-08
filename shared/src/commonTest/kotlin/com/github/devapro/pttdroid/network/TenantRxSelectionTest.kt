package com.github.devapro.pttdroid.network

import kotlin.test.*

class TenantRxSelectionTest {
    private val other = "35f6457c-61db-44a5-b335-ea7b414f07a1"
    private val primary = TenantChannel("family", 2)
    private fun access(id: String, rx: Boolean, suspended: Boolean = false) =
        TenantAccess(TenantInfo(id, id, suspended = suspended), TenantRole.MEMBER, false, rx)
    @Test fun primaryAlwaysVisibleEvenWithoutPermissionOrCatalog() {
        val missing = tenantRxGroups(emptyList(), emptyMap(), primary).single().choices.single()
        assertTrue(missing.primary)
        assertEquals(primary, missing.key)
        val catalog = ChannelCatalog(1, listOf(ChannelInfo(1), ChannelInfo(2, "Main")))
        val group = tenantRxGroups(listOf(access("family", false)), mapOf("family" to catalog), primary).single()
        assertEquals(listOf(primary), group.choices.map { it.key })
        assertEquals("Main", group.choices.single().channel.name)
    }
    @Test fun extraChannelsRespectPermissionAndTenantIdentity() {
        val catalog = ChannelCatalog(1, listOf(ChannelInfo(1), ChannelInfo(2), ChannelInfo(3, enabled = false)))
        val groups = tenantRxGroups(listOf(access("family", true), access(other, true)),
            mapOf("family" to catalog, other to catalog), primary)
        assertEquals(4, groups.sumOf { it.choices.size })
        assertEquals(listOf(primary), groups.flatMap { it.choices }.filter { it.primary }.map { it.key })
        assertTrue(groups.flatMap { it.choices }.any { it.key == TenantChannel(other, 2) && !it.primary })
        assertEquals(1, tenantRxGroups(listOf(access("family", true), access(other, true, true)),
            mapOf("family" to catalog, other to catalog), primary).size)
    }
}
