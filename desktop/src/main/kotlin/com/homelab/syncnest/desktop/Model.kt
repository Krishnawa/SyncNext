package com.homelab.syncnest.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homelab.syncnest.ui.FileManagerState
import com.homelab.tgsync.core.Endpoint
import com.homelab.tgsync.core.FileFilter
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.Rates
import com.homelab.tgsync.core.ServerConfig
import com.homelab.tgsync.core.ServerMonitor
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.Snapshot
import com.homelab.tgsync.core.SourceFile
import com.homelab.tgsync.core.StopReason
import com.homelab.tgsync.core.SyncControl
import com.homelab.tgsync.core.SyncEngine
import com.homelab.tgsync.core.SyncOptions
import com.homelab.tgsync.core.SyncResult
import com.homelab.tgsync.core.UntrustedHostException
import com.homelab.tgsync.core.Volume
import com.homelab.tgsync.core.describeError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

/** A file on this computer. SyncNest only ever reads it. */
class LocalFile(private val file: File, override val relativePath: String) : SourceFile {
    override val name: String = file.name
    override val size: Long = file.length()
    override val lastModified: Long = file.lastModified()
    override fun open(offset: Long): InputStream {
        val raf = RandomAccessFile(file, "r")
        raf.seek(offset)
        return Channels.newInputStream(raf.channel)
    }
    override fun refresh(): Pair<Long, Long>? = if (file.isFile) file.length() to file.lastModified() else null
}

fun scanFolder(root: File, recursive: Boolean): List<SourceFile> {
    if (!root.isDirectory) return emptyList()
    val out = ArrayList<SourceFile>()
    fun walk(dir: File, prefix: String) {
        val children = dir.listFiles() ?: return
        for (f in children.sortedBy { it.name }) {
            if (f.name.startsWith(".")) continue
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            when {
                f.isFile -> out += LocalFile(f, prefix + f.name)
                f.isDirectory && recursive -> walk(f, prefix + f.name + "/")
            }
        }
    }
    walk(root, "")
    return out
}

sealed interface ServerState {
    data object NotConfigured : ServerState
    data object Checking : ServerState
    data class Online(val via: String, val host: String, val volume: Volume?) : ServerState
    data class Offline(val reason: String) : ServerState
}

data class SyncState(
    val folderId: String? = null,
    val progress: Progress = Progress(),
    val queued: List<String> = emptyList()
)

class Model(private val scope: CoroutineScope) {
    private val store = Store()
    val history = FileHistory()

    var config by mutableStateOf(store.load())
        private set
    var server by mutableStateOf<ServerState>(ServerState.NotConfigured)
        private set
    var sync by mutableStateOf(SyncState())
        private set
    var results by mutableStateOf<Map<String, SyncResult>>(emptyMap())
        private set
    var historyVersion by mutableStateOf(0)
        private set
    var message by mutableStateOf<String?>(null)
    var untrusted by mutableStateOf<UntrustedHostException?>(null)
    var testing by mutableStateOf(false)
        private set
    var password by mutableStateOf(Secrets.get("password").orEmpty())
    var passphrase by mutableStateOf(Secrets.get("passphrase").orEmpty())

    // Health
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var rates by mutableStateOf(Rates())
        private set
    var healthError by mutableStateOf<String?>(null)
        private set
    var healthOnline by mutableStateOf<Boolean?>(null)
        private set
    /** Recent readings for the live charts: time to (cpu, ram, down, up). */
    var series by mutableStateOf<List<Sample>>(emptyList())
        private set
    private var monitor: ServerMonitor? = null
    private var healthJob: Job? = null

    private var control: SyncControl? = null
    private var autoJob: Job? = null

    val files = FileManagerState(scope, ::connect) { config.filesStart }

    var webDesktopNote by mutableStateOf<String?>(null)

    /** The server's Web Desktop, opened in a window of its own through a local signed-in proxy. */
    val webDesktop = com.homelab.syncnest.ui.WebDesktopState(
        scope, ::connect, { config.username },
        object : com.homelab.syncnest.ui.WebDesktopStore {
            override var password: String
                get() = Secrets.get("webDesktopPassword").orEmpty()
                set(v) = Secrets.set("webDesktopPassword", v.ifEmpty { null })
            override var pin: String
                get() = Secrets.get("webDesktopPin").orEmpty()
                set(v) = Secrets.set("webDesktopPin", v.ifEmpty { null })
        },
        onOpen = { url ->
            webDesktopNote = runCatching { WebWindow.open(url) }.getOrElse { "Could not open a browser: ${it.message}" }
        }
    )

    data class Sample(val time: Long, val cpu: Double?, val ram: Double?, val down: Double?, val up: Double?, val temp: Double?)

    val configured get() = config.host.isNotBlank() && config.username.isNotBlank() && config.trusted.isNotEmpty()

    init {
        history.onChange = { historyVersion++ }
        scheduleAuto()
        refreshServer()
        if (config.syncOnStart && configured) scope.launch { delay(3000); syncAll() }
    }

    fun update(change: (Config) -> Config) {
        config = change(config)
        store.save(config)
    }

    fun serverConfig(c: Config = config): ServerConfig = ServerConfig(
        endpoints = listOf(Endpoint("Local", c.host), Endpoint("Tailscale", c.tailscaleHost)).filter { it.host.isNotBlank() },
        port = c.port,
        username = c.username,
        password = password.takeIf { !c.useKey && it.isNotEmpty() },
        privateKey = if (c.useKey && c.keyPath.isNotBlank()) File(c.keyPath).takeIf { it.isFile }?.readText() else null,
        passphrase = passphrase.takeIf { c.useKey && it.isNotEmpty() },
        trustedFingerprints = c.trusted
    )

