package com.homelab.tgsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.R
import com.homelab.tgsync.data.ALL_PHOTOS
import com.homelab.tgsync.data.Profile

fun sourceLabel(profile: Profile): String = when (val folder = profile.folderUri) {
    null -> "No source folder chosen"
    ALL_PHOTOS -> "All photos on this device"
    else -> android.net.Uri.decode(folder).substringAfterLast(':').ifEmpty { "Internal storage" }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Dashboard(model: MainViewModel, modifier: Modifier, openModule: (String) -> Unit, openSettings: () -> Unit, openHealth: () -> Unit) {
    val profiles by model.profiles.collectAsState()
    val progress by model.progress.collectAsState()
    val current by model.current.collectAsState()
    val queue by model.queue.collectAsState()
    val last by model.last.collectAsState()
    val totals by model.totals.collectAsState()
    val history by model.history.collectAsState()
    var adding by remember { mutableStateOf(false) }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyMedium)

        val server = model.server
        Section(model.settings.serverName) {
            when (server) {
                ServerState.NotConfigured -> {
                    Text("Server not set up. Enter your login and test the connection.")
                    OutlinedButton(onClick = openSettings) { Text("Server settings") }
                }
                ServerState.Checking -> Text("Checking connection...")
                is ServerState.Online -> {
                    Text("● Online · ${server.via} · ${server.host}", color = MaterialTheme.colorScheme.secondary)
                    server.volume?.let {
                        Text("${formatBytes(it.freeBytes)} available of ${formatBytes(it.totalBytes)}")
                    }
                    OutlinedButton(onClick = openHealth) { Text("Server health") }
                }
                is ServerState.Offline -> {
                    Text("● Offline", color = MaterialTheme.colorScheme.error)
                    Text(server.reason, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = model::refreshServer) { Text("Try again") }
                }
            }
        }

        Section("Synchronized") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Stat("Files", totals.sumOf { it.files }.toString())
                Stat("Storage", formatBytes(totals.sumOf { it.bytes }))
                Stat("Active tasks", ((if (current != null) 1 else 0) + queue.size).toString())
            }
        }

        current?.let { id ->
            Section("Now: ${profiles.firstOrNull { it.id == id }?.name.orEmpty()}") {
                TransferProgress(progress)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { model.pause(id) }) { Text("Pause") }
                    OutlinedButton(onClick = { model.cancel(id) }) { Text("Cancel") }
                }
            }
        }

        Button(onClick = model::syncAll, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Text("Sync all now")
        }

        profiles.forEach { profile ->
            val status = when {
                current == profile.id -> phaseText(progress)
                queue.any { it.profileId == profile.id } -> "Waiting in queue"
                !profile.enabled -> "Turned off"
                profile.paused -> "Paused"
                profile.folderUri == null -> "Needs a source folder"
                else -> "Ready"
            }
            Card(onClick = { openModule(profile.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(moduleIcon(profile.type)), contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 12.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text(status, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = profile.enabled,
                            onCheckedChange = { on -> model.update(profile.id) { it.copy(enabled = on) } }
                        )
                    }
                    Text(
                        "${sourceLabel(profile)} → ${profile.remoteDir}",
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    last[profile.id]?.let { Counts(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { model.syncNow(profile.id) },
                            enabled = profile.ready && current != profile.id
                        ) { Text(if (profile.paused) "Resume" else "Sync now") }
                        OutlinedButton(onClick = { model.scan(profile.id) }, enabled = profile.folderUri != null) {
                            Text("Scan")
                        }
                        TextButton(onClick = { openModule(profile.id) }) { Text("Configure") }
                    }
                    model.scans[profile.id]?.let {
                        Text("Scan: ${it.files} files, ${formatBytes(it.bytes)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("Add custom folder") }

        Section("Recent activity") {
            if (history.isEmpty()) Text("Nothing synchronized yet.")
            history.take(5).forEach { entry ->
                Text(
                    "${entry.name} · ${entry.status.replace('_', ' ')} · ${formatTime(entry.time)}",
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("New custom folder") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Profile name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = { adding = false; openModule(model.addProfile(name)) }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } }
        )
    }
}
