package com.homelab.tgsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.Status
import com.homelab.tgsync.data.HistoryEntity
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < 3) {
        value /= 1024
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, listOf("KB", "MB", "GB", "TB")[unit])
}

fun formatDuration(seconds: Long?): String = when {
    seconds == null -> "—"
    seconds >= 3600 -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    seconds >= 60 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "$seconds s"
}

fun formatTime(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

fun phaseText(p: Progress): String = when (p.phase) {
    Phase.SCANNING -> "Scanning the folder"
    Phase.CONNECTING -> "Connecting to the server"
    Phase.CHECKING -> "Checking the server"
    Phase.VERIFYING -> "Verifying checksum"
    Phase.RETRYING -> "Connection problem, retrying"
    Phase.UPLOADING -> "Uploading"
    else -> "Ready"
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun Stat(label: String, value: String) {
    Column(Modifier.widthIn(min = 92.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun Bar(label: String, done: Long, total: Long) {
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Text("$label: ${(fraction * 100).toInt()}% (${formatBytes(done)} of ${formatBytes(total)})")
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
}

@Composable
fun TransferProgress(p: Progress) {
    Text(phaseText(p) + if (p.via.isNotEmpty()) " · via ${p.via}" else "")
    if (p.currentName.isNotEmpty()) {
        Text(p.currentName, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Bar("This file", p.fileSent, p.fileSize)
        Bar("Overall", p.overallSent, p.overallTotal)
        Text("${formatBytes(p.bytesPerSecond)}/s · ${formatDuration(p.etaSeconds)} remaining")
    }
}

@Composable
fun Counts(p: Progress) {
    Text(
        "Found ${p.found} (${formatBytes(p.totalBytes)}) · uploaded ${p.uploaded} · " +
            "skipped ${p.skipped} · failed ${p.failed}",
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
fun HistoryRow(entry: HistoryEntity, moduleName: String?) {
    val status = Status.entries.firstOrNull { it.name == entry.status }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall)
            Text(
                listOfNotNull(
                    moduleName, entry.status.replace('_', ' '), formatBytes(entry.size), formatTime(entry.time)
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall
            )
            if (status == Status.FAILED || status == Status.CONFLICT) {
                Text(entry.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
