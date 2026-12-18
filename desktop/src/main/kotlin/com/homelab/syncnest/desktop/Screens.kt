package com.homelab.syncnest.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homelab.syncnest.ui.AppIcons
import com.homelab.syncnest.ui.DownloadTarget
import com.homelab.syncnest.ui.FileManagerScreen
import com.homelab.syncnest.ui.Fmt
import com.homelab.syncnest.ui.HealthDetails
import com.homelab.syncnest.ui.HealthGauges
import com.homelab.syncnest.ui.InfoLine
import com.homelab.syncnest.ui.Panel
import com.homelab.syncnest.ui.RoundGauge
import com.homelab.syncnest.ui.ThemePicker
import com.homelab.syncnest.ui.UploadItem
import com.homelab.syncnest.ui.uptimeText
import com.homelab.tgsync.core.ModuleType
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.Status
import androidx.compose.foundation.isSystemInDarkTheme
import java.io.File
import javax.swing.JFileChooser

@Composable
private fun Page(title: String, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            actions()
        }
        Spacer(Modifier.height(16.dp))
        content()
    }
}

@Composable
private fun ScrollPage(title: String, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Page(title, actions) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(Modifier.widthIn(max = 1100.dp)) { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { content() } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.15f)).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

// ---------------- Home ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(model: Model) {
    ScrollPage("Welcome back", actions = {
        FilledTonalButton(onClick = model::syncAll, enabled = model.sync.folderId == null) {
            Icon(AppIcons.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Sync all now")
        }
    }) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(model.config.serverName, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    when (val s = model.server) {
                        ServerState.NotConfigured -> StatusPill("Not set up", MaterialTheme.colorScheme.outline)
                        ServerState.Checking -> StatusPill("Checking", MaterialTheme.colorScheme.outline)
                        is ServerState.Online -> StatusPill("Online via ${s.via}", Color(0xFF2FA36B))
                        is ServerState.Offline -> StatusPill("Offline", MaterialTheme.colorScheme.error)
                    }
                    IconButton(onClick = model::refreshServer) { Icon(Icons.Filled.Refresh, "Check again") }
                }
                when (val s = model.server) {
                    ServerState.NotConfigured -> {
                        Text("Add your server's address and login, then test the connection.")
                        Button(onClick = { currentScreen = Screen.SETTINGS }) { Text("Open settings") }
                    }
                    is ServerState.Offline -> Text(s.reason, color = MaterialTheme.colorScheme.error)
                    is ServerState.Online -> {
                        val v = s.volume
                        Text("${s.host}" + (model.snapshot?.system?.uptimeSeconds?.let { " · up " + uptimeText(it) } ?: ""),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (v != null) {
                            val used = rememberFraction(v.usedBytes.toFloat() / v.totalBytes.coerceAtLeast(1))
                            LinearProgressIndicator(progress = { used }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape))
                            Text("${Fmt.bytes(v.freeBytes)} free of ${Fmt.bytes(v.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    else -> {}
                }
            }
        }

        val s = model.snapshot
        if (s != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RoundGauge("CPU", model.rates.cpuPercent, 100.0, { Fmt.number(it) + "%" }, warnAt = 70.0, dangerAt = 90.0, diameter = 130.dp)
                RoundGauge("RAM", s.memory.usedPercent, 100.0, { Fmt.number(it) + "%" }, warnAt = 75.0, dangerAt = 90.0,
                    accent = MaterialTheme.colorScheme.secondary, diameter = 130.dp)
                RoundGauge("CPU temp", s.cpuSensor?.celsius, 105.0, { Fmt.number(it) + "°C" }, warnAt = 75.0, dangerAt = 90.0,
                    accent = MaterialTheme.colorScheme.tertiary, diameter = 130.dp)
                val root = s.mounts.firstOrNull { it.path == "/" } ?: s.mounts.firstOrNull()
                RoundGauge("Disk ${root?.path.orEmpty()}", root?.usedPercent, 100.0, { Fmt.number(it) + "%" },
                    warnAt = 80.0, dangerAt = 92.0, diameter = 130.dp)
            }
        }

        SyncProgressCard(model)

        Text("Sync folders", style = MaterialTheme.typography.titleMedium)
        if (model.config.folders.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No folders yet. Add a folder on this computer and choose where it goes on the server.")
                    Button(onClick = { currentScreen = Screen.SYNC }) { Text("Add a folder") }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            model.config.folders.forEach { f -> FolderTile(model, f) }
        }
    }
}

