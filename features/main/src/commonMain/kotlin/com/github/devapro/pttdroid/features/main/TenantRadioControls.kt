package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.domain.MultiRxState
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.ui.TenantRxSelection
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun TenantSelector(memberships: List<TenantAccess>, active: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) { Text(memberships.firstOrNull { it.tenant.id == active }?.tenant?.name.orEmpty()) }
        DropdownMenu(open, { open = false }) {
            memberships.filterNot { it.tenant.suspended }.forEach { row ->
                DropdownMenuItem(text = { Text(row.tenant.name) }, onClick = { open = false; if (row.tenant.id != active) onSelect(row.tenant.id) })
            }
        }
    }
}

@Composable
internal fun TenantMultiRxPanel(selected: Set<TenantChannel>, state: MultiRxState, onConfigure: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(onClick = onConfigure) { Text(stringResource(Res.string.tenant_rx) + " · " + state.tenantConnected.size + "/" + selected.size) }
        state.current?.let { speaker -> Text(listOfNotNull(speaker.tenantName, speaker.channel.toString().padStart(2, '0'), speaker.sender).joinToString(" · "), style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun TenantMultiRxDialog(memberships: List<TenantAccess>, catalogs: Map<String, ChannelCatalog>, primary: TenantChannel,
    selected: Set<TenantChannel>, state: MultiRxState, onDismiss: () -> Unit, onSave: (Set<TenantChannel>) -> Unit, onPin: (ChannelAccessIssue) -> Unit,
    presence: Map<TenantChannel, List<String>> = emptyMap()) {
    var draft by remember(selected) { mutableStateOf(selected) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(Res.string.tenant_rx)) }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            TenantRxSelection(memberships, catalogs, primary, draft, state,
                onChange = { draft = it }, onPin = onPin, presence = presence)
        }
    }, confirmButton = { TextButton(onClick = { onSave(draft - primary) }) { Text(stringResource(Res.string.desktop_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.desktop_cancel)) } })
}
