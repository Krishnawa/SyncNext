package com.homelab.syncnest.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.FileOps
import com.homelab.tgsync.core.RemoteEntry

private val VIDEO = setOf("mkv", "mp4", "avi", "mov", "wmv", "m4v", "webm", "mpeg", "mpg", "ts")
private val AUDIO = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "alac", "aiff", "wma")
private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "tif", "tiff", "dng", "svg")
private val ARCHIVE = setOf("zip", "tar", "gz", "tgz", "xz", "7z", "rar", "bz2", "zst", "iso", "deb")
private val DOCUMENT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "epub", "md", "srt", "nfo")

@Composable
private fun kindOf(e: RemoteEntry): Pair<ImageVector, Color> {
    val ext = e.name.substringAfterLast('.', "").lowercase()
    val scheme = MaterialTheme.colorScheme
    return when {
        e.isDirectory -> AppIcons.Folder to scheme.primary
        e.isLink -> AppIcons.Link to scheme.outline
        ext in VIDEO -> AppIcons.Movie to Color(0xFFE5534B)
        ext in AUDIO -> AppIcons.Music to Color(0xFFB65FD6)
        ext in IMAGE -> AppIcons.Image to Color(0xFF2FA36B)
        ext in ARCHIVE -> AppIcons.Archive to Color(0xFFD4892A)
        ext in DOCUMENT -> AppIcons.Description to Color(0xFF3D8BE0)
        else -> AppIcons.File to scheme.onSurfaceVariant
    }
}