@Composable
private fun rememberFraction(target: Float): Float {
    val v by animateFloatAsState(target.coerceIn(0f, 1f), tween(900), label = "fraction")
    return v
}

@Composable
private fun FolderTile(model: Model, f: SyncFolder) {
    val result = model.results[f.id]
    val active = model.sync.folderId == f.id
    Card(Modifier.width(250.dp).animateContentSize()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(typeIcon(f.type), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
            }
            Text("→ ${f.remoteDir}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            when {
                active -> {
                    val p = model.sync.progress
                    val fr = if (p.overallTotal > 0) p.overallSent.toFloat() / p.overallTotal else 0f
                    val shownFr = rememberFraction(fr)
                    LinearProgressIndicator(progress = { shownFr }, modifier = Modifier.fillMaxWidth())
                    Text(phaseText(p), style = MaterialTheme.typography.labelSmall)
                }
                f.id in model.sync.queued -> Text("Waiting…", style = MaterialTheme.typography.labelSmall)
                result != null -> Text(
                    result.error ?: "Last run: ${result.progress.uploaded} uploaded, ${result.progress.skipped} skipped",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (result.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = { model.syncNow(f.id) }, enabled = !active && f.enabled) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Text("Sync now")
            }
        }
    }
}

fun phaseText(p: Progress): String = when (p.phase) {
    Phase.SCANNING -> "Scanning the folder"
    Phase.CONNECTING -> "Connecting to the server"
    Phase.CHECKING -> "Checking what is already on the server"
    Phase.VERIFYING -> "Verifying checksum"
    Phase.RETRYING -> "Connection problem, retrying"
    Phase.UPLOADING -> "Uploading"
    else -> "Ready"
}

@Composable
private fun typeIcon(t: ModuleType) = when (t) {
    ModuleType.MOVIES -> AppIcons.Movie
    ModuleType.MUSIC -> AppIcons.Music
    ModuleType.PHOTOS -> AppIcons.Image
    ModuleType.DOCUMENTS -> AppIcons.Description
    else -> AppIcons.Folder
}

