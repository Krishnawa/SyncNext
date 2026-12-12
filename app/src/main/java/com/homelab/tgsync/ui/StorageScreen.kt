package com.homelab.tgsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageScreen(model: MainViewModel, modifier: Modifier) {
    val totals by model.totals.collectAsState()
    val storage = model.storage
    LaunchedEffect(Unit) { if (storage.checkedAt == 0L) model.refreshStorage() }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(onClick = model::refreshStorage, enabled = !storage.loading) {
            Text(if (storage.loading) "Measuring..." else "Refresh")
        }
        storage.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        // Folders can sit on different disks; show each disk once.
        storage.folders.mapNotNull { it.volume }.distinctBy { it.totalBytes to it.freeBytes }.forEach {
            Section("Server disk") {
                Bar("Used", it.usedBytes, it.totalBytes)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Stat("Total", formatBytes(it.totalBytes))
                    Stat("Used", formatBytes(it.usedBytes))
                    Stat("Available", formatBytes(it.freeBytes))
                }
            }
        }
        if (storage.folders.isNotEmpty()) {
            Section("Folders on the server") {
                storage.folders.forEach {
                    Text(it.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        it.stats?.let { s -> "${formatBytes(s.bytes)} in ${s.files} files · ${it.dir}" }
                            ?: "Not created yet · ${it.dir}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text("Measured ${formatTime(storage.checkedAt)}", style = MaterialTheme.typography.labelSmall)
            }
        }
        Section("Synchronized from this device") {
            Stat("Total files", totals.sumOf { it.files }.toString())
            Stat("Total size", formatBytes(totals.sumOf { it.bytes }))
        }
    }
}
