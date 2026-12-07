package com.github.devapro.pttdroid.features.main

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.devapro.pttdroid.shared.resources.*
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.jetbrains.compose.resources.stringResource

internal actual val inviteWizardAvailable = true
@Composable
internal actual fun InviteScanButton(enabled: Boolean, onCode: (String) -> Unit) {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(onCode) }
    val prompt = stringResource(Res.string.invite_scan)
    OutlinedButton(enabled = enabled, modifier = Modifier.fillMaxWidth(), onClick = {
        launcher.launch(ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt(prompt)
            setBeepEnabled(false)
            setBarcodeImageEnabled(false)
            setOrientationLocked(false)
        })
    }) { Text(prompt) }
}
