package com.github.devapro.pttdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.style.TextOverflow
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Query only memberships shown by the authorized selector. The server validates PINs and membership. */
@Composable
fun rememberTenantRxPresence(directory: ChannelDirectoryClient, settings: AppSettings,
    memberships: List<TenantAccess>): Map<TenantChannel, List<String>> {
    val ids = memberships.filter { !it.tenant.suspended && (it.mayMultiRx || it.tenant.id == settings.tenantId) }.map { it.tenant.id }.distinct().sorted()
    var result by remember(ids, settings.tenantId, settings.childMode) { mutableStateOf<Map<TenantChannel, List<String>>>(emptyMap()) }
    LaunchedEffect(directory, ids, settings.tenantId, settings.childMode) {
        if (settings.childMode || settings.tenantId == null) return@LaunchedEffect
        while (true) {
            val next = mutableMapOf<TenantChannel, List<String>>()
            for (id in ids) {
                try { directory.presence(settings.copy(tenantId = id)).forEach { (channel, names) -> next[TenantChannel(id, channel)] = names } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* absent means unavailable, not empty */ }
            }
            result = next
            delay(5_000)
        }
    }
    return result
}

@Composable
fun ChannelPresenceText(names: List<String>?) {
    Text(when {
        names == null -> stringResource(Res.string.rx_presence_unknown)
        names.isEmpty() -> stringResource(Res.string.rx_presence_empty)
        else -> stringResource(Res.string.rx_presence_names, names.joinToString(", "))
    }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3, overflow = TextOverflow.Ellipsis)
}
