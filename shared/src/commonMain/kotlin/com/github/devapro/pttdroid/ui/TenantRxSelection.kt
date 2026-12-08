package com.github.devapro.pttdroid.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.domain.MultiRxState
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource

/** Shared list for the radio dialog and settings; the primary is implicit and cannot be deselected. */
@Composable
fun TenantRxSelection(memberships: List<TenantAccess>, catalogs: Map<String, ChannelCatalog>,
    primary: TenantChannel, selected: Set<TenantChannel>, state: MultiRxState,
    onChange: (Set<TenantChannel>) -> Unit, onPin: (ChannelAccessIssue) -> Unit,
    presence: Map<TenantChannel, List<String>> = emptyMap()) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (memberships.isNotEmpty() && memberships.none { it.mayMultiRx && !it.tenant.suspended }) {
            Text(stringResource(Res.string.tenant_rx_no_permission), style = MaterialTheme.typography.bodySmall)
        }
        if (memberships.isEmpty()) Text(stringResource(Res.string.tenant_rx_loading), style = MaterialTheme.typography.bodySmall)
        tenantRxGroups(memberships, catalogs, primary).forEach { group ->
            Text(group.name.ifBlank { stringResource(Res.string.tenant_rx_primary_group) }, style = MaterialTheme.typography.titleMedium)
            if (group.loading) Text(stringResource(Res.string.tenant_rx_loading), style = MaterialTheme.typography.bodySmall)
            group.choices.forEach { choice ->
                val key = choice.key
                val isPrimary = choice.primary
                val issue = state.tenantIssues[key]
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isPrimary || key in selected, enabled = !isPrimary,
                        onCheckedChange = { checked ->
                            if (!isPrimary) onChange((if (checked) selected + key else selected - key) - primary)
                        })
                    Column(Modifier.weight(1f)) {
                        Text(choice.channel.label())
                        if (isPrimary) Text(stringResource(Res.string.tenant_rx_primary), style = MaterialTheme.typography.labelSmall)
                        else if (issue != null) Text(stringResource(Res.string.rx_attention), style = MaterialTheme.typography.labelSmall)
                        else if (key in state.tenantConnected) Text(stringResource(Res.string.rx_connected), style = MaterialTheme.typography.labelSmall)
                        val names = if (key in state.tenantConnected) state.tenantListeners[key] ?: presence[key] else presence[key]
                        ChannelPresenceText(names)
                    }
                    if (!isPrimary && issue?.code in setOf("channel_pin_required", "channel_pin_invalid")) {
                        TextButton(onClick = { issue?.let(onPin) }) { Text("PIN") }
                    }
                }
            }
        }
    }
}