@Composable
private fun SyncProgressCard(model: Model) {
    val id = model.sync.folderId
    AnimatedVisibility(id != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val p = model.sync.progress
        val folder = model.config.folders.firstOrNull { it.id == id }
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Syncing ${folder?.name.orEmpty()}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = model::stopSync) { Text("Stop") }
                }
                Text(phaseText(p) + if (p.via.isNotEmpty()) " · via ${p.via}" else "")
                if (p.currentName.isNotEmpty()) {
                    Text(p.currentName, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    val file = if (p.fileSize > 0) p.fileSent.toFloat() / p.fileSize else 0f
                    val all = if (p.overallTotal > 0) p.overallSent.toFloat() / p.overallTotal else 0f
                    val shownFile = rememberFraction(file)
                    val shownAll = rememberFraction(all)
                    Text("This file ${(file * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(progress = { shownFile }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
                    Text("Overall ${(all * 100).toInt()}% · ${Fmt.bytes(p.overallSent)} of ${Fmt.bytes(p.overallTotal)}",
                        style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(progress = { shownAll }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
                    Text("${Fmt.bytes(p.bytesPerSecond)}/s · ${Fmt.duration(p.etaSeconds)} left", style = MaterialTheme.typography.bodySmall)
                }
                Text("Found ${p.found} · uploaded ${p.uploaded} · skipped ${p.skipped} · failed ${p.failed}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// ---------------- Files ----------------

@Composable
fun FilesScreen(model: Model, title: Boolean = true) {
    if (!model.configured) {
        Page("Files") { NotSetUp() }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = if (title) 16.dp else 8.dp, vertical = if (title) 12.dp else 6.dp)) {
        if (title) Text("Server files", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        if (title) Text("Ctrl+C copy · Ctrl+X cut · Ctrl+V paste · F2 rename · Delete · double-click to open",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp))
        Card(Modifier.fillMaxSize()) {
            FileManagerScreen(
                model.files,
                onUpload = {
                    val chooser = JFileChooser().apply {
                        isMultiSelectionEnabled = true
                        dialogTitle = "Upload to ${model.files.dir}"
                    }
                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                        model.files.upload(chooser.selectedFiles.filter { it.isFile }.map { f ->
                            UploadItem(f.name, f.length()) { f.inputStream() }
                        })
                    }
                },
                onDownload = { entries ->
                    val chooser = JFileChooser().apply {
                        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                        dialogTitle = "Download to folder"
                    }
                    if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                        val folder = chooser.selectedFile
                        model.files.download(entries, DownloadTarget { name -> freeLocal(folder, name).outputStream() })
                    }
                }
            )
        }
    }
}

/** Never overwrite a file on this computer either. */
private fun freeLocal(dir: File, name: String): File {
    var f = File(dir, name)
    if (!f.exists()) return f
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var i = 2
    while (f.exists()) f = File(dir, "${name.substring(0, dot)} ($i)${name.substring(dot)}").also { i++ }
    return f
}

@Composable
private fun NotSetUp() {
    Card {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connect to your server first: enter its address and login in Settings, then test the connection.")
            Button(onClick = { currentScreen = Screen.SETTINGS }) { Text("Open settings") }
        }
    }
}

// ---------------- Desktop and terminal ----------------

/** The SyncNest Desktop: windows for files, health and terminals, all drawn on this PC. */
@Composable
fun DesktopScreen(model: Model) {
    if (!model.configured) {
        Page("Desktop") { NotSetUp() }
        return
    }
    val apps = remember(model) {
        listOf(
            com.homelab.syncnest.ui.DesktopApp("files", "Files", AppIcons.Folder) { FilesScreen(model, title = false) },
            com.homelab.syncnest.ui.DesktopApp("health", "Health", AppIcons.Speed) { HealthScreen(model, title = false) },
            com.homelab.syncnest.ui.terminalApp(
                model.desktop, model.scope, model::connect, touchKeys = false,
                fontSize = { model.terminalFontSize }, onFontSize = { model.terminalFontSize = it }
            )
        )
    }
    // Used by the CI screenshots: open some windows at once.
    LaunchedEffect(Unit) {
        System.getenv("SYNCNEST_DESKTOP_OPEN")?.split(',')?.forEach { id ->
            apps.firstOrNull { it.id == id.trim() }?.let { model.desktop.open(it) }
        }
    }
    com.homelab.syncnest.ui.NestDesktop(model.desktop, apps, model.config.serverName.ifBlank { model.config.host })
}

/** A full-size terminal on the server. The shell ends with "Close session" or when the app quits. */
@Composable
fun TerminalScreen(model: Model) {
    if (!model.configured) {
        Page("Terminal") { NotSetUp() }
        return
    }
    val session = model.terminalSession()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, bottom = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Terminal", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Text("Ctrl+Shift+C copy screen · Ctrl+Shift+V paste · Shift+PgUp/PgDn scroll back",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { model.closeTerminal() }) { Text("Close session") }
        }
        Card(Modifier.fillMaxSize()) {
            com.homelab.syncnest.ui.TerminalView(
                session, Modifier.fillMaxSize(), touchKeys = false,
                fontSize = model.terminalFontSize, onFontSize = { model.terminalFontSize = it }
            )
        }
    }
}

// ---------------- Health ----------------

