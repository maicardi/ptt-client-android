package com.github.devapro.pttdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import com.github.devapro.pttdroid.shared.generated.AppVersion
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch

// Change with each feature release, not with CI build numbers.
private const val RELEASE_VERSION = "2.3.0"
private const val NOTES_VERSION = "2.3.0-final"

@Composable
fun ReleaseNotesOnLaunch(repository: SettingsRepository, enabled: Boolean) {
    val seen by repository.lastReleaseNotes.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var dismissed by remember { mutableStateOf(false) }
    if (!enabled || dismissed || seen == null || seen == NOTES_VERSION || AppVersion.NAME != RELEASE_VERSION) return
    ReleaseNotesDialog {
        dismissed = true
        scope.launch { repository.markReleaseNotes(NOTES_VERSION) }
    }
}

@Composable
fun ReleaseNotesButton() {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(Res.string.release_notes_title)) }
    if (open) ReleaseNotesDialog { open = false }
}

@Composable
private fun ReleaseNotesDialog(onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.release_notes_title) + " · " + RELEASE_VERSION) },
        text = {
            Column(modifier=Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("• " + stringResource(Res.string.release_notes_reliable_group))
                Text("• " + stringResource(Res.string.release_notes_direct_radio))
                Text("• " + stringResource(Res.string.release_notes_offline_tx))
                Text("• " + stringResource(Res.string.release_notes_delivery_history))
                Text("• " + stringResource(Res.string.release_notes_reliable_dnd))
                Text("• " + stringResource(Res.string.release_notes_reliable_child))
                Text("• " + stringResource(Res.string.release_notes_final_audio))
                Text("• " + stringResource(Res.string.release_notes_final_presence))
                Text("• " + stringResource(Res.string.release_notes_final_recovery))
                Text("• " + stringResource(Res.string.release_notes_reliable_requires_server))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(Res.string.release_notes_continue)) } })
}
