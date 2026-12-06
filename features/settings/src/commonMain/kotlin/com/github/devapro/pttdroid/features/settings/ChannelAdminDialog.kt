package com.github.devapro.pttdroid.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.network.*
import com.github.devapro.pttdroid.shared.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private data class EditRow(val id:Int, val name:String, val enabled:Boolean, val existingPin:Boolean, val pin:String?=null)

@Composable internal fun ChannelAdminDialog(directory: ChannelDirectoryClient, settings: AppSettings, onDismiss: () -> Unit) {
    var catalog by remember { mutableStateOf<ChannelCatalog?>(null) }
    var rows by remember { mutableStateOf(emptyList<EditRow>()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    fun load() {
        if (busy || password.isBlank()) return
        val credential = password
        busy=true
        scope.launch {
        try {
            val c = directory.login(settings, credential)
            catalog=c
            rows=c.channels.sortedBy { it.id }.map { EditRow(it.id,it.name,it.enabled,it.requiresPin) }
            status=""
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status=e.message ?: "Server unavailable" }
        finally { busy=false }
        }
    }
    fun change(id:Int, action:(EditRow)->EditRow) { rows=rows.map { if(it.id==id) action(it) else it } }
    Dialog(onDismissRequest={ if(!busy) onDismiss() }, properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(modifier=Modifier.widthIn(max=850.dp).fillMaxWidth(.95f).fillMaxHeight(.9f), shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(20.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.channel_admin), style=MaterialTheme.typography.titleLarge)
                Text(stringResource(Res.string.channel_admin_hint), style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(password,{password=it}, label={Text(stringResource(Res.string.channel_admin_password))},
                    singleLine=true, enabled=!busy, visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password, imeAction=ImeAction.Done),
                    keyboardActions=KeyboardActions(onDone={if (catalog == null) load()}),
                    modifier=Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                        if (catalog == null && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                            if (event.type == KeyEventType.KeyDown) load()
                            true
                        } else false
                    })
                LaunchedEffect(catalog == null, busy) { if (catalog == null && !busy) focus.requestFocus() }
                if (status.isNotEmpty()) Text(status, style=MaterialTheme.typography.bodySmall)
                if (catalog == null) {
                    Button(enabled=!busy && password.isNotBlank(), onClick=::load) { Text(stringResource(Res.string.channel_admin_login)) }
                    TextButton(enabled=!busy,onClick=onDismiss){Text(stringResource(Res.string.family_cancel))}
                } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                    Text("N.",Modifier.width(38.dp))
                    Text(stringResource(Res.string.channel_name),Modifier.weight(1f))
                    Text("PIN",Modifier.width(150.dp))
                    Text(stringResource(Res.string.channel_enabled),Modifier.width(65.dp))
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    items(rows,key={it.id}) { row ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                            Text(row.id.toString().padStart(2,'0'),Modifier.width(30.dp))
                            OutlinedTextField(row.name,{v->change(row.id){it.copy(name=v.take(64))}},modifier=Modifier.weight(1f),singleLine=true,enabled=!busy)
                            Column(Modifier.width(145.dp)) {
                                OutlinedTextField(row.pin.orEmpty(),{v->change(row.id){it.copy(pin=v.filter{c->c in '0'..'9'}.take(4).ifEmpty{null})}},
                                    placeholder={Text(stringResource(if(row.existingPin && row.pin==null) Res.string.channel_pin_set else Res.string.channel_pin_new))},
                                    visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword),
                                    singleLine=true,enabled=!busy)
                                Row {
                                    TextButton(enabled=!busy,onClick={change(row.id){it.copy(pin="")}}) { Text(stringResource(Res.string.channel_pin_remove)) }
                                    if(row.pin!=null) TextButton(enabled=!busy,onClick={change(row.id){it.copy(pin=null)}}) { Text("↶") }
                                }
                            }
                            Checkbox(row.enabled,{v->change(row.id){it.copy(enabled=v)}},enabled=!busy)
                        }
                        HorizontalDivider()
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    TextButton(enabled=!busy,onClick=::load){Text(stringResource(Res.string.channel_reload))}
                    TextButton(enabled=!busy,onClick=onDismiss){Text(stringResource(Res.string.family_cancel))}
                    Button(enabled=!busy && catalog!=null && password.isNotBlank() && rows.all{it.pin==null || it.pin.isEmpty() || it.pin.length==4},
                        onClick={
                            val old=catalog ?: return@Button
                            val edits=rows.filter{r->val prior=old.channels.firstOrNull{it.id==r.id};r.pin!=null || prior?.name!=r.name || prior?.enabled!=r.enabled}
                                .map{ChannelEdit(it.id,it.name,it.enabled,it.pin)}
                            scope.launch{
                                busy=true
                                try {
                                    val saved=directory.save(settings,password,ChannelUpdate(old.revision,edits))
                                    catalog=saved; rows=saved.channels.map{EditRow(it.id,it.name,it.enabled,it.requiresPin)}; status="OK"
                                } catch(e:CancellationException){throw e}
                                catch(e:Exception){status=e.message?:"Save failed"}
                                finally{busy=false}
                            }
                        }){Text(stringResource(Res.string.channel_save))}
                }
                }
            }
        }
    }
}