@Composable
fun HealthScreen(model: Model, title: Boolean = true) {
    ScrollPage(if (title) "Server health" else "", actions = {
        when (model.healthOnline) {
            true -> StatusPill("Live · every ${model.config.healthSeconds} s", Color(0xFF2FA36B))
            false -> StatusPill("Offline", MaterialTheme.colorScheme.error)
            null -> StatusPill("Connecting", MaterialTheme.colorScheme.outline)
        }
    }) {
        if (!model.configured) {
            NotSetUp()
            return@ScrollPage
        }
        model.healthError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val s = model.snapshot ?: run {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@ScrollPage
        }
        HealthGauges(s, model.rates, diameter = 150.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val series = model.series
            LiveChart("CPU %", series.map { it.cpu }, 100.0, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) { Fmt.number(it) + "%" }
            LiveChart("RAM %", series.map { it.ram }, 100.0, MaterialTheme.colorScheme.secondary, Modifier.weight(1f)) { Fmt.number(it) + "%" }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val series = model.series
            LiveChart("Download", series.map { it.down }, null, MaterialTheme.colorScheme.secondary, Modifier.weight(1f)) { Fmt.speed(it) }
            LiveChart("Upload", series.map { it.up }, null, MaterialTheme.colorScheme.tertiary, Modifier.weight(1f)) { Fmt.speed(it) }
        }
        HealthDetails(s, model.rates)
    }
}

/** A filled line chart of the most recent readings, newest on the right. */
@Composable
fun LiveChart(title: String, values: List<Double?>, max: Double?, color: Color, modifier: Modifier, format: (Double) -> String) {
    Card(modifier) {
        Column(Modifier.padding(16.dp)) {
            Row {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(values.lastOrNull()?.let(format) ?: "—", style = MaterialTheme.typography.titleSmall, color = color)
            }
            Spacer(Modifier.height(8.dp))
            val grid = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.fillMaxWidth().height(110.dp)) {
                val top = max ?: (values.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0) * 1.2
                for (i in 0..3) {
                    val y = size.height * i / 3
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
                // Fill the width from the first reading, up to the last 180 kept.
                val count = values.size.coerceAtLeast(30)
                val step = size.width / (count - 1)
                val start = count - values.size
                val line = Path()
                val fill = Path()
                var begun = false
                var lastX = 0f
                values.forEachIndexed { i, v ->
                    if (v == null) return@forEachIndexed
                    val x = (start + i) * step
                    val y = size.height - (v / top).toFloat().coerceIn(0f, 1f) * size.height
                    if (!begun) {
                        line.moveTo(x, y); fill.moveTo(x, size.height); fill.lineTo(x, y); begun = true
                    } else {
                        line.lineTo(x, y); fill.lineTo(x, y)
                    }
                    lastX = x
                }
                if (begun) {
                    fill.lineTo(lastX, size.height)
                    fill.close()
                    drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), color.copy(alpha = 0.02f))))
                    drawPath(line, color, style = Stroke(width = 2.5f, cap = StrokeCap.Round))
                }
            }
        }
    }
}

// ---------------- Sync folders ----------------

