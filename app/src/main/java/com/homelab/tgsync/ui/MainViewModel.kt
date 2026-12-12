package com.homelab.tgsync.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.UntrustedHostException
import com.homelab.tgsync.core.describeError
import com.homelab.tgsync.data.History
import com.homelab.tgsync.data.HistoryEntry
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.sync.Scheduler
import com.homelab.tgsync.sync.SyncRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The server form as typed, before saving. */
data class ServerForm(
    val host: String,
    val port: String,
    val username: String,
    val remoteDir: String,
    val useKey: Boolean,
    val password: String,
    val privateKey: String,
    val passphrase: String
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    private val history = History.get(app)

    val progress = SyncRunner.progress
    val running = SyncRunner.running

    private val entriesState = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val entries = entriesState.asStateFlow()

    var folderUri by mutableStateOf(settings.folderUri)
        private set
    var paused by mutableStateOf(settings.paused)
        private set
    var autoSync by mutableStateOf(settings.autoSync)
        private set
    var intervalMinutes by mutableStateOf(settings.intervalMinutes)
        private set
    var allowMobile by mutableStateOf(settings.allowMobile)
        private set

    var form by mutableStateOf(
        with(settings) {
            ServerForm(host, port.toString(), username, remoteDir, useKey, password, privateKey, passphrase)
        }
    )
    var serverSummary by mutableStateOf(summary())
        private set
    var message by mutableStateOf<String?>(null)
    var untrusted by mutableStateOf<UntrustedHostException?>(null)
    var testing by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            history.revision.collect { entriesState.value = withContext(Dispatchers.IO) { history.recent() } }
        }
    }

    private fun summary() = "${settings.username}@${settings.host}:${settings.port} → ${settings.remoteDir}"

    /** Pause can also come from the notification. */
    fun refresh() {
        paused = settings.paused
    }

    fun syncNow() {
        if (folderUri == null) {
            message = "Choose the Telegram folder in Settings first."
            return
        }
        Scheduler.syncNow(getApplication())
        refresh()
    }

    fun pause() {
        Scheduler.pause(getApplication())
        refresh()
    }

    fun cancel() {
        Scheduler.cancel(getApplication())
        refresh()
    }

    fun scan() {
        viewModelScope.launch {
            message = try {
                val count = SyncRunner.scanOnly(getApplication())
                if (count == 0) "No video files found in the selected folder." else null
            } catch (e: Exception) {
                e.message ?: "Scan failed."
            }
        }
    }

    fun setFolder(uri: Uri) {
        getApplication<Application>().contentResolver
            .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        settings.folderUri = uri.toString()
        folderUri = settings.folderUri
        scan()
    }

    fun saveServer(): Boolean {
        val f = form
        val port = f.port.toIntOrNull()
        if (f.host.isBlank() || f.username.isBlank() || port == null || port !in 1..65535 ||
            !f.remoteDir.startsWith("/")
        ) {
            message = "Check the settings: host and username are required, port must be 1-65535, " +
                "and the folder must start with /."
            return false
        }
        settings.host = f.host
        settings.port = port
        settings.username = f.username
        settings.remoteDir = f.remoteDir
        settings.useKey = f.useKey
        settings.password = f.password
        settings.privateKey = f.privateKey
        settings.passphrase = f.passphrase
        serverSummary = summary()
        return true
    }

    fun testConnection() {
        if (testing) return
        testing = true
        viewModelScope.launch {
            try {
                message = withContext(Dispatchers.IO) { SftpRemote.test(settings.serverConfig()) }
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
        settings.trustedFingerprint = fingerprint
        untrusted = null
        testConnection()
    }

    fun setAutomation(auto: Boolean = autoSync, interval: Int = intervalMinutes, mobile: Boolean = allowMobile) {
        settings.autoSync = auto
        settings.intervalMinutes = interval
        settings.allowMobile = mobile
        autoSync = auto
        intervalMinutes = interval
        allowMobile = mobile
        Scheduler.applyPeriodic(getApplication())
    }

    fun clearHistory() = history.clear()
}
