package com.homelab.syncnest.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homelab.tgsync.core.FileOpException
import com.homelab.tgsync.core.FileOps
import com.homelab.tgsync.core.OpProgress
import com.homelab.tgsync.core.RemoteEntry
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.describeError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/** A file chosen on this device to send to the server. */
class UploadItem(val name: String, val size: Long, val open: () -> InputStream)

/** Where downloads go: a folder on this device. Returns null if a file cannot be created. */
fun interface DownloadTarget {
    fun create(name: String): OutputStream?
}

enum class SortBy(val label: String) { NAME("Name"), SIZE("Size"), DATE("Date modified") }

data class Clip(val paths: List<String>, val cut: Boolean, val fromDir: String)

data class Busy(val title: String, val progress: OpProgress? = null)

sealed interface FmDialog {
    data object NewFolder : FmDialog
    data class Rename(val entry: RemoteEntry) : FmDialog
    data class Delete(val entries: List<RemoteEntry>) : FmDialog
    data class Properties(val entry: RemoteEntry) : FmDialog
}

/**
 * Everything the file manager screen shows and does. Works on one reused SSH login; all server
 * work happens off the main thread and one operation runs at a time.
 */
class FileManagerState(
    private val scope: CoroutineScope,
    private val connect: () -> SftpRemote,
    private val startDir: () -> String? = { null }
) {
    var dir by mutableStateOf("")
        private set
    var entries by mutableStateOf<List<RemoteEntry>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var selected by mutableStateOf<Set<String>>(emptySet())
        private set
    var clip by mutableStateOf<Clip?>(null)
        private set
    var busy by mutableStateOf<Busy?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var dialog by mutableStateOf<FmDialog?>(null)
    var filter by mutableStateOf("")
    var showHidden by mutableStateOf(false)
    var sortBy by mutableStateOf(SortBy.NAME)
    var descending by mutableStateOf(false)
    /** True when the last navigation went deeper; screens use it to pick the slide direction. */
    var forward by mutableStateOf(true)
        private set

    private var remote: SftpRemote? = null
    private val lock = Mutex()
    @Volatile private var cancelled = false
    private var started = false

    val visible: List<RemoteEntry>
        get() {
            val text = filter.trim().lowercase()
            val shown = entries.filter {
                !it.name.endsWith(".syncnest.part") &&
                    (showHidden || !it.name.startsWith(".")) &&
                    (text.isEmpty() || text in it.name.lowercase())
            }
            val order = when (sortBy) {
                SortBy.NAME -> compareBy<RemoteEntry> { it.name.lowercase() }
                SortBy.SIZE -> compareBy { it.size }
                SortBy.DATE -> compareBy { it.modified }
            }
            val sorted = shown.sortedWith(if (descending) order.reversed() else order)
            return sorted.filter { it.isDirectory } + sorted.filter { !it.isDirectory }
        }

    val selectedEntries get() = entries.filter { it.path in selected }

    /** Opens the start folder the first time the screen is shown. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            val first = startDir()?.takeIf { it.isNotBlank() }
            val home = runCatching { server { r -> if (first != null && r.isDirectory(first)) first else r.home() } }
                .getOrElse { e ->
                    error = describeError(e)
                    started = false
                    return@launch
                }
            open(home)
        }
    }

    fun open(path: String) {
        val target = path.trimEnd('/').ifEmpty { "/" }
        forward = target.length >= dir.length
        load(target, clearSelection = true)
    }

    fun up() {
        if (dir == "/" || dir.isEmpty()) return
        open(FileOps.parent(dir))
    }

    fun refresh() = load(dir.ifEmpty { "/" }, clearSelection = false)

    private fun load(target: String, clearSelection: Boolean) {
        scope.launch {
            loading = true
            error = null
            try {
                val list = server { FileOps(it).list(target) }
                dir = target
                entries = list
                selected = if (clearSelection) emptySet() else selected.filter { s -> list.any { it.path == s } }.toSet()
            } catch (e: Exception) {
                if (dir.isEmpty()) dir = target
                error = describeError(e)
            } finally {
                loading = false
            }
        }
    }

    fun toggle(entry: RemoteEntry) {
        selected = if (entry.path in selected) selected - entry.path else selected + entry.path
    }

    fun selectAll() {
        selected = visible.map { it.path }.toSet()
    }

    fun clearSelection() {
        selected = emptySet()
    }

    fun copy(paths: List<String> = selected.toList()) {
        if (paths.isEmpty()) return
        clip = Clip(paths, cut = false, fromDir = dir)
        message = "${count(paths.size)} copied. Open a folder and choose Paste."
        clearSelection()
    }

    fun cut(paths: List<String> = selected.toList()) {
        if (paths.isEmpty()) return
        clip = Clip(paths, cut = true, fromDir = dir)
        message = "${count(paths.size)} ready to move. Open a folder and choose Paste."
        clearSelection()
    }

    fun clearClip() {
        clip = null
    }

    fun paste() {
        val c = clip ?: return
        val dest = dir
        operation(if (c.cut) "Moving ${count(c.paths.size)}" else "Copying ${count(c.paths.size)}") { ops ->
            if (c.cut) {
                ops.move(c.paths, dest)
                clip = null
                "Moved ${count(c.paths.size)} here."
            } else {
                ops.copy(c.paths, dest)
                "Copied ${count(c.paths.size)} here."
            }
        }
    }

    /** Moves items onto a folder in view (for drag and drop, or "Move to"). */
    fun moveInto(paths: List<String>, folder: String) {
        operation("Moving ${count(paths.size)}") { ops ->
            ops.move(paths, folder)
            "Moved ${count(paths.size)} to ${FileOps.name(folder)}."
        }
    }

    fun requestDelete(list: List<RemoteEntry> = selectedEntries) {
        if (list.isNotEmpty()) dialog = FmDialog.Delete(list)
    }

    fun requestRename(entry: RemoteEntry? = selectedEntries.singleOrNull()) {
        if (entry != null) dialog = FmDialog.Rename(entry)
    }

    fun delete(list: List<RemoteEntry>) {
        dialog = null
        operation("Deleting ${count(list.size)}") { ops ->
            ops.delete(list.map { it.path })
            "Deleted ${count(list.size)}."
        }
    }

    fun rename(entry: RemoteEntry, name: String) {
        dialog = null
        operation("Renaming") { ops ->
            ops.rename(entry.path, name)
            "Renamed to ${name.trim()}."
        }
    }

    fun newFolder(name: String) {
        dialog = null
        val here = dir
        operation("Creating folder") { ops ->
            ops.makeFolder(here, name)
            "Created ${name.trim()}."
        }
    }

    fun upload(items: List<UploadItem>) {
        if (items.isEmpty()) return
        val here = dir
        operation("Uploading ${count(items.size)}") { ops ->
            items.forEach { item -> item.open().use { ops.upload(it, item.size, here, item.name) } }
            "Uploaded ${count(items.size)}."
        }
    }

    fun download(list: List<RemoteEntry>, target: DownloadTarget) {
        val files = list.filter { !it.isDirectory }
        if (files.isEmpty()) {
            message = "Pick files to download (folders are skipped)."
            return
        }
        operation("Downloading ${count(files.size)}", refreshAfter = false) { ops ->
            files.forEach { f ->
                val out = target.create(f.name) ?: throw FileOpException("Could not create ${f.name} on this device.")
                out.use { ops.download(f.path, it) }
            }
            clearSelection()
            "Downloaded ${count(files.size)}" + if (files.size < list.size) " (folders skipped)." else "."
        }
    }

    fun cancel() {
        cancelled = true
    }

    fun close() {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                runCatching { remote?.close() }
                remote = null
            }
            started = false
        }
    }

    private fun operation(title: String, refreshAfter: Boolean = true, block: (FileOps) -> String) {
        if (busy != null) {
            message = "Wait for the current operation to finish."
            return
        }
        cancelled = false
        busy = Busy(title)
        scope.launch {
            try {
                message = server { r ->
                    block(FileOps(r, stopped = { cancelled }, onProgress = { busy = Busy(title, it) }))
                }
            } catch (e: Exception) {
                message = describeError(e)
            } finally {
                busy = null
                if (refreshAfter) refresh()
            }
        }
    }

    /**
     * Runs on a background thread with the shared login, reconnecting first if it has dropped.
     * Nothing is retried after it started, so an operation can never run twice.
     */
    private suspend fun <T> server(block: (SftpRemote) -> T): T = withContext(Dispatchers.IO) {
        idleJob?.cancel()
        try {
            serverLocked(block)
        } finally {
            disconnectWhenIdle()
        }
    }

    private var idleJob: kotlinx.coroutines.Job? = null

    /**
     * Ends the SSH login after [IDLE_MS] without a request, so the server keeps no process for a
     * file manager that is just being looked at. The next request logs in again.
     */
    private fun disconnectWhenIdle() {
        idleJob?.cancel()
        idleJob = scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(IDLE_MS)
            lock.withLock {
                runCatching { remote?.close() }
                remote = null
            }
        }
    }

    private suspend fun <T> serverLocked(block: (SftpRemote) -> T): T = run {
        lock.withLock {
            val current = remote?.takeIf { it.isAlive } ?: run {
                runCatching { remote?.close() }
                remote = null
                connect().also { remote = it }
            }
            try {
                block(current)
            } catch (e: Exception) {
                if (!current.isAlive) {
                    runCatching { current.close() }
                    remote = null
                }
                throw e
            }
        }
    }

    companion object {
        const val IDLE_MS = 90_000L
        fun count(n: Int) = if (n == 1) "1 item" else "$n items"
    }
}
