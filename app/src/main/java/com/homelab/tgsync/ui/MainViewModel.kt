package com.homelab.tgsync.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.homelab.tgsync.core.FolderStats
import com.homelab.tgsync.core.ModuleType
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.UntrustedHostException
import com.homelab.tgsync.core.Volume
import com.homelab.tgsync.core.describeError
import com.homelab.tgsync.data.ALL_PHOTOS
import com.homelab.tgsync.data.ConnectionMode
import com.homelab.tgsync.data.HistoryDatabase
import com.homelab.tgsync.data.HistoryEntity
import com.homelab.tgsync.data.Profile
import com.homelab.tgsync.data.Profiles
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.data.Sources
import com.homelab.tgsync.data.Totals
import com.homelab.tgsync.health.HealthRepository
import com.homelab.tgsync.health.HealthWorker
import com.homelab.tgsync.sync.Scheduler
import com.homelab.tgsync.sync.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The server form as typed, before saving. */
data class ServerForm(
    val serverName: String,
    val host: String,
    val tailscaleHost: String,
    val magicDnsHost: String,
    val mode: ConnectionMode,
    val port: String,
    val username: String,
    val useKey: Boolean,
    val password: String,
    val privateKey: String,
    val passphrase: String
)

sealed interface ServerState {
    data object NotConfigured : ServerState
    data object Checking : ServerState
    data class Online(val via: String, val host: String, val volume: Volume?) : ServerState
    data class Offline(val reason: String) : ServerState
}

data class FolderUsage(val name: String, val dir: String, val stats: FolderStats?, val volume: Volume?)

data class StorageState(
    val loading: Boolean = false,
    val folders: List<FolderUsage> = emptyList(),
    val error: String? = null,
    val checkedAt: Long = 0
)

