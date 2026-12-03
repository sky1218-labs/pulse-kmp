package dev.pulse.kmp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Library status. Scanning is automatic (docs/DECISIONS.md (g)): the
 * app queries MediaStore on launch, on return to the foreground, and
 * when MediaStore changes — the user never picks folders. This screen
 * only explains that, offers a manual rescan, and is the re-grant
 * entry point when the audio permission was denied.
 */
@Composable
fun ScannerScreen(
    vm: AppViewModel,
    goBack: () -> Unit,
    hasAudioPermission: Boolean,
    requestPermission: () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    val data by vm.data.collectAsStateWithLifecycle()
    val scanState by vm.scanState.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { haptics.tap(); goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
            Column {
                Text(vm.t("scanMusic"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(vm.t("autoScanDesc"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!hasAudioPermission) {
                Text(vm.t("permissionNeeded"))
                Button(onClick = { haptics.tap(); requestPermission() }) { Text(vm.t("grantPermission")) }
            }

            Text(
                vm.t("libraryCount", data.tracks.size),
                style = MaterialTheme.typography.bodyLarge,
            )

            when (val st = scanState) {
                is ScanState.Scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = pulsePalette.textSecondary, trackColor = pulsePalette.sliderTrack)
                    Text("  ${vm.t("scanning")}")
                }
                is ScanState.Done -> Text(vm.t("scanDone", st.total), color = MaterialTheme.colorScheme.primary)
                is ScanState.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                ScanState.Idle -> {}
            }

            Button(
                onClick = { haptics.tap(); vm.rescanLibrary() },
                enabled = hasAudioPermission && scanState !is ScanState.Scanning,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Text(" ${vm.t("rescan")}")
            }
            OutlinedButton(
                onClick = {
                    haptics.tap()
                    val n = vm.cleanupMissing()
                    vm.showToast(vm.t("cleanupDone", n))
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(vm.t("cleanupMissing")) }

            Spacer(Modifier.height(4.dp))
            Text(
                vm.t("autoScanHint"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
