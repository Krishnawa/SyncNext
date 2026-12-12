package com.homelab.tgsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.ItemState
import com.homelab.tgsync.data.Profile
import com.homelab.tgsync.sync.SyncManager
import com.homelab.tgsync.core.ModuleType

@Composable
fun QueueScreen(model: MainViewModel, modifier: Modifier) {
    val profiles by model.profiles.collectAsState()
    val current by model.current.collectAsState()
    val progress by model.progress.collectAsState()
    val queue by model.queue.collectAsState()
    val items by model.items.collectAsState()
    fun byId(id: String): Profile? = profiles.firstOrNull { it.id == id }

    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (current == null && queue.isEmpty()) item { Text("No transfers in progress.") }
        current?.let { id ->
            item {
                Section(byId(id)?.name ?: "Syncing") {
                    TransferProgress(progress)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { model.pause(id) }) { Text("Pause") }
                        OutlinedButton(onClick = { model.cancel(id) }) { Text("Cancel") }
                    }
                }
            }
        }
        items(queue) { waiting ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Waiting: ${byId(waiting.profileId)?.name.orEmpty()}", Modifier.weight(1f))
                    OutlinedButton(onClick = { model.cancel(waiting.profileId) }) { Text("Remove") }
                }
            }
        }
        if (current != null || queue.isNotEmpty()) {
            item { OutlinedButton(onClick = model::cancelAll) { Text("Cancel all") } }
        }
        if (current != null && items.isNotEmpty()) {
            val photos = current?.let { byId(it) }?.type == ModuleType.PHOTOS
            item { Text("Files in this run", style = MaterialTheme.typography.titleMedium) }
            items(items) { file ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (photos) SyncManager.itemUris[file.path]?.let { Thumbnail(it) }
                    Text(file.path, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (file.state == ItemState.ACTIVE) "NOW" else file.state.name,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(model: MainViewModel, modifier: Modifier) {
    val profiles by model.profiles.collectAsState()
    val history by model.history.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    val shown = history.filter { filter.isEmpty() || it.moduleId == filter }
    val failed = history.filter { it.status == "FAILED" }.map { it.moduleId }.distinct()

    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(filter.isEmpty(), { filter = "" }, { Text("All") })
                profiles.forEach { p -> FilterChip(filter == p.id, { filter = p.id }, { Text(p.name) }) }
            }
        }
        if (failed.isNotEmpty()) {
            item { OutlinedButton(onClick = { failed.forEach(model::syncNow) }) { Text("Retry failed") } }
        }
        if (shown.isEmpty()) item { Text("Nothing synchronized yet.") }
        items(shown) { entry -> HistoryRow(entry, profiles.firstOrNull { it.id == entry.moduleId }?.name) }
    }
}
