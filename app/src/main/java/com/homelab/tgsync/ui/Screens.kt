package com.homelab.tgsync.ui

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.Status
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

private fun formatDuration(seconds: Long?): String = when {
    seconds == null -> "—"
    seconds >= 3600 -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    seconds >= 60 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "$seconds s"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(model: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(0) }
    val titles = listOf("Dashboard", "History", "Settings")
    val icons = listOf(Icons.Filled.Home, Icons.Filled.Menu, Icons.Filled.Settings)

    Scaffold(
        topBar = { TopAppBar(title = { Text(titles[tab]) }) },
        bottomBar = {
            NavigationBar {
                titles.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(icons[index], contentDescription = null) },
                        label = { Text(title) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val width = Modifier.widthIn(max = 720.dp).fillMaxWidth()
            when (tab) {
                0 -> Dashboard(model, width) { tab = 2 }
                1 -> HistoryScreen(model, width)
                else -> SettingsScreen(model, width)
            }
        }
    }

    model.message?.let { text ->
        AlertDialog(
            onDismissRequest = { model.message = null },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { model.message = null }) { Text("OK") } }
        )
    }
    model.untrusted?.let { host ->
        AlertDialog(
            onDismissRequest = { model.untrusted = null },
            title = { Text(if (host.changed) "Server key has changed" else "Trust this server?") },
            text = {
                Text(
                    "${if (host.changed) "This can mean something is impersonating your server.\n\n" else ""}" +
                        "Key fingerprint:\n${host.fingerprint}\n\nTo verify, run this on the server:\n" +
                        "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"
                )
            },
            confirmButton = { TextButton(onClick = { model.trust(host.fingerprint) }) { Text("Trust") } },
            dismissButton = { TextButton(onClick = { model.untrusted = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(Modifier.widthIn(min = 92.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Dashboard(model: MainViewModel, modifier: Modifier, openSettings: () -> Unit) {
    val progress by model.progress.collectAsStateWithLifecycle()
    val running by model.running.collectAsStateWithLifecycle()

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Section(statusText(progress, running, model.paused)) {
            Text(model.serverSummary, style = MaterialTheme.typography.bodyMedium)
            if (progress.message.isNotEmpty()) {
                Text(progress.message, color = MaterialTheme.colorScheme.error)
            }
            if (model.folderUri == null) {
                Text("Setup needed: choose the Telegram folder, enter the server login and test the connection.")
                OutlinedButton(onClick = openSettings) { Text("Open Settings") }
            }
        }

        Section("This sync") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Stat("Videos found", progress.found.toString())
                Stat("Total size", formatBytes(progress.totalBytes))
                Stat("Uploaded", progress.uploaded.toString())
                Stat("Skipped", progress.skipped.toString())
                Stat("Failed", progress.failed.toString())
            }
        }

        if (running && progress.currentName.isNotEmpty()) {
            Section("Upload progress") {
                Text(progress.currentName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Bar("This file", progress.fileSent, progress.fileSize)
                Bar("Overall", progress.overallSent, progress.overallTotal)
                Text("${formatBytes(progress.bytesPerSecond)}/s · ${formatDuration(progress.etaSeconds)} remaining")
            }
        }

        Button(onClick = model::syncNow, enabled = !running, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Text(if (model.paused) "Resume sync" else "Sync Now")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = model::scan, enabled = !running) { Text("Scan Videos") }
            OutlinedButton(onClick = model::pause, enabled = running && !model.paused) { Text("Pause") }
            OutlinedButton(onClick = model::cancel, enabled = running || model.paused) { Text("Cancel") }
            OutlinedButton(onClick = model::testConnection, enabled = !model.testing) {
                Text(if (model.testing) "Testing..." else "Test connection")
            }
        }
    }
}

private fun statusText(p: Progress, running: Boolean, paused: Boolean) = when {
    paused -> "Paused"
    !running -> "Ready"
    p.phase == Phase.SCANNING -> "Scanning the folder"
    p.phase == Phase.CONNECTING -> "Connecting to the server"
    p.phase == Phase.CHECKING -> "Checking the server"
    p.phase == Phase.RETRYING -> "Connection problem, retrying"
    else -> "Uploading"
}

@Composable
private fun Bar(label: String, done: Long, total: Long) {
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Text("$label: ${(fraction * 100).toInt()}% (${formatBytes(done)} of ${formatBytes(total)})")
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun HistoryScreen(model: MainViewModel, modifier: Modifier) {
    val entries by model.entries.collectAsStateWithLifecycle()
    val running by model.running.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = model::syncNow, enabled = !running && entries.any { it.status == Status.FAILED }) {
                    Text("Retry failed")
                }
                TextButton(onClick = { confirmClear = true }, enabled = !running && entries.isNotEmpty()) {
                    Text("Clear history")
                }
            }
        }
        if (entries.isEmpty()) item { Text("No uploads yet.") }
        items(entries) { entry ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${entry.status.name.replace('_', ' ')} · ${formatBytes(entry.size)} · " +
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.time)),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (entry.status == Status.FAILED || entry.status == Status.CONFLICT) {
                        Text(entry.message, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear upload history?") },
            text = { Text("Videos that are no longer in the server folder will be uploaded again.") },
            confirmButton = {
                TextButton(onClick = { model.clearHistory(); confirmClear = false }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    lines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = lines == 1,
        maxLines = lines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboard,
            autoCorrectEnabled = false
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(model: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val running by model.running.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.setFolder(uri)
    }
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var n = 0
                    while (n < buffer.size) {
                        val r = input.read(buffer, n, buffer.size - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buffer, 0, n)
                }
            }.getOrNull()
            if (text != null && "PRIVATE KEY" in text) model.form = model.form.copy(privateKey = text)
            else model.message = "That file is not a private key."
        }
    }
    val form = model.form

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Section("Source folder") {
            Text(model.folderUri?.let { Uri.decode(it).substringAfterLast(':') } ?: "Not chosen. Usually Download/Telegram.")
            OutlinedButton(onClick = {
                pickFolder.launch(
                    DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents", "primary:Download/Telegram"
                    )
                )
            }) { Text("Choose folder") }
        }

        Section("Server") {
            Field("Server address", form.host, { model.form = form.copy(host = it) }, keyboard = KeyboardType.Uri)
            Field("Port", form.port, { model.form = form.copy(port = it) }, keyboard = KeyboardType.Number)
            Field("Username", form.username, { model.form = form.copy(username = it) })
            Field("Remote folder", form.remoteDir, { model.form = form.copy(remoteDir = it) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!form.useKey, { model.form = form.copy(useKey = false) }, { Text("Password") })
                FilterChip(form.useKey, { model.form = form.copy(useKey = true) }, { Text("SSH key") })
            }
            if (form.useKey) {
                Field("Private key (paste or import)", form.privateKey,
                    { model.form = form.copy(privateKey = it) }, lines = 4)
                OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }) { Text("Import key file") }
                Field("Key passphrase (if any)", form.passphrase, { model.form = form.copy(passphrase = it) }, secret = true)
            } else {
                Field("Password", form.password, { model.form = form.copy(password = it) }, secret = true)
            }
            Button(
                onClick = { if (model.saveServer()) model.testConnection() },
                enabled = !model.testing && !running
            ) { Text(if (model.testing) "Testing..." else "Save and test connection") }
        }

        Section("Automatic sync") {
            SwitchRow("Sync on app launch and in the background", model.autoSync) { model.setAutomation(auto = it) }
            Text("Background interval")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15 to "15 min", 60 to "1 h", 180 to "3 h", 360 to "6 h", 720 to "12 h", 1440 to "24 h")
                    .forEach { (minutes, label) ->
                        FilterChip(
                            selected = model.intervalMinutes == minutes,
                            onClick = { model.setAutomation(interval = minutes) },
                            label = { Text(label) },
                            enabled = model.autoSync
                        )
                    }
            }
            SwitchRow("Allow mobile data", model.allowMobile) { model.setAutomation(mobile = it) }
            Text(
                "For large uploads with the screen off, set this app's battery usage to Unrestricted.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(
                        SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
            }) { Text("Open app battery settings") }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