@Composable
fun SyncScreen(model: Model) {
    var editing by remember { mutableStateOf<SyncFolder?>(null) }
    ScrollPage("Sync folders", actions = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                editing = SyncFolder(name = "New folder", type = ModuleType.CUSTOM, localPath = "",
                    remoteDir = ModuleType.CUSTOM.defaultRemoteDir, extensions = "", recursive = true)
            }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("Add folder") }
            Button(onClick = model::syncAll, enabled = model.sync.folderId == null && model.config.folders.isNotEmpty()) {
                Icon(AppIcons.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Sync all")
            }
        }
    }) {
        SyncProgressCard(model)
        Panel("Automatic sync") {
            Text("Runs while SyncNest is open. Closing the window keeps it running in the system tray when this is on.",
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Off", 15 to "15 min", 60 to "1 hour", 360 to "6 hours", 1440 to "Daily").forEach { (m, label) ->
                    FilterChip(model.config.autoSyncMinutes == m, onClick = { model.setAutoSync(m) }, label = { Text(label) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sync when SyncNest starts", Modifier.weight(1f))
                Switch(model.config.syncOnStart, onCheckedChange = { v -> model.update { it.copy(syncOnStart = v) } })
            }
        }
        model.config.folders.forEach { f ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center) { Icon(typeIcon(f.type), null, tint = MaterialTheme.colorScheme.primary) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name + if (!f.enabled) " (paused)" else "", style = MaterialTheme.typography.titleSmall)
                        Text("${f.localPath}  →  ${f.remoteDir}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (f.extensions.isBlank()) "All files" else f.extensions) + if (f.recursive) " · includes subfolders" else "",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { model.syncNow(f.id) }, enabled = model.sync.folderId != f.id) {
                        Icon(Icons.Filled.PlayArrow, "Sync now")
                    }
                    IconButton(onClick = { editing = f }) { Icon(Icons.Filled.Edit, "Edit") }
                    IconButton(onClick = { model.deleteFolder(f.id) }) { Icon(Icons.Filled.Delete, "Remove (files stay)") }
                }
            }
        }
        Text("Sync only copies new files to the server. It never deletes or changes files on this computer, and never overwrites files on the server.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    editing?.let { f -> FolderDialog(f, onDismiss = { editing = null }) { model.saveFolder(it); editing = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderDialog(initial: SyncFolder, onDismiss: () -> Unit, onSave: (SyncFolder) -> Unit) {
    var f by remember { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.localPath.isEmpty()) "Add sync folder" else "Edit ${initial.name}") },
        text = {
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ExposedDropdownMenuBox(open, { open = it }) {
                    OutlinedTextField(f.type.label, {}, readOnly = true, label = { Text("Kind") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable))
                    ExposedDropdownMenu(open, { open = false }) {
                        ModuleType.entries.filter { it != ModuleType.BACKUP }.forEach { t ->
                            DropdownMenuItem(text = { Text(t.label) }, onClick = {
                                open = false
                                f = f.copy(
                                    type = t,
                                    name = if (f.name == initial.name && initial.localPath.isEmpty()) t.label else f.name,
                                    remoteDir = t.defaultRemoteDir,
                                    extensions = t.extensions?.sorted()?.joinToString(", ").orEmpty(),
                                    recursive = t.recursive
                                )
                            })
                        }
                    }
                }
                OutlinedTextField(f.name, { f = f.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(f.localPath, { f = f.copy(localPath = it) }, label = { Text("Folder on this computer") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        val chooser = JFileChooser(f.localPath.ifBlank { System.getProperty("user.home") }).apply {
                            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                        }
                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) f = f.copy(localPath = chooser.selectedFile.absolutePath)
                    }) { Text("Browse") }
                }
                OutlinedTextField(f.remoteDir, { f = f.copy(remoteDir = it) }, label = { Text("Folder on the server") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.extensions, { f = f.copy(extensions = it) }, label = { Text("File types (empty = all files)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Include subfolders", Modifier.weight(1f)); Switch(f.recursive, { f = f.copy(recursive = it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Verify with SHA-256 checksums (safer, slower)", Modifier.weight(1f)); Switch(f.verifyChecksum, { f = f.copy(verifyChecksum = it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Include in Sync all and automatic sync", Modifier.weight(1f)); Switch(f.enabled, { f = f.copy(enabled = it) })
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(f) }, enabled = f.name.isNotBlank() && File(f.localPath).isDirectory && f.remoteDir.startsWith("/")) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---------------- History ----------------

@Composable
fun HistoryScreen(model: Model) {
    val version = model.historyVersion
    val rows = remember(version) { model.history.recent(500) }
    var confirm by remember { mutableStateOf(false) }
    Page("History", actions = { TextButton(onClick = { confirm = true }, enabled = rows.isNotEmpty()) { Text("Clear history") } }) {
        if (rows.isEmpty()) {
            Text("Nothing synced yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Page
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.widthIn(max = 1100.dp)) {
            items(rows, key = { "${it.first}|${it.second.path}|${it.second.status}" }) { (time, r) ->
                val color = when (r.status) {
                    Status.UPLOADED -> Color(0xFF2FA36B)
                    Status.ON_SERVER, Status.DUPLICATE -> MaterialTheme.colorScheme.outline
                    Status.CONFLICT -> Color(0xFFFFB020)
                    Status.FAILED -> MaterialTheme.colorScheme.error
                }
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.path, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${r.status.name.lowercase().replace('_', ' ')} · ${Fmt.bytes(r.size)} · ${Fmt.time(time)}" +
                                (r.message.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear history?") },
            text = { Text("Only the list is cleared. Files on the server stay, and the next sync checks the server again before uploading.") },
            confirmButton = { Button(onClick = { model.history.clear(); confirm = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

// ---------------- Settings ----------------

@Composable
fun SettingsScreen(model: Model) {
    val c = model.config
    var name by remember { mutableStateOf(c.serverName) }
    var host by remember { mutableStateOf(c.host) }
    var tailscale by remember { mutableStateOf(c.tailscaleHost) }
    var port by remember { mutableStateOf(c.port.toString()) }
    var user by remember { mutableStateOf(c.username) }
    var useKey by remember { mutableStateOf(c.useKey) }
    var keyPath by remember { mutableStateOf(c.keyPath) }
    var start by remember { mutableStateOf(c.filesStart) }

    ScrollPage("Settings") {
        Panel("Server") {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(host, { host = it }, label = { Text("Address at home (e.g. 192.168.1.20)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(110.dp))
            }
            OutlinedTextField(tailscale, { tailscale = it }, label = { Text("Tailscale address, used when home is unreachable (optional)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(!useKey, { useKey = false }); Text("Password")
                Spacer(Modifier.width(16.dp))
                RadioButton(useKey, { useKey = true }); Text("SSH key file")
            }
            if (useKey) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(keyPath, { keyPath = it }, label = { Text("Private key file") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        val chooser = JFileChooser(File(System.getProperty("user.home"), ".ssh")).apply { isFileHidingEnabled = false }
                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) keyPath = chooser.selectedFile.absolutePath
                    }) { Text("Browse") }
                }
                OutlinedTextField(model.passphrase, { model.passphrase = it }, label = { Text("Key passphrase (if any)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            } else {
                OutlinedTextField(model.password, { model.password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(start, { start = it }, label = { Text("Folder the file manager opens first") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            Text("Passwords are stored in ${Secrets.where}, never in the settings file.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    val changedServer = host.trim() != c.host || tailscale.trim() != c.tailscaleHost || (port.toIntOrNull() ?: 22) != c.port
                    model.update {
                        it.copy(serverName = name.trim().ifEmpty { "Home server" }, host = host.trim(), tailscaleHost = tailscale.trim(),
                            port = port.toIntOrNull() ?: 22, username = user.trim(), useKey = useKey, keyPath = keyPath.trim(),
                            filesStart = start.trim().ifEmpty { "/" },
                            trusted = if (changedServer) emptySet() else it.trusted)
                    }
                    model.files.close()
                    model.testConnection()
                }, enabled = !model.testing && host.isNotBlank() && user.isNotBlank()) {
                    Text(if (model.testing) "Testing…" else "Save and test connection")
                }
                if (c.trusted.isNotEmpty()) {
                    Text("Trusted key: ${c.trusted.first().take(24)}…", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
        }
        Panel("Theme") {
            ThemePicker(c.theme, { id -> model.update { it.copy(theme = id) } }, isSystemInDarkTheme())
        }
        Panel("Health monitor") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(2, 5, 10, 30).forEach { s ->
                    FilterChip(c.healthSeconds == s, onClick = { model.update { it.copy(healthSeconds = s) } }, label = { Text("Every $s s") })
                }
            }
            Text("Health readings use the same SSH login: a read-only script is sent to the server's Python 3 each time. Nothing is installed there.",
                style = MaterialTheme.typography.bodySmall)
        }
        Panel("About") {
            InfoLine("Version", APP_VERSION)
            InfoLine("Settings folder", Paths.dir.absolutePath)
            InfoLine("Java", System.getProperty("java.version"))
        }
    }
}
