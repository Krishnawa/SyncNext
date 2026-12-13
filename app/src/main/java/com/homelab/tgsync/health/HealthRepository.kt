package com.homelab.tgsync.health

import android.content.Context
import com.homelab.tgsync.core.MonitorUnavailableException
import com.homelab.tgsync.core.Rates
import com.homelab.tgsync.core.ServerConfig
import com.homelab.tgsync.core.ServerMonitor
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.Snapshot
import com.homelab.tgsync.core.SnapshotParser
import com.homelab.tgsync.core.describeError
import com.homelab.tgsync.data.HealthDatabase
import com.homelab.tgsync.data.SampleEntity
import com.homelab.tgsync.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File

data class HealthState(
    val configured: Boolean = true,
    val refreshing: Boolean = false,
    /** The newest reading there is; it may be old, see [online] and its receivedAt. */
    val snapshot: Snapshot? = null,
    val rates: Rates = Rates(),
    /** Null until the first attempt has finished. */
    val online: Boolean? = null,
    val error: String? = null,
    /** How the server was reached, for example "Local". */
    val via: String = "",
    val host: String = "",
    /** Changes whenever a sample is stored, so graphs know to reload. */
    val storedAt: Long = 0
)

/** The single source of health data, shared by the screen and the background sampler. */
class HealthRepository private constructor(context: Context) {
    private val app = context.applicationContext
    private val dao = HealthDatabase.get(app).dao()
    private val cache = File(app.filesDir, "health-last.json")
    private val mutex = Mutex()
    private var monitor: ServerMonitor? = null
    private var monitorConfig: ServerConfig? = null
    private var previous: Snapshot? = null
    private var lastStored = 0L

    private val mutableState = MutableStateFlow(HealthState())
    val state: StateFlow<HealthState> = mutableState

    private fun serverKey(settings: Settings) = "${settings.username}@${settings.host}:${settings.port}"

    /** Takes one reading. A call while another is running does nothing. */
    suspend fun refresh() {
        if (!mutex.tryLock()) return
        try {
            withContext(Dispatchers.IO) { read() }
        } finally {
            mutex.unlock()
            mutableState.value = mutableState.value.copy(refreshing = false)
        }
    }

    private suspend fun read() {
        val settings = Settings(app)
        if (!settings.isConfigured) {
            mutableState.value = HealthState(configured = false)
            return
        }
        val config = settings.serverConfig()
        if (config != monitorConfig) {
            monitor?.close()
            monitor = ServerMonitor({ SftpRemote.connect(config) })
            // The server or login changed: nothing measured before applies.
            monitorConfig = config
            previous = null
            mutableState.value = HealthState()
        }
        val active = monitor!!
        if (mutableState.value.snapshot == null) {
            mutableState.value = mutableState.value.copy(snapshot = cached(serverKey(settings)))
        }
        mutableState.value = mutableState.value.copy(configured = true, refreshing = true)
        try {
            var current = active.read()
            var before = previous
            if (before == null || current.monotonic - before.monotonic !in 0.0..120.0) {
                // Speeds and CPU use need two readings a moment apart.
                before = current
                delay(1000)
                current = active.read()
            }
            val rates = Rates.between(before, current)
            previous = current
            store(settings, current, rates)
            cache.writeText("${serverKey(settings)}\n${current.receivedAt}\n${active.lastReport}")
            mutableState.value = mutableState.value.copy(
                snapshot = current, rates = rates, online = true, error = null,
                via = active.endpoint?.label.orEmpty(), host = active.endpoint?.host.orEmpty(), storedAt = lastStored
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: MonitorUnavailableException) {
            previous = null
            mutableState.value = mutableState.value.copy(online = true, error = e.message)
        } catch (e: Exception) {
            previous = null
            mutableState.value = mutableState.value.copy(online = false, error = describeError(e))
        }
    }

    private suspend fun store(settings: Settings, s: Snapshot, rates: Rates) {
        if (s.receivedAt - lastStored in 0 until MIN_SPACING) return
        val net = s.mainInterface?.let { rates.network[it.name] }
        dao.put(
            SampleEntity(
                serverKey(settings), s.receivedAt, rates.cpuPercent, s.cpuSensor?.celsius, s.nvmeSensor?.celsius,
                s.memory.usedPercent, net?.down, net?.up, rates.diskTotal?.read, rates.diskTotal?.write,
                s.mounts.firstOrNull { it.path == "/" }?.usedPercent, s.battery?.percent
            )
        )
        dao.prune(s.receivedAt - KEEP)
        lastStored = s.receivedAt
    }

    private fun cached(server: String): Snapshot? = runCatching {
        val (key, time, json) = cache.readText().split("\n", limit = 3)
        if (key != server) null else SnapshotParser.parse(json, time.toLong())
    }.getOrNull()

    suspend fun history(from: Long): List<SampleEntity> = withContext(Dispatchers.IO) {
        dao.since(serverKey(Settings(app)), from)
    }

    /** Ends the SSH session; the next reading opens a new one. */
    suspend fun disconnect() {
        mutex.lock()
        try {
            withContext(Dispatchers.IO) { monitor?.close() }
        } finally {
            mutex.unlock()
        }
    }

    companion object {
        private const val MIN_SPACING = 9_500L
        private const val KEEP = 7L * 24 * 60 * 60 * 1000

        @Volatile private var instance: HealthRepository? = null
        fun get(context: Context): HealthRepository = instance ?: synchronized(this) {
            instance ?: HealthRepository(context).also { instance = it }
        }
    }
}