data class ScanResult(val files: Int, val bytes: Long, val thumbnails: List<Uri>)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    private val store = Profiles.get(app)
    private val dao = HistoryDatabase.get(app).dao()

    val health = HealthRepository.get(app)
    val profiles = store.all
    val progress = SyncManager.progress
    val current = SyncManager.current
    val queue = SyncManager.queue
    val items = SyncManager.items
    val last = SyncManager.last
    val history = dao.recent(500).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<HistoryEntity>())
    val totals = dao.totals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<Totals>())

    var server by mutableStateOf<ServerState>(ServerState.NotConfigured)
        private set
    var storage by mutableStateOf(StorageState())
        private set
    var scans by mutableStateOf<Map<String, ScanResult>>(emptyMap())
        private set
    var form by mutableStateOf(readForm())
    var message by mutableStateOf<String?>(null)
    var untrusted by mutableStateOf<UntrustedHostException?>(null)
    var testing by mutableStateOf(false)
        private set

    /** The colour theme; the whole app recomposes (with a colour fade) when it changes. */
    var theme by mutableStateOf(settings.theme)
        private set

    fun chooseTheme(id: String) {
        settings.theme = id
        theme = id
    }

    /** The server file manager, sharing the sync login and its pinned server key. */
    val files = com.homelab.syncnest.ui.FileManagerState(
        viewModelScope,
        connect = { SftpRemote.connect(settings.serverConfig()) },
        startDir = { settings.filesStart }
    )

    /** The Web Desktop page being shown inside the app, or null. */
    var webDesktopUrl by mutableStateOf<String?>(null)
    /** The page title; noVNC puts the desktop's name in it once connected. */
    var webDesktopTitle by mutableStateOf("")

    val webDesktop = com.homelab.syncnest.ui.WebDesktopState(
        viewModelScope,
        connect = { SftpRemote.connect(settings.serverConfig()) },
        sshUser = { settings.username },
        store = object : com.homelab.syncnest.ui.WebDesktopStore {
            override var password: String
                get() = settings.webDesktopPassword
                set(v) { settings.webDesktopPassword = v }
            override var pin: String
                get() = settings.webDesktopPin
                set(v) { settings.webDesktopPin = v }
        },
        onOpen = { url -> webDesktopUrl = url },
        log = { android.util.Log.d("SyncNestWeb", it) }
    )

    init {
        SyncManager.load(app)
    }

    override fun onCleared() {
        webDesktop.close()
        files.close()
        super.onCleared()
    }

    private fun readForm() = with(settings) {
        ServerForm(
            serverName, host, tailscaleHost, magicDnsHost, connectionMode, port.toString(), username,
            useKey, password, privateKey, passphrase
        )
    }

    private val configured get() = settings.hasCredentials && settings.trustedFingerprints.isNotEmpty()

    /** Runs outside the screen's scope, which is already gone when the screen is left. */
    fun disconnectHealth() {
        viewModelScope.launch { health.disconnect() }
    }

    fun refreshServer() {
        if (server == ServerState.Checking) return
        if (!configured) {
            server = ServerState.NotConfigured
            return
        }
        server = ServerState.Checking
        viewModelScope.launch {
            server = withContext(Dispatchers.IO) {
                try {
                    SftpRemote.connect(settings.serverConfig()).use { remote ->
                        val movies = profiles.value.firstOrNull()?.remoteDir ?: ModuleType.MOVIES.defaultRemoteDir
                        ServerState.Online(remote.endpoint.label, remote.endpoint.host, remote.volume(movies))
                    }
                } catch (e: Exception) {
                    ServerState.Offline(describeError(e))
                }
            }
        }
    }

    /** Disk space and folder sizes, read over SFTP. Nothing on the server is changed. */
    fun refreshStorage() {
        if (storage.loading) return
        if (!configured) {
            storage = StorageState(error = "Set up the server and test the connection first.")
            return
        }
        storage = storage.copy(loading = true, error = null)
        val modules = profiles.value
        viewModelScope.launch {
            storage = withContext(Dispatchers.IO) {
                try {
                    SftpRemote.connect(settings.serverConfig()).use { remote ->
                        val folders = modules.map {
                            FolderUsage(it.name, it.remoteDir, remote.folderStats(it.remoteDir), remote.volume(it.remoteDir))
                        }
                        StorageState(folders = folders, checkedAt = System.currentTimeMillis())
                    }
                } catch (e: Exception) {
                    storage.copy(loading = false, error = describeError(e))
                }
            }
        }
    }

    fun update(id: String, change: (Profile) -> Profile) {
        store.update(id, change)
        Scheduler.applyPeriodic(getApplication())
    }

    fun setFolder(id: String, uri: Uri) {
        getApplication<Application>().contentResolver
            .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        update(id) { it.copy(folderUri = uri.toString()) }
        scan(id)
    }

    fun useAllPhotos(id: String) {
        update(id) { it.copy(folderUri = ALL_PHOTOS) }
        scan(id)
    }

    fun addProfile(name: String): String = store.addCustom(name).id

    fun deleteProfile(id: String) {
        Scheduler.forget(getApplication(), id)
        store.remove(id)
    }

    fun scan(id: String) {
        val profile = store.get(id) ?: return
        viewModelScope.launch {
            try {
                val files = withContext(Dispatchers.IO) { Sources.scan(getApplication(), profile) }
                scans = scans + (id to ScanResult(
                    files.size, files.sumOf { it.size },
                    if (profile.type == ModuleType.PHOTOS) {
                        files.sortedByDescending { it.lastModified }.take(30).map { it.uri }
                    } else emptyList()
                ))
                if (files.isEmpty()) message = "No matching files found in the ${profile.name} source."
            } catch (e: Exception) {
                message = e.message ?: "Scan failed."
            }
        }
    }

    fun syncNow(id: String) {
        if (store.get(id)?.folderUri == null) message = "Choose a source folder first."
        Scheduler.syncNow(getApplication(), id)
    }

    fun syncAll() {
        if (profiles.value.none { it.ready }) message = "Choose a source folder for at least one module first."
        Scheduler.syncAll(getApplication())
    }

    fun pause(id: String) = Scheduler.pause(getApplication(), id)
    fun cancel(id: String) = Scheduler.cancel(getApplication(), id)
    fun cancelAll() = Scheduler.cancelAll(getApplication())

    fun clearHistory(moduleId: String) {
        viewModelScope.launch(Dispatchers.IO) { dao.clear(moduleId) }
    }

    fun saveServer(): Boolean {
        val f = form
        val port = f.port.toIntOrNull()
        val hosts = listOf(f.host, f.tailscaleHost, f.magicDnsHost).map { it.trim() }.filter { it.isNotEmpty() }
        val problem = when {
            f.host.isBlank() || f.username.isBlank() -> "The local address and username are required."
            port == null || port !in 1..65535 -> "The port must be between 1 and 65535."
            hosts.any { !Settings.isPrivateAddress(it) } ->
                "That is a public internet address. Use your LAN or Tailscale address, and do not expose SSH to the internet."
            else -> null
        }
        if (problem != null) {
            message = problem
            return false
        }
        settings.serverName = f.serverName.ifBlank { "homelab" }
        settings.host = f.host
        settings.tailscaleHost = f.tailscaleHost
        settings.magicDnsHost = f.magicDnsHost
        settings.connectionMode = f.mode
        settings.port = port!!
        settings.username = f.username
        settings.useKey = f.useKey
        settings.password = f.password
        settings.privateKey = f.privateKey
        settings.passphrase = f.passphrase
        return true
    }

    fun testConnection() {
        files.close()
        if (testing) return
        testing = true
        val folders = profiles.value.filter { it.enabled }.map { it.remoteDir }
        viewModelScope.launch {
            try {
                message = withContext(Dispatchers.IO) { SftpRemote.test(settings.serverConfig(), folders) }
                server = ServerState.NotConfigured
                refreshServer()
                HealthWorker.apply(getApplication())
            } catch (e: UntrustedHostException) {
                untrusted = e
            } catch (e: Exception) {
                message = describeError(e)
            } finally {
                testing = false
            }
        }
    }

    fun trust(fingerprint: String) {
        settings.trust(fingerprint)
        untrusted = null
        testConnection()
    }
}
