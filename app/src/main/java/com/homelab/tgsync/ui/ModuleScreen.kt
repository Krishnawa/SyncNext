package com.homelab.tgsync.ui

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.ModuleType
import com.homelab.tgsync.data.Organize
import com.homelab.tgsync.data.Profile
import com.homelab.tgsync.data.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun folderHint(type: ModuleType) = when (type) {
    ModuleType.MOVIES -> "Download/Telegram"
    ModuleType.MUSIC -> "Music"
    ModuleType.PHOTOS -> "DCIM"
    ModuleType.DOCUMENTS -> "Documents"
    else -> null
}

val intervals = listOf(15 to "15 min", 60 to "1 h", 180 to "3 h", 360 to "6 h", 720 to "12 h", 1440 to "24 h")

@Composable
fun Thumbnail(uri: Uri) {
    val context = LocalContext.current
    val image by produceState<android.graphics.Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { Sources.thumbnail(context, uri) }
    }
    Box(Modifier.size(88.dp)) {
        image?.let {
            Image(it.asImageBitmap(), contentDescription = null, Modifier.size(88.dp), contentScale = ContentScale.Crop)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModuleScreen(model: MainViewModel, profile: Profile, modifier: Modifier, closed: () -> Unit) {
    val context = LocalContext.current
    val current by model.current.collectAsState()
    val progress by model.progress.collectAsState()
    val queue by model.queue.collectAsState()
    val last by model.last.collectAsState()
    val history by model.history.collectAsState()
    var confirm by remember(profile.id) { mutableStateOf<String?>(null) }
    var remoteDir by remember(profile.id) { mutableStateOf(profile.remoteDir) }
    var extensions by remember(profile.id) { mutableStateOf(profile.extensions) }
    val running = current == profile.id
    val waiting = queue.any { it.profileId == profile.id }
    fun change(edit: (Profile) -> Profile) = model.update(profile.id, edit)

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.setFolder(profile.id, uri)
    }
    val photoAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (Sources.photoPermissions.all { granted[it] == true }) model.useAllPhotos(profile.id)
        else model.message = "All photos needs access to every photo and to photo locations. " +
            "Grant it in the app's system settings, or choose a folder instead."
    }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Section("Synchronize") {
            SwitchRow("Module enabled", profile.enabled) { on -> change { it.copy(enabled = on) } }
            if (running) TransferProgress(progress)
            last[profile.id]?.let {
                Counts(it)
                if (it.message.isNotEmpty()) Text(it.message, color = MaterialTheme.colorScheme.error)
            }
            model.scans[profile.id]?.let { scan ->
                Text("Scan: ${scan.files} files, ${formatBytes(scan.bytes)}")
                if (scan.thumbnails.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(scan.thumbnails) { Thumbnail(it) }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { model.syncNow(profile.id) }, enabled = profile.ready && !running) {
                    Text(if (profile.paused) "Resume" else "Sync now")
                }
                OutlinedButton(onClick = { model.scan(profile.id) }, enabled = profile.folderUri != null) { Text("Scan") }
                OutlinedButton(onClick = { model.pause(profile.id) }, enabled = running || waiting) { Text("Pause") }
                OutlinedButton(onClick = { model.cancel(profile.id) }, enabled = running || waiting || profile.paused) {
                    Text("Cancel")
                }
            }
        }

        Section("Source on this device") {
            Text(sourceLabel(profile))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    pickFolder.launch(
                        folderHint(profile.type)?.let {
                            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$it")
                        }
                    )
                }) { Text("Choose folder") }
                if (profile.type == ModuleType.PHOTOS) {
                    OutlinedButton(onClick = { photoAccess.launch(Sources.photoPermissions) }) { Text("Use all photos") }
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                        )
                    }) { Text("App permissions") }
                }
            }
            SwitchRow("Include subfolders", profile.recursive) { on -> change { it.copy(recursive = on) } }
            if (profile.custom) {
                OutlinedTextField(
                    extensions, { extensions = it; change { p -> p.copy(extensions = extensions) } },
                    label = { Text("File types, e.g. zip, pdf (blank = all files)") },
                    modifier = Modifier.padding(0.dp)
                )
            } else {
                Text(
                    "File types: " + profile.type.extensions.orEmpty().joinToString(", ") { it.uppercase() },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Section("Destination on the server") {
            OutlinedTextField(remoteDir, { remoteDir = it }, label = { Text("Remote folder") }, singleLine = true)
            OutlinedButton(
                enabled = remoteDir != profile.remoteDir && !running,
                onClick = {
                    if (remoteDir.startsWith("/") && remoteDir.trim('/').isNotEmpty()) change { it.copy(remoteDir = remoteDir.trim()) }
                    else model.message = "The remote folder must be a full path such as /srv/media/Music/."
                }
            ) { Text("Save folder") }
            val choices = Organize.choicesFor(profile.type)
            if (choices.isNotEmpty()) {
                Text("Folder layout for new uploads")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { choice ->
                        FilterChip(profile.organize == choice, { change { it.copy(organize = choice) } }, { Text(choice.label) })
                    }
                }
            }
        }

        Section("Duplicate detection") {
            Text("Name and size are always compared. Existing server files are never overwritten.",
                style = MaterialTheme.typography.bodySmall)
            SwitchRow("Verify with SHA-256 checksum", profile.verify) { on -> change { it.copy(verify = on) } }
            SwitchRow("Skip identical content under another name", profile.skipDuplicates) { on ->
                change { it.copy(skipDuplicates = on) }
            }
        }

        Section("Automatic synchronization") {
            SwitchRow("Sync on app launch and in the background", profile.autoSync) { on -> change { it.copy(autoSync = on) } }
            Text("Background interval")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                intervals.forEach { (minutes, label) ->
                    FilterChip(
                        selected = profile.intervalMinutes == minutes,
                        onClick = { change { it.copy(intervalMinutes = minutes) } },
                        label = { Text(label) },
                        enabled = profile.autoSync
                    )
                }
            }
            SwitchRow("Allow mobile data", profile.allowMobile) { on -> change { it.copy(allowMobile = on) } }
        }

        Section("History") {
            val mine = history.filter { it.moduleId == profile.id }.take(20)
            if (mine.isEmpty()) Text("Nothing yet.")
            mine.forEach { HistoryRow(it, null) }
            TextButton(onClick = { confirm = "clear" }, enabled = !running) { Text("Clear this module's history") }
            if (profile.custom) {
                TextButton(onClick = { confirm = "delete" }, enabled = !running) { Text("Delete this profile") }
            }
        }
    }

    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (action == "clear") "Clear history?" else "Delete profile?") },
            text = {
                Text(
                    if (action == "clear") "Files will be checked against the server again. Missing ones are uploaded again."
                    else "Only the profile is removed. No files are deleted on this device or the server."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (action == "clear") model.clearHistory(profile.id)
                    else { closed(); model.deleteProfile(profile.id) }
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}
