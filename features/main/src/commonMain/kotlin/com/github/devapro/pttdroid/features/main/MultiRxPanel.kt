package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.domain.MultiRxState
import com.github.devapro.pttdroid.network.ChannelAccessIssue
import com.github.devapro.pttdroid.network.ChannelInfo
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MultiRxPanel(active: Int, selected: Set<Int>, catalog: List<ChannelInfo>,
    rx: MultiRxState, paused: Boolean, onConfigure: () -> Unit) {
    val channels = (selected.filter { id -> catalog.any { it.id == id && it.enabled } } + active).distinct().sorted()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().height(92.dp)) {
        TextButton(onClick = onConfigure, enabled = catalog.isNotEmpty(), modifier = Modifier.height(44.dp)) {
            Text(stringResource(Res.string.rx_channels, channels.joinToString(", ") { it.toString().padStart(2, '0') }),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val speaker = rx.current
        val label = speaker?.let {
            it.channel.toString().padStart(2, '0') +
                (if (it.channelName.isBlank()) "" else " – " + it.channelName) +
                (it.sender?.let { sender -> " · $sender" } ?: "")
        }
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
            Text(if (label == null) "" else stringResource(if (paused) Res.string.rx_paused else Res.string.rx_playing, label),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        val waiting = rx.waiting + if (paused && speaker != null) 1 else 0
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
            val detail = listOfNotNull(
                if (waiting > 0) stringResource(Res.string.rx_waiting, waiting) else null,
                if (rx.issues.isNotEmpty()) stringResource(Res.string.rx_attention) else null
            ).joinToString(" · ")
            Text(detail, color = if (rx.issues.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun MultiRxDialog(catalog: List<ChannelInfo>, active: Int, initial: Set<Int>, rx: MultiRxState,
    onDismiss: () -> Unit, onSave: (Set<Int>) -> Unit, onPin: (ChannelAccessIssue) -> Unit,
    presence: Map<Int, List<String>> = emptyMap()) {
    var selected by remember(initial, active) { mutableStateOf(initial + active) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.rx_configure)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(catalog.filter { it.enabled }.sortedBy { it.id }, key = { it.id }) { channel ->
                    val isTx = channel.id == active
                    val issue = rx.issues[channel.id]
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(checked = isTx || channel.id in selected, enabled = !isTx,
                            onCheckedChange = { checked -> selected = if (checked) selected + channel.id else selected - channel.id })
                        Column(Modifier.weight(1f)) {
                            Text(channel.label(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(when {
                                isTx -> "TX + RX"
                                issue != null -> stringResource(Res.string.rx_attention)
                                channel.id in rx.connected -> stringResource(Res.string.rx_connected)
                                channel.id in initial -> stringResource(Res.string.rx_connecting)
                                else -> ""
                            }, style = MaterialTheme.typography.labelSmall)
                            val names = if (channel.id in rx.connected) rx.listeners[channel.id] ?: presence[channel.id] else presence[channel.id]
                            com.github.devapro.pttdroid.ui.ChannelPresenceText(names)
                        }
                        if (issue != null && issue.code != "channel_disabled" && issue.code != "channel_pin_rate_limited") {
                            TextButton(onClick = { onPin(issue) }) { Text("PIN") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(if (selected == setOf(active)) emptySet() else selected) }) { Text(stringResource(Res.string.rx_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.family_cancel)) } },
    )
}
