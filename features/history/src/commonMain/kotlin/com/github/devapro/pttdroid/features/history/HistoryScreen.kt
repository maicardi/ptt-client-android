package com.github.devapro.pttdroid.features.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.github.devapro.pttdroid.shared.resources.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.features.api.history.HistoryAction
import com.github.devapro.pttdroid.features.api.history.HistoryState
import com.github.devapro.pttdroid.history.VoiceRecord
import com.github.devapro.pttdroid.shared.resources.Res
import com.github.devapro.pttdroid.shared.resources.cd_back
import com.github.devapro.pttdroid.shared.resources.cd_delete_record
import com.github.devapro.pttdroid.shared.resources.cd_play_record
import com.github.devapro.pttdroid.shared.resources.cd_stop_record
import com.github.devapro.pttdroid.shared.resources.ic_arrow_back
import com.github.devapro.pttdroid.shared.resources.ic_delete
import com.github.devapro.pttdroid.shared.resources.ic_play
import com.github.devapro.pttdroid.shared.resources.ic_stop
import com.github.devapro.pttdroid.shared.resources.history
import com.github.devapro.pttdroid.shared.resources.history_empty
import com.github.devapro.pttdroid.shared.resources.history_unknown_sender
import com.github.devapro.pttdroid.shared.resources.history_unheard
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Records received while the app was in the background, newest first.
 *
 * The whole screen is a list of `VoiceRecord`s mirrored into [HistoryState] — it reads nothing
 * from repositories and writes nothing to them; every tap goes out as a [HistoryAction] like
 * everywhere else in the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    state: HistoryState,
    onAction: (HistoryAction) -> Unit,
    modifier: Modifier = Modifier,
    onResolveInterrupted: ((String,Boolean)->Unit)?=null,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.history)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                navigationIcon = {
                    IconButton(onClick = { onAction(HistoryAction.Close) }) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_arrow_back),
                            contentDescription = stringResource(Res.string.cd_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        run {
            var direction by remember { mutableStateOf("IN") }
            var query by remember { mutableStateOf("") }
            var confirmation by remember { mutableStateOf<Pair<String,Boolean>?>(null) }
            confirmation?.let { (id,send) -> AlertDialog(onDismissRequest={confirmation=null},title={Text(stringResource(if(send) Res.string.history_recover_send else Res.string.history_discard_draft))},text={Text(stringResource(if(send) Res.string.history_recover_warning else Res.string.history_discard_warning))},confirmButton={TextButton(onClick={confirmation=null;onResolveInterrupted?.invoke(id,send)}){Text(stringResource(if(send) Res.string.history_recover_send else Res.string.history_discard_draft))}},dismissButton={TextButton(onClick={confirmation=null}){Text(stringResource(Res.string.direct_close))}}) }
            fun matches(vararg parts:String?)=query.isBlank() || parts.filterNotNull().joinToString(" ").contains(query.trim(),ignoreCase=true)
            val visible=state.records.filter { r -> ((r.delivery?.direction ?: "IN")==direction) &&
                matches(r.tenantId,r.channel?.toString(),r.senderName,r.delivery?.destination) }
            val pending=state.pending.filter { (direction=="PENDING" && !it.interrupted || direction=="INTERRUPTED" && it.interrupted) && matches(it.tenantId,it.destination,it.kind) }
            val today = rememberToday()
            val timeZone = TimeZone.currentSystemDefault()
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                item {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            listOf("IN" to Res.string.history_received,"OUT" to Res.string.history_sent,"PENDING" to Res.string.history_pending_section,"INTERRUPTED" to Res.string.history_interrupted_section).take(2).forEach { (key,label) ->
                                FilterChip(selected=direction==key,onClick={direction=key},label={Text(stringResource(label))})
                            }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            listOf("PENDING" to Res.string.history_pending_section,"INTERRUPTED" to Res.string.history_interrupted_section).forEach { (key,label) ->
                                FilterChip(selected=direction==key,onClick={direction=key},label={Text(stringResource(label))})
                            }
                        }
                        OutlinedTextField(value=query,onValueChange={query=it},singleLine=true,label={Text(stringResource(Res.string.history_filter))},modifier=Modifier.fillMaxWidth())
                    }
                }
                items(pending,key={"pending-"+it.id}) { item ->
                    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)) {
                        Text(stringResource(Res.string.history_pending_to,item.destination),style=MaterialTheme.typography.titleMedium)
                        Text(item.tenantId+" · "+stringResource(if(item.interrupted) Res.string.history_interrupted else if(item.attention) Res.string.history_attention else Res.string.history_pending),color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(item.interrupted && onResolveInterrupted!=null) Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick={confirmation=item.id to true},enabled=item.pcmBytes>=2){Text(stringResource(Res.string.history_recover_send))}
                            TextButton(onClick={confirmation=item.id to false}){Text(stringResource(Res.string.history_discard_draft),color=MaterialTheme.colorScheme.error)}
                        }
                    }
                    HorizontalDivider()
                }
                if(visible.isEmpty() && pending.isEmpty()) item { Text(stringResource(Res.string.history_empty),Modifier.padding(16.dp)) }
                items(visible, key = { it.id }) { record ->
                    HistoryRow(
                        record = record,
                        isPlaying = state.playingId == record.id,
                        stamp = formatStamp(record, timeZone, today),
                        onAction = onAction,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(
    record: VoiceRecord,
    isPlaying: Boolean,
    stamp: String,
    onAction: (HistoryAction) -> Unit,
) {
    var details by remember(record.id) { mutableStateOf(false) }
    val receipt=record.receipt
    if(details && receipt!=null) AlertDialog(onDismissRequest={details=false},title={Text(stringResource(Res.string.history_receipts))},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            receipt.slots.forEach { slot ->
                Text(when(slot.slot){"MOBILE"->stringResource(Res.string.history_mobile);"DESKTOP"->stringResource(Res.string.history_desktop);else->slot.slot.removePrefix("device:")},style=MaterialTheme.typography.titleSmall)
                slot.deliveredBy?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
                Text(stringResource(if(slot.listenedAt!=null) Res.string.history_played_confirmed else if(slot.deliveredAt!=null) Res.string.history_delivered else if(Clock.System.now().toEpochMilliseconds()>=receipt.expiresAt) Res.string.history_expired else Res.string.history_pending))
                Spacer(Modifier.height(6.dp))
            }
        }},confirmButton={TextButton(onClick={details=false}){Text(stringResource(Res.string.direct_close))}})
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                onAction(
                    if (isPlaying) HistoryAction.StopRecordPlayback
                    else HistoryAction.PlayRecord(record.id),
                )
            },
        ) {
            Icon(
                painter = painterResource(if (isPlaying) Res.drawable.ic_stop else Res.drawable.ic_play),
                contentDescription = stringResource(
                    if (isPlaying) Res.string.cd_stop_record else Res.string.cd_play_record,
                ),
                tint = if (isPlaying) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = record.delivery?.takeIf { it.direction=="OUT" }?.let { stringResource(Res.string.history_sent_to,it.destination) } ?: stringResource(Res.string.history_from,record.senderName ?: stringResource(Res.string.history_unknown_sender)),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            record.delivery?.let { d ->
                Text(listOfNotNull(record.tenantId,if(d.kind=="GROUP") stringResource(Res.string.history_group_channel,d.destination) else stringResource(Res.string.direct_mode)).joinToString(" · "),style=MaterialTheme.typography.labelSmall)
                if(d.direction=="OUT") {
                    if(receipt==null) Text(stringResource(Res.string.history_server_accepted),style=MaterialTheme.typography.labelMedium)
                    else if(receipt.slots.isEmpty()) Text(stringResource(Res.string.history_no_recipients),style=MaterialTheme.typography.labelMedium)
                    else {
                        val delivered=receipt.slots.count { it.deliveredAt!=null }
                        val listened=receipt.slots.count { it.listenedAt!=null }
                        val total=receipt.slots.size
                        val expired=Clock.System.now().toEpochMilliseconds()>=receipt.expiresAt
                        val status=when {
                            d.kind=="GROUP" -> stringResource(Res.string.history_group_counts,delivered,total,listened,total)
                            listened==total -> stringResource(Res.string.history_played_confirmed)
                            delivered==total -> stringResource(Res.string.history_delivered)
                            expired -> stringResource(Res.string.history_expired)
                            delivered>0 -> stringResource(Res.string.history_partial_delivery)
                            else -> stringResource(Res.string.history_server_accepted)
                        }
                        Text(status,style=MaterialTheme.typography.labelMedium,color=when {
                            listened==total -> androidx.compose.ui.graphics.Color(0xFF16803C)
                            expired && delivered<total -> MaterialTheme.colorScheme.error
                            delivered<total -> androidx.compose.ui.graphics.Color(0xFFB36B00)
                            else -> MaterialTheme.colorScheme.primary
                        })
                        if(receipt.slots.size>1) TextButton(onClick={details=!details}){Text(stringResource(Res.string.history_receipts))}
                    }
                }
            }
            if (record.unheard) Text(stringResource(Res.string.history_unheard),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$stamp · ${formatDuration(record.durationMs)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onAction(HistoryAction.DeleteRecord(record.id)) }) {
            Icon(
                painter = painterResource(Res.drawable.ic_delete),
                contentDescription = stringResource(Res.string.cd_delete_record),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
    }
}

private fun rememberToday(): LocalDate =
    Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

/** Today → "14:05"; this year → "22.09 14:05"; older → "03.05.2024 14:05". */
private fun formatStamp(record: VoiceRecord, timeZone: TimeZone, today: LocalDate): String {
    val moment = Instant.fromEpochMilliseconds(record.startedAtMs)
        .toLocalDateTime(timeZone)
    val time = "${pad(moment.hour, 2)}:${pad(moment.minute, 2)}"
    val date = moment.date
    return when {
        date == today -> time
        date.year == today.year ->
            "${pad(date.monthNumber, 2)}.${pad(date.dayOfMonth, 2)} $time"
        else ->
            "${pad(date.monthNumber, 2)}.${pad(date.dayOfMonth, 2)}.${pad(date.year, 4)} $time"
    }
}

/**
 * `mm:ss` for a record's duration, rounded to the **nearest second** (half rounds up).
 *
 * Rounding, not truncation, is the fix for the 2-minute cap reading "1:59": a capped record is
 * a whole number of 40 ms wire frames ([BackgroundRecordCapture] caps at frame granularity), and
 * the last frame can leave `durationMs` a few hundred ms under 120 000 (e.g. 119 960), which
 * truncation rendered one second short of the truth. Rounding to the nearest second also means
 * sub-second records round the same way everywhere: 0.4 s → "0:00", 0.5 s → "0:01" (half up).
 *
 * `internal` for the commonTest contract pinned in `HistoryDurationFormatTest`.
 */
internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs + 500) / 1000
    return "${totalSeconds / 60}:${pad(totalSeconds % 60, 2)}"
}

/**
 * Zero-padded decimal — the hand-rolled form of `%02d`/`%04d`.
 *
 * `String.format` has no commonMain implementation (`java.util.Formatter` is JVM-only), which is
 * the same gap `data/settings/CertificatePin.kt` documents for `%02X`; here it was not cosmetic —
 * those four calls were the only thing keeping `:features:history`'s iOS compilation from
 * resolving, so the stamps are padded explicitly and render identically on all three targets.
 */
private fun pad(value: Number, width: Int): String = value.toString().padStart(width, '0')
