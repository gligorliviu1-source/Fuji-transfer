package dev.fujitransfer.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.fujitransfer.data.TransferThroughputState
import dev.fujitransfer.data.db.TransferJobEntity
import dev.fujitransfer.data.db.TransferJobStatus
import java.util.Locale

@Composable
fun TransferCenterScreen(
    viewModel: FujiTransferViewModel,
    onOpenUri: (String, String) -> Unit,
) {
    val jobs by viewModel.transferJobs.collectAsState()
    val throughput by viewModel.transferThroughput.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Transfer Queue", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        if (throughput.activeJobId != null && throughput.bytesPerSecond > 0L) {
            val etaPart = throughput.batchEtaSeconds?.let { " • ~${formatEta(it)} left" } ?: ""
            Text(
                text = "Speed: ${formatSpeed(throughput.bytesPerSecond)}$etaPart (${formatBytes(throughput.batchRemainingBytes)} remaining)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.resumeQueue() }) { Text("Resume") }
            OutlinedButton(onClick = { viewModel.pauseQueue() }) { Text("Pause") }
            OutlinedButton(onClick = { viewModel.cancelAllJobs() }) { Text("Cancel All") }
            TextButton(onClick = { viewModel.clearFinishedJobs() }) { Text("Clear") }
        }

        if (jobs.isEmpty()) {
            Text(
                "No transfer jobs yet. Select photos in Gallery to import.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(jobs, key = { it.id }) { job ->
                    TransferJobCard(
                        job = job,
                        throughput = if (throughput.activeJobId == job.id) throughput else null,
                        onOpenUri = onOpenUri,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferJobCard(
    job: TransferJobEntity,
    throughput: TransferThroughputState?,
    onOpenUri: (String, String) -> Unit,
) {
    val progress = if (job.expectedBytes > 0L) {
        (job.bytesWritten.toFloat() / job.expectedBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(job.filename, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val simNote = job.filmSimulation?.takeIf { it != "Unknown" }?.let { " • $it" } ?: ""
                    Text(
                        "${job.status}$simNote",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (job.status == TransferJobStatus.COMPLETED.name && job.publishedUri != null) {
                    TextButton(onClick = { onOpenUri(job.publishedUri!!, job.mediaKind) }) {
                        Text("Open")
                    }
                }
            }
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            val speedSuffix = if (throughput != null && throughput.bytesPerSecond > 0L) {
                val eta = throughput.etaSeconds?.let { " • ~${formatEta(it)}" } ?: ""
                " • ${formatSpeed(throughput.bytesPerSecond)}$eta"
            } else ""
            Text(
                "${formatBytes(job.bytesWritten)} / ${formatBytes(job.expectedBytes)}$speedSuffix",
                style = MaterialTheme.typography.labelSmall,
            )
            job.failureReason?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(Locale.US, kb)
    val mb = kb / 1024.0
    return "%.2f MB".format(Locale.US, mb)
}

internal fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond < 1024L) return "$bytesPerSecond B/s"
    val kb = bytesPerSecond / 1024.0
    if (kb < 1024.0) return "%.0f KB/s".format(Locale.US, kb)
    val mb = kb / 1024.0
    return "%.1f MB/s".format(Locale.US, mb)
}

internal fun formatEta(seconds: Long): String {
    if (seconds < 60L) return "${seconds}s"
    val mins = seconds / 60L
    val remSec = seconds % 60L
    if (mins < 60L) return "${mins}m ${remSec}s"
    val hrs = mins / 60L
    val remMin = mins % 60L
    return "${hrs}h ${remMin}m"
}
