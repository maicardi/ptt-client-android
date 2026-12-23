package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.domain.*
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.delay
import kotlin.time.Clock

@Composable
private fun phonePhaseLabel(phone:PhoneState):String=stringResource(when(phone.phase){
    PhonePhase.IDLE -> Res.string.phone_ready
    PhonePhase.DIALING -> Res.string.phone_dialing
    PhonePhase.RINGING -> Res.string.phone_incoming
    PhonePhase.CONNECTING -> Res.string.phone_connecting
    PhonePhase.CONNECTED -> Res.string.phone_connected
    PhonePhase.RECONNECTING -> Res.string.phone_reconnecting
    PhonePhase.ENDING -> Res.string.phone_ending
})
@Composable
private fun phoneReason(reason:String):String=stringResource(when(reason){
    "busy" -> Res.string.phone_busy
    "unavailable" -> Res.string.phone_unavailable
    "timeout" -> Res.string.phone_timeout
    "declined" -> Res.string.phone_declined
    "answered_elsewhere" -> Res.string.phone_elsewhere
    "disconnected" -> Res.string.phone_disconnected
    "media" -> Res.string.phone_media_error
    "access" -> Res.string.phone_unavailable
    else -> Res.string.phone_ended
})
@Composable
fun PhoneDialPanel(modifier:Modifier,target:DirectTarget?,phone:PhoneState,available:Boolean,controller:PttController,choose:()->Unit){
    var showLog by remember { mutableStateOf(false) }
    val entries by controller.phoneEntries.collectAsState(initial=emptyList())
    val tenant=target?.tenantId
    if(showLog && tenant!=null){
        val rows=entries.filter{it.tenant==tenant}
        AlertDialog(onDismissRequest={showLog=false},title={Text(stringResource(Res.string.phone_log))},text={
            Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                if(rows.isEmpty())Text(stringResource(Res.string.phone_log_empty))
                rows.forEach{row->
                    Text(row.peer,style=MaterialTheme.typography.titleMedium)
                    Text(stringResource(if(row.incoming)Res.string.phone_log_incoming else Res.string.phone_log_outgoing)+" · "+phoneReason(row.reason))
                    val seconds=((row.endedAt-(row.connectedAt ?: row.endedAt))/1000).coerceAtLeast(0)
                    Text(kotlin.time.Instant.fromEpochMilliseconds(row.startedAt).toString()+" · "+(seconds/60)+":"+(seconds%60).toString().padStart(2,'0'))
                    HorizontalDivider()
                }
            }
        },confirmButton={TextButton(onClick={showLog=false}){Text(stringResource(Res.string.phone_log_close))}},dismissButton={TextButton(onClick={controller.clearPhoneLog(tenant)}){Text(stringResource(Res.string.phone_log_clear))}})
    }
    Column(modifier.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
        Text(target?.nickname ?: stringResource(Res.string.phone_select),style=MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick=choose,enabled=!phone.busy && available){Text(stringResource(Res.string.phone_select))}
        Button(onClick=controller::dialPhone,enabled=target!=null && available && !phone.busy,modifier=Modifier.heightIn(min=56.dp)){Text(stringResource(Res.string.phone_dial))}
        OutlinedButton(onClick={showLog=true},enabled=!phone.busy && tenant!=null){Text(stringResource(Res.string.phone_log))}
        if(!available)Text(stringResource(Res.string.phone_unavailable),style=MaterialTheme.typography.bodySmall)
        if(!phone.busy)phone.reason?.let { Text(phoneReason(it),style=MaterialTheme.typography.bodyMedium) }
    }
}
@Composable
fun PhoneCallDialog(phone:PhoneState,controller:PttController,micGranted:Boolean){
    if(!phone.busy)return
    var showDiagnostics by remember(phone.id){mutableStateOf(false)}
    val diagnostics by controller.phoneDiagnostics.collectAsState()
    val clipboard=LocalClipboardManager.current
    var seconds by remember(phone.id,phone.connectedAt){mutableStateOf(0L)}
    LaunchedEffect(phone.connectedAt){
        val start=phone.connectedAt ?: return@LaunchedEffect
        while(true){seconds=((Clock.System.now().toEpochMilliseconds()-start)/1000).coerceAtLeast(0);delay(500)}
    }
    AlertDialog(
        onDismissRequest={},
        title={Text(phone.peer)},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(phonePhaseLabel(phone),style=MaterialTheme.typography.titleMedium)
            if(phone.connectedAt!=null)Text("${seconds/60}:${(seconds%60).toString().padStart(2,'0')}")
            Text(stringResource(Res.string.phone_radio_paused),style=MaterialTheme.typography.bodySmall)
            if(phone.phase in setOf(PhonePhase.CONNECTED,PhonePhase.RECONNECTING)){
                TextButton(onClick={showDiagnostics=!showDiagnostics}){Text(stringResource(Res.string.phone_diagnostics)+(if(showDiagnostics) " −" else " +"))}
                if(showDiagnostics){
                    fun metric(v:Double?,unit:String)=v?.let{ "${kotlin.math.round(it*10)/10} $unit" } ?: "—"
                    val report=listOf("RTT: "+metric(diagnostics.rttMs,"ms"),"Jitter: "+metric(diagnostics.jitterMs,"ms"),"Jitter buffer: "+metric(diagnostics.bufferMs,"ms"),stringResource(Res.string.phone_packet_loss)+": "+metric(diagnostics.lossPercent,"%"),"Codec: "+(diagnostics.codec ?: "—"),"Transport: "+(diagnostics.transport ?: "—"),"ICE: "+(diagnostics.path ?: "—")).joinToString("\n")
                    Text(report,style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={clipboard.setText(AnnotatedString(report))}){Text(stringResource(Res.string.phone_copy_diagnostics))}
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(onClick=controller::togglePhoneMute){Text(stringResource(if(phone.muted)Res.string.phone_unmute else Res.string.phone_mute))}
                    if(canRouteAudioOutput)OutlinedButton(onClick=controller::togglePhoneSpeaker){Text(stringResource(if(phone.speaker)Res.string.phone_earpiece else Res.string.phone_speaker))}
                }
            }
        }},
        confirmButton={
            if(phone.phase==PhonePhase.RINGING)Button(onClick={controller.acceptPhone(phone.id)},enabled=micGranted){Text(stringResource(Res.string.phone_answer))}
            else Button(onClick={controller.endPhone(phone.id)},enabled=phone.phase!=PhonePhase.ENDING,colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)){Text(stringResource(Res.string.phone_hangup))}
        },
        dismissButton={if(phone.phase==PhonePhase.RINGING)TextButton(onClick={controller.endPhone(phone.id)}){Text(stringResource(Res.string.phone_decline))}},
    )
}
