package dev.pulse.kmp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Library status and manual rescan; scanning itself is automatic (docs/DECISIONS.md (g)). */
@Composable
fun ScannerScreen(
    viewModel: AppViewModel,
    onNavigateBack: () -> Unit,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(PulseTokens.Space2), verticalAlignment = Alignment.CenterVertically) {
            PulseIconButton(onClick = { onNavigateBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = viewModel.translate("back")) }
            Column {
                Text(viewModel.translate("scanMusic"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(viewModel.translate("autoScanDesc"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Column(Modifier.padding(PulseTokens.Space4), verticalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
            if (!hasAudioPermission) {
                Text(viewModel.translate("permissionNeeded"))
                PulseButton(onClick = { onRequestPermission() }) { Text(viewModel.translate("grantPermission")) }
            }

            Text(
                viewModel.translate("libraryCount", tracks.size),
                style = MaterialTheme.typography.bodyLarge,
            )

            when (val state = scanState) {
                is ScanState.Scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = pulsePalette.textSecondary, trackColor = pulsePalette.sliderTrack)
                    Text("  ${viewModel.translate("scanning")}")
                }
                is ScanState.Done -> Text(viewModel.translate("scanDone", state.total), color = pulsePalette.accentLight)
                is ScanState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
                ScanState.Idle -> {}
            }

            PulseButton(
                onClick = { viewModel.rescanLibrary() },
                enabled = hasAudioPermission && scanState !is ScanState.Scanning,
                modifier = Modifier.fillMaxWidth().testTag("scanner_rescan"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Text(" ${viewModel.translate("rescan")}")
            }
            PulseOutlinedButton(
                onClick = { viewModel.cleanupMissing() },
                // Without permission "gone" proves nothing, so cleanup stays disabled.
                enabled = hasAudioPermission && scanState !is ScanState.Scanning,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(viewModel.translate("cleanupMissing")) }

            Spacer(Modifier.height(PulseTokens.Space1))
            Text(
                viewModel.translate("autoScanHint"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PulseTokens.MiniPlayerClearance))
        }
    }
}
