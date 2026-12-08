package com.github.devapro.pttdroid.network

/** The primary channel is always represented, independently of extra-RX permission or catalog loading. */
data class TenantRxChoice(val key: TenantChannel, val channel: ChannelInfo, val primary: Boolean)
data class TenantRxGroup(val id: String, val name: String, val choices: List<TenantRxChoice>, val loading: Boolean)

fun tenantRxGroups(memberships: List<TenantAccess>, catalogs: Map<String, ChannelCatalog>, primary: TenantChannel): List<TenantRxGroup> {
    val allowed = memberships.filter { !it.tenant.suspended && (it.mayMultiRx || it.tenant.id == primary.tenantId) }
    val ids = (listOf(primary.tenantId) + allowed.map { it.tenant.id }).distinct()
    return ids.map { id ->
        val access = allowed.firstOrNull { it.tenant.id == id }
        val catalog = catalogs[id]
        val choices = catalog?.channels.orEmpty()
            .filter { it.enabled && access?.mayMultiRx == true || (id == primary.tenantId && it.id == primary.channel) }
            .map { channel -> TenantRxChoice(TenantChannel(id, channel.id), channel, id == primary.tenantId && channel.id == primary.channel) }
            .toMutableList()
        if (id == primary.tenantId && choices.none { it.primary }) {
            choices.add(TenantRxChoice(primary, ChannelInfo(primary.channel), true))
        }
        TenantRxGroup(id, access?.tenant?.name.orEmpty(), choices.sortedBy { it.key.channel }, access?.mayMultiRx == true && catalog == null)
    }
}
