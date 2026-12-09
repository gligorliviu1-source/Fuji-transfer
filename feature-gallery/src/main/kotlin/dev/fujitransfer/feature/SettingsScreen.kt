package dev.fujitransfer.feature

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.fujitransfer.data.prefs.SubfolderMode
import dev.fujitransfer.data.prefs.ThemeMode
import java.io.File

@Composable
fun SettingsScreen(
    viewModel: FujiTransferViewModel,
    onExportDiagnostics: (File) -> Unit,
) {
    val prefs by viewModel.preferences.collectAsState()
    val importChoice by viewModel.importChoice.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Appearance", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        if (prefs.themeMode == mode) {
                            Button(onClick = {}) { Text(mode.label) }
                        } else {
                            OutlinedButton(onClick = { viewModel.setThemeMode(mode) }) { Text(mode.label) }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dynamic color (Material You)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Match wallpaper colors on Android 12+.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = prefs.dynamicColor,
                            onCheckedChange = { viewModel.setDynamicColor(it) },
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Import Organization", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "Subfolder layout under DCIM/FujiTransfer (or Movies/FujiTransfer)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubfolderMode.entries.forEach { mode ->
                        if (prefs.subfolderMode == mode) {
                            Button(onClick = {}) { Text(mode.label) }
                        } else {
                            OutlinedButton(onClick = { viewModel.setSubfolderMode(mode) }) { Text(mode.label) }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Skip duplicate imports", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Avoid re-downloading files already recorded for the same camera profile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = prefs.skipDuplicates,
                    onCheckedChange = { viewModel.setSkipDuplicates(it) },
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Default Pair Import Mode", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PairImportChoice.entries.forEach { choice ->
                        if (importChoice == choice) {
                            Button(onClick = {}) { Text(choice.label) }
                        } else {
                            OutlinedButton(onClick = { viewModel.setImportChoice(choice) }) { Text(choice.label) }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Safety & Diagnostics", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Read-only PTP/GATT firewalls are always active. Camera files cannot be modified or deleted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onExportDiagnostics(viewModel.diagnosticsFile()) }) {
                        Text("Export Redacted Logs")
                    }
                    OutlinedButton(onClick = { viewModel.clearThumbnailCache() }) {
                        Text("Clear Cache")
                    }
                }
            }
        }
    }
}
