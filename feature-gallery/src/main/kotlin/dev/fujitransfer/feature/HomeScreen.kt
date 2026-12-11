package dev.fujitransfer.feature

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.fujitransfer.core.protocol.ble.BleAdvertisement
import dev.fujitransfer.core.protocol.profile.LegacyWifiStrategy
import dev.fujitransfer.data.ConnectionState

@Composable
fun HomeScreen(
    viewModel: FujiTransferViewModel,
    onRequestBlePermissions: () -> Unit,
    hasBlePermissions: () -> Boolean,
    onOpenGallery: () -> Unit,
) {
    val connection by viewModel.connectionState.collectAsState()
    val saved by viewModel.savedProfiles.collectAsState()
    val discovered by viewModel.discoveredCameras.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val legacyStrategy by viewModel.legacyWifiStrategy.collectAsState()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "FujiTransfer",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Read-only camera access over BLE + Wi-Fi & USB-C PTP",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            ConnectionStatusCard(
                connection = connection,
                onDisconnect = { viewModel.disconnect() },
                onOpenGallery = onOpenGallery,
            )
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.BluetoothSearching, contentDescription = null)
                        Text("Bluetooth + Wi-Fi Pairing", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Put your camera into Bluetooth Pairing Registration (or turn it on with Bluetooth standby enabled) and scan.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (!hasBlePermissions()) {
                                    onRequestBlePermissions()
                                } else if (isScanning) {
                                    viewModel.stopBleScan()
                                } else {
                                    viewModel.startBleScan()
                                }
                            },
                        ) {
                            Text(if (isScanning) "Stop Scan" else "Scan for Camera")
                        }
                        if (isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        }
                    }
                }
            }
        }

        if (discovered.isNotEmpty()) {
            item {
                Text("Discovered Cameras", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            items(discovered, key = { it.address }) { cam ->
                val profileLabel = when (val adv = cam.advertisement) {
                    is BleAdvertisement.Secure -> "Secure BLE (1.30+)"
                    is BleAdvertisement.Basic -> if (adv.isStandby) "Basic BLE (Standby)" else "Basic BLE"
                    null -> "Fujifilm BLE"
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cam.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "$profileLabel • ${cam.rssi} dBm",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(onClick = { viewModel.connectBleCamera(cam) }) {
                            Text("Connect")
                        }
                    }
                }
            }
        }

        if (saved.isNotEmpty()) {
            item {
                Text("Saved Cameras", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            items(saved, key = { it.profileKey }) { profile ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (profile.bleAddress != null) "BLE (${profile.bleProfileKind})" else "USB-C Profile",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (profile.bleAddress != null) {
                            OutlinedButton(
                                onClick = {
                                    if (!hasBlePermissions()) onRequestBlePermissions()
                                    else viewModel.connectSavedProfile(profile)
                                },
                            ) {
                                Text("Wake & Connect")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Wifi, contentDescription = null)
                        Text("Direct Wi-Fi (No BLE)", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Start Wireless Communication on the camera, join its FUJIFILM Wi-Fi in Android Settings, then connect directly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LegacyWifiStrategy.entries.forEach { mode ->
                            FilterChip(
                                selected = legacyStrategy == mode,
                                onClick = { viewModel.setLegacyWifiStrategy(mode) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                    OutlinedButton(onClick = { viewModel.connectDirectWifi() }) {
                        Text("Connect to 192.168.0.1")
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Default.Usb, contentDescription = null)
                    Column {
                        Text("USB-C Direct Transfer", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Set camera USB Mode to USB CARD READER and plug in an OTG data cable for fast RAF & MOV imports.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    connection: ConnectionState,
    onDisconnect: () -> Unit,
    onOpenGallery: () -> Unit,
) {
    when (connection) {
        ConnectionState.Disconnected -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null)
                    Text("No camera connected", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        is ConnectionState.Connecting -> {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Column {
                            Text("Connecting (${connection.transport.name})", fontWeight = FontWeight.SemiBold)
                            Text(connection.stage, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedButton(onClick = onDisconnect) { Text("Cancel") }
                }
            }
        }
        is ConnectionState.Ready -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null)
                        Text(
                            "${connection.cameraName} Connected",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text("${connection.handlesNewestFirst.size} files indexed via ${connection.transport.name}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenGallery) { Text("Browse Gallery") }
                        OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                    }
                }
            }
        }
        is ConnectionState.Error -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null)
                        Text("Connection Error (${connection.reason.name})", fontWeight = FontWeight.SemiBold)
                    }
                    Text(connection.message, style = MaterialTheme.typography.bodySmall)
                    AssistChip(onClick = onDisconnect, label = { Text("Dismiss") })
                }
            }
        }
    }
}