    fun connect(): SftpRemote = SftpRemote.connect(serverConfig())

    fun saveSecrets() {
        Secrets.set("password", password.takeIf { !config.useKey })
        Secrets.set("passphrase", passphrase.takeIf { config.useKey })
    }

    fun refreshServer() {
        if (!configured) {
            server = ServerState.NotConfigured
            return
        }
        server = ServerState.Checking
        scope.launch {
            server = withContext(Dispatchers.IO) {
                try {
                    connect().use { r ->
                        val dir = config.folders.firstOrNull()?.remoteDir ?: config.filesStart
                        ServerState.Online(r.endpoint.label, r.endpoint.host, r.volume(dir) ?: r.volume("/"))
                    }
                } catch (e: Exception) {
                    ServerState.Offline(describeError(e))
                }
            }
        }
    }

    fun testConnection() {
        saveSecrets()
        testing = true
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    SftpRemote.test(serverConfig(), config.folders.map { it.remoteDir }.ifEmpty { listOf(config.filesStart) })
                } catch (e: UntrustedHostException) {
                    untrusted = e
                    null
                } catch (e: Exception) {
                    describeError(e)
                }
            }
            testing = false
            if (text != null) message = text
            refreshServer()
        }
    }

    fun trust(fingerprint: String) {
        untrusted = null
        update { it.copy(trusted = setOf(fingerprint)) }
        testConnection()
    }

    // ---- Sync ----

    fun saveFolder(folder: SyncFolder) = update { c ->
        val list = c.folders.toMutableList()
        val i = list.indexOfFirst { it.id == folder.id }
        if (i >= 0) list[i] = folder else list += folder
        c.copy(folders = list)
    }

    fun deleteFolder(id: String) = update { c -> c.copy(folders = c.folders.filter { it.id != id }) }

    fun syncAll() = enqueue(config.folders.filter { it.enabled }.map { it.id })

    fun syncNow(id: String) = enqueue(listOf(id))

    private fun enqueue(ids: List<String>) {
        if (!configured) {
            message = "Set up and test the server connection in Settings first."
            return
        }
        val running = sync.folderId != null
        sync = sync.copy(queued = (sync.queued + ids).distinct().filter { it != sync.folderId })
        if (!running) scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val next = sync.queued.firstOrNull() ?: break
            sync = sync.copy(folderId = next, queued = sync.queued.drop(1), progress = Progress())
            val folder = config.folders.firstOrNull { it.id == next } ?: continue
            val c = SyncControl().also { control = it }
            val result = withContext(Dispatchers.IO) { runSync(folder, c) }
            results = results + (folder.id to result)
            if (result.stopped == StopReason.CANCEL) {
                sync = sync.copy(queued = emptyList())
                break
            }
        }
        control = null
        sync = SyncState()
        refreshServer()
    }

    private fun runSync(folder: SyncFolder, c: SyncControl): SyncResult {
        val root = File(folder.localPath)
        if (!root.isDirectory) return SyncResult(Progress(), "The folder ${folder.localPath} is missing on this computer.")
        val filter = if (folder.extensions.isBlank()) FileFilter(null) else FileFilter.parse(folder.extensions)
        val options = SyncOptions(
            remoteDir = folder.remoteDir,
            destination = "${config.username}@${config.serverName}:${folder.remoteDir.trimEnd('/')}",
            filter = filter,
            verifyChecksum = folder.verifyChecksum
        )
        val files = scanFolder(root, folder.recursive)
        return SyncEngine(options, history, c, ::connect, onProgress = { p -> sync = sync.copy(progress = p) }).run(files)
    }

    fun stopSync() {
        control?.stop(StopReason.CANCEL)
    }

    fun setAutoSync(minutes: Int) {
        update { it.copy(autoSyncMinutes = minutes) }
        scheduleAuto()
    }

    private fun scheduleAuto() {
        autoJob?.cancel()
        val minutes = config.autoSyncMinutes
        if (minutes <= 0) return
        autoJob = scope.launch {
            while (isActive) {
                delay(minutes * 60_000L)
                if (configured && sync.folderId == null) syncAll()
            }
        }
    }

    // ---- Health ----

    fun startHealth() {
        if (healthJob?.isActive == true || !configured) return
        healthJob = scope.launch {
            val m = ServerMonitor(::connect).also { monitor = it }
            var previous: Snapshot? = null
            try {
                while (isActive) {
                    try {
                        val s = withContext(Dispatchers.IO) { m.read() }
                        val r = Rates.between(previous, s)
                        previous = s
                        snapshot = s
                        rates = r
                        healthOnline = true
                        healthError = null
                        val net = s.mainInterface?.let { r.network[it.name] }
                        series = (series + Sample(s.receivedAt, r.cpuPercent, s.memory.usedPercent, net?.down, net?.up,
                            s.cpuSensor?.celsius)).takeLast(180)
                    } catch (e: Exception) {
                        healthOnline = false
                        healthError = describeError(e)
                    }
                    delay(config.healthSeconds * 1000L)
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { m.close() }
            }
        }
    }

    fun stopHealth() {
        healthJob?.cancel()
        healthJob = null
    }

    fun shutdown() {
        control?.stop(StopReason.SYSTEM)
        stopHealth()
        files.close()
        webDesktop.close()
    }
}