/**
 * The server file manager. [onUpload] asks the platform to pick files and pass them to
 * [FileManagerState.upload]; [onDownload] asks it for a folder and calls [FileManagerState.download].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileManagerScreen(
    state: FileManagerState,
    onUpload: () -> Unit,
    onDownload: (List<RemoteEntry>) -> Unit,
    modifier: Modifier = Modifier,
    showMessage: (String) -> Unit = {}
) {
    LaunchedEffect(Unit) { state.start() }
    LaunchedEffect(state.message) {
        state.message?.let { showMessage(it) }
    }

    Column(modifier.fillMaxSize()) {
        Toolbar(state, onUpload)
        AnimatedVisibility(state.clip != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            state.clip?.let { ClipBanner(state, it) }
        }
        AnimatedVisibility(state.busy != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            state.busy?.let { BusyCard(it, state::cancel) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = state.dir,
                transitionSpec = {
                    val dir = if (state.forward) 1 else -1
                    (slideInHorizontally(tween(320)) { it / 4 * dir } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(260)) { -it / 4 * dir } + fadeOut(tween(200)))
                },
                label = "folder"
            ) { shownDir ->
                if (shownDir == state.dir) FolderList(state, onDownload) else Box(Modifier.fillMaxSize())
            }
            if (state.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }
        AnimatedVisibility(
            state.selected.isNotEmpty(),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            SelectionBar(state, onDownload)
        }
    }
    Dialogs(state)
}

@Composable
private fun Toolbar(state: FileManagerState, onUpload: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = state::up, enabled = state.dir != "/" && state.dir.isNotEmpty()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up one folder")
            }
            Breadcrumbs(state, Modifier.weight(1f))
            IconButton(onClick = { searching = !searching; if (!searching) state.filter = "" }) {
                Icon(Icons.Filled.Search, "Search this folder")
            }
            IconButton(onClick = state::refresh) { Icon(Icons.Filled.Refresh, "Refresh") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("New folder") }, leadingIcon = { Icon(AppIcons.NewFolder, null) },
                        onClick = { menu = false; state.dialog = FmDialog.NewFolder })
                    DropdownMenuItem(text = { Text("Upload files here") }, leadingIcon = { Icon(AppIcons.Upload, null) },
                        onClick = { menu = false; onUpload() })
                    DropdownMenuItem(text = { Text("Select all") }, leadingIcon = { Icon(AppIcons.SelectAll, null) },
                        onClick = { menu = false; state.selectAll() })
                    HorizontalDivider()
                    SortBy.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text("Sort by ${s.label.lowercase()}") },
                            leadingIcon = { if (state.sortBy == s) Icon(Icons.Filled.Check, null) else Spacer(Modifier.size(24.dp)) },
                            onClick = {
                                if (state.sortBy == s) state.descending = !state.descending else { state.sortBy = s; state.descending = false }
                                menu = false
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (state.showHidden) "Hide hidden files" else "Show hidden files") },
                        leadingIcon = { Icon(AppIcons.Visibility, null) },
                        onClick = { menu = false; state.showHidden = !state.showHidden }
                    )
                }
            }
        }
        AnimatedVisibility(searching) {
            OutlinedTextField(
                state.filter, { state.filter = it },
                placeholder = { Text("Filter by name") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { state.dialog = FmDialog.NewFolder }, label = { Text("New folder") },
                leadingIcon = { Icon(AppIcons.NewFolder, null, Modifier.size(18.dp)) })
            AssistChip(onClick = onUpload, label = { Text("Upload") },
                leadingIcon = { Icon(AppIcons.Upload, null, Modifier.size(18.dp)) })
            AnimatedVisibility(state.clip != null, enter = scaleIn() + fadeIn(), exit = fadeOut()) {
                AssistChip(onClick = state::paste, label = { Text("Paste") },
                    leadingIcon = { Icon(AppIcons.Paste, null, Modifier.size(18.dp)) })
            }
        }
    }
}

@Composable
private fun Breadcrumbs(state: FileManagerState, modifier: Modifier) {
    val crumbs = FileOps.crumbs(state.dir.ifEmpty { "/" })
    val list = rememberLazyListState()
    LaunchedEffect(crumbs.size) { if (crumbs.isNotEmpty()) list.animateScrollToItem(crumbs.lastIndex) }
    LazyRow(modifier, state = list, verticalAlignment = Alignment.CenterVertically) {
        itemsIndexed(crumbs, key = { _, c -> c.second }) { index, (name, path) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.animateItem()) {
                if (index > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.outline)
                val last = index == crumbs.lastIndex
                TextButton(onClick = { state.open(path) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text(
                        if (path == "/") "Server" else name,
                        fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderList(state: FileManagerState, onDownload: (List<RemoteEntry>) -> Unit) {
    val items = state.visible
    when {
        state.error != null && items.isEmpty() -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { if (state.dir.isEmpty()) state.start() else state.refresh() }) { Text("Try again") }
        }
        items.isEmpty() && !state.loading -> Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(AppIcons.Folder, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outlineVariant)
            Text(if (state.filter.isBlank()) "This folder is empty" else "Nothing matches \"${state.filter}\"",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(items, key = { it.path }) { entry ->
                EntryRow(state, entry, onDownload, Modifier.animateItem())
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(state: FileManagerState, entry: RemoteEntry, onDownload: (List<RemoteEntry>) -> Unit, modifier: Modifier) {
    val chosen = entry.path in state.selected
    val selecting = state.selected.isNotEmpty()
    val cutting = state.clip?.let { it.cut && entry.path in it.paths } == true
    val background by animateColorAsState(
        if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, tween(220), label = "row"
    )
    var menu by remember { mutableStateOf(false) }
    val (icon, tint) = kindOf(entry)

    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(background)
            .combinedClickable(
                onClick = {
                    when {
                        selecting -> state.toggle(entry)
                        entry.isDirectory -> state.open(entry.path)
                        else -> state.toggle(entry)
                    }
                },
                onDoubleClick = { if (entry.isDirectory) state.open(entry.path) else state.dialog = FmDialog.Properties(entry) },
                onLongClick = { state.toggle(entry) }
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AnimatedVisibility(selecting) {
            Checkbox(chosen, onCheckedChange = { state.toggle(entry) })
        }
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = tint.copy(alpha = if (cutting) 0.4f else 1f), modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (cutting) 0.5f else 1f))
            Text(
                listOfNotNull(
                    if (entry.isDirectory) "Folder" else Fmt.bytes(entry.size),
                    Fmt.time(entry.modified),
                    if (entry.isLink) "link" else null
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Actions for ${entry.name}") }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                if (entry.isDirectory) {
                    DropdownMenuItem(text = { Text("Open") }, leadingIcon = { Icon(AppIcons.Folder, null) },
                        onClick = { menu = false; state.open(entry.path) })
                }
                DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(AppIcons.Copy, null) },
                    onClick = { menu = false; state.copy(listOf(entry.path)) })
                DropdownMenuItem(text = { Text("Cut (move)") }, leadingIcon = { Icon(AppIcons.Cut, null) },
                    onClick = { menu = false; state.cut(listOf(entry.path)) })
                if (entry.isDirectory && state.clip != null) {
                    DropdownMenuItem(text = { Text("Paste into this folder") }, leadingIcon = { Icon(AppIcons.Paste, null) },
                        onClick = {
                            menu = false
                            val c = state.clip!!
                            if (c.cut) state.moveInto(c.paths, entry.path).also { state.clearClip() }
                            else state.message = "Open the folder, then choose Paste to copy into it."
                        })
                }
                DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                    onClick = { menu = false; state.requestRename(entry) })
                if (!entry.isDirectory) {
                    DropdownMenuItem(text = { Text("Download") }, leadingIcon = { Icon(AppIcons.Download, null) },
                        onClick = { menu = false; onDownload(listOf(entry)) })
                }
                DropdownMenuItem(text = { Text("Properties") }, leadingIcon = { Icon(Icons.Filled.Info, null) },
                    onClick = { menu = false; state.dialog = FmDialog.Properties(entry) })
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; state.requestDelete(listOf(entry)) }
                )
            }
        }
    }
}

@Composable
private fun ClipBanner(state: FileManagerState, clip: Clip) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (clip.cut) AppIcons.Cut else AppIcons.Copy, null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                "${FileManagerState.count(clip.paths.size)} to ${if (clip.cut) "move" else "copy"}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium
            )
            TextButton(onClick = state::paste, enabled = state.busy == null) { Text("Paste here") }
            IconButton(onClick = state::clearClip) { Icon(Icons.Filled.Close, "Clear clipboard") }
        }
    }
}

@Composable
private fun BusyCard(busy: Busy, cancel: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(busy.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = cancel) { Text("Cancel") }
            }
            val p = busy.progress
            if (p != null && p.current.isNotEmpty()) {
                Text(p.current, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            if (p != null && p.total > 0) {
                val fraction = (p.done.toFloat() / p.total).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Text("${Fmt.bytes(p.done)} of ${Fmt.bytes(p.total)}", style = MaterialTheme.typography.labelSmall)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SelectionBar(state: FileManagerState, onDownload: (List<RemoteEntry>) -> Unit) {
    Surface(tonalElevation = 6.dp, shadowElevation = 8.dp, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = state::clearSelection) { Icon(Icons.Filled.Close, "Clear selection") }
            Text("${state.selected.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = { state.copy() }) { Icon(AppIcons.Copy, "Copy") }
            IconButton(onClick = { state.cut() }) { Icon(AppIcons.Cut, "Cut") }
            if (state.selected.size == 1) IconButton(onClick = { state.requestRename() }) { Icon(Icons.Filled.Edit, "Rename") }
            IconButton(onClick = { onDownload(state.selectedEntries) }) { Icon(AppIcons.Download, "Download") }
            IconButton(onClick = { state.requestDelete() }) {
                Icon(Icons.Filled.Delete, "Delete", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun Dialogs(state: FileManagerState) {
    when (val d = state.dialog) {
        null -> {}
        FmDialog.NewFolder -> NameDialog("New folder", "", "Create", { state.dialog = null }) { state.newFolder(it) }
        is FmDialog.Rename -> NameDialog("Rename", d.entry.name, "Rename", { state.dialog = null }) { state.rename(d.entry, it) }
        is FmDialog.Delete -> AlertDialog(
            onDismissRequest = { state.dialog = null },
            icon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete ${FileManagerState.count(d.entries.size)}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    d.entries.take(5).forEach { Text("• ${it.name}" + if (it.isDirectory) " (folder and everything in it)" else "") }
                    if (d.entries.size > 5) Text("and ${d.entries.size - 5} more")
                    Spacer(Modifier.height(6.dp))
                    Text("This permanently deletes them from the server. It cannot be undone.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(onClick = { state.delete(d.entries) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { state.dialog = null }) { Text("Cancel") } }
        )
        is FmDialog.Properties -> AlertDialog(
            onDismissRequest = { state.dialog = null },
            title = { Text(d.entry.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoLine("Type", when { d.entry.isLink -> "Link"; d.entry.isDirectory -> "Folder"; else -> "File" })
                    InfoLine("Location", FileOps.parent(d.entry.path))
                    if (!d.entry.isDirectory) InfoLine("Size", "${Fmt.bytes(d.entry.size)} (${d.entry.size} bytes)")
                    InfoLine("Modified", Fmt.time(d.entry.modified))
                    InfoLine("Permissions", d.entry.permissions)
                }
            },
            confirmButton = { TextButton(onClick = { state.dialog = null }) { Text("Close") } }
        )
    }
}

@Composable
private fun NameDialog(title: String, initial: String, action: String, dismiss: () -> Unit, done: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val valid = text.isNotBlank() && '/' !in text && text.trim() != "." && text.trim() != ".."
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") },
                isError = text.isNotEmpty() && !valid,
                supportingText = { if (text.isNotEmpty() && !valid) Text("Names cannot contain /") })
        },
        confirmButton = { Button(onClick = { done(text) }, enabled = valid && text != initial) { Text(action) } },
        dismissButton = { OutlinedButton(onClick = dismiss) { Text("Cancel") } }
    )
}
