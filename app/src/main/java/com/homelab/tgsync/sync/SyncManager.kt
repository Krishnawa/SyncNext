package com.homelab.tgsync.sync

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.QueueItem
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.StopReason
import com.homelab.tgsync.core.SyncControl
import com.homelab.tgsync.core.SyncEngine
import com.homelab.tgsync.core.SyncOptions
import com.homelab.tgsync.core.SyncResult
import com.homelab.tgsync.data.HistoryDatabase
import com.homelab.tgsync.data.ModuleHistory
import com.homelab.tgsync.data.Profile
import com.homelab.tgsync.data.Profiles
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.data.Sources
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException

data class Waiting(val profileId: String, val manual: Boolean)

/** What happened to one module during a run. */
data class Outcome(val profile: Profile, val manual: Boolean, val result: SyncResult)

/**
 * The only place a sync runs. Modules wait in a persisted queue and are processed one at a time,
 * so two syncs can never run at once and a queued request survives a restart.
 */
object SyncManager {
    private val mutex = Mutex()
    @Volatile private var control: SyncControl? = null

    private val progressState = MutableStateFlow(Progress())
    val progress = progressState.asStateFlow()
    private val currentState = MutableStateFlow<String?>(null)
    /** Id of the module being synchronized, or null. */
    val current = currentState.asStateFlow()
    private val queueState = MutableStateFlow<List<Waiting>>(emptyList())
    val queue = queueState.asStateFlow()
    private val itemsState = MutableStateFlow<List<QueueItem>>(emptyList())
    val items = itemsState.asStateFlow()
    /** Source file locations for the current module, for thumbnails. */
    @Volatile var itemUris: Map<String, Uri> = emptyMap()
        private set
    private val lastState = MutableStateFlow<Map<String, Progress>>(emptyMap())
    /** Latest counts per module. */
    val last = lastState.asStateFlow()

    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("queue", Context.MODE_PRIVATE)

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = prefs(context)
        queueState.value = prefs.all.entries.map { Waiting(it.key, it.value as? Boolean ?: false) }
    }

    @Synchronized
    fun request(context: Context, profileId: String, manual: Boolean) {
        load(context)
        val already = queueState.value.firstOrNull { it.profileId == profileId }
        val entry = Waiting(profileId, manual || already?.manual == true)
        queueState.value =
            if (already == null) queueState.value + entry
            else queueState.value.map { if (it.profileId == profileId) entry else it }
        prefs(context).edit { putBoolean(profileId, entry.manual) }
    }

    @Synchronized
    fun remove(context: Context, profileId: String) {
        load(context)
        queueState.value = queueState.value.filterNot { it.profileId == profileId }
        prefs(context).edit { remove(profileId) }
    }

    @Synchronized
    private fun take(context: Context): Waiting? {
        load(context)
        val next = queueState.value.firstOrNull() ?: return null
        remove(context, next.profileId)
        return next
    }

    /** Stops the module being synchronized right now, if it is [profileId] (or any, when null). */
    fun stop(reason: StopReason, profileId: String? = null) {
        if (profileId == null || currentState.value == profileId) control?.stop(reason)
    }

    fun summarize(profileId: String, progress: Progress) {
        lastState.value = lastState.value + (profileId to progress)
    }

    val draining: Boolean get() = mutex.isLocked

    /**
     * Works through the queue, after any drain already running. Stops early when the server cannot
     * be reached.
     */
    suspend fun drain(context: Context, onProgress: (Profile, Progress) -> Unit): List<Outcome> {
        val outcomes = mutableListOf<Outcome>()
        var abort = false
        do {
            mutex.lock()
            try {
                while (!abort) {
                    val next = take(context) ?: break
                    val outcome = try {
                        runOne(context, next, onProgress)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        request(context, next.profileId, next.manual) // Android stopped us: try again later.
                        throw e
                    } ?: continue
                    outcomes += outcome
                    abort = (outcome.result.error != null && outcome.result.retryable) ||
                        outcome.result.stopped == StopReason.SYSTEM
                }
            } finally {
                mutex.unlock()
            }
            // Something may have been queued while we were finishing.
        } while (!abort && queueState.value.isNotEmpty())
        return outcomes
    }

    private suspend fun runOne(
        context: Context,
        entry: Waiting,
        onProgress: (Profile, Progress) -> Unit
    ): Outcome? {
        val profile = Profiles.get(context).get(entry.profileId) ?: return null
        val settings = Settings(context)
        val networkAllowed = { entry.manual || profile.allowMobile || Network.onWifiOrEthernet(context) }
        if (!profile.ready || profile.paused) return null
        if (!entry.manual && (!profile.autoSync || !networkAllowed())) return null

        val stopper = SyncControl()
        control = stopper
        currentState.value = profile.id
        itemsState.value = emptyList()
        var lastNetworkCheck = 0L
        val publish: (Progress) -> Unit = {
            progressState.value = it
            summarize(profile.id, it)
            onProgress(profile, it)
            val now = System.currentTimeMillis()
            if (now - lastNetworkCheck > 2_000) {
                lastNetworkCheck = now
                // Never carry on over mobile data when the module is limited to Wi-Fi.
                if (!networkAllowed()) stopper.stop(StopReason.SYSTEM)
            }
        }
        try {
            val result = coroutineScope {
                var finished = false
                // If WorkManager cancels us, ask the blocking transfer to stop.
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished) stopper.stop(StopReason.SYSTEM)
                    }
                }
                try {
                    withContext(Dispatchers.IO) {
                        publish(Progress(Phase.SCANNING))
                        val files = try {
                            Sources.scan(context, profile)
                        } catch (e: Exception) {
                            val failed = Progress(Phase.FINISHED, message = e.message ?: "Scan failed.")
                            publish(failed)
                            return@withContext SyncResult(failed, error = failed.message)
                        }
                        itemUris = files.associate { it.relativePath to it.uri }
                        val config = settings.serverConfig()
                        val options = SyncOptions(
                            remoteDir = profile.remoteDir,
                            destination = settings.destinationKey(profile.remoteDir),
                            filter = profile.filter,
                            verifyChecksum = profile.verify,
                            skipDuplicateContent = profile.skipDuplicates
                        )
                        val history = ModuleHistory(HistoryDatabase.get(context).dao(), profile.id)
                        SyncEngine(
                            options, history, stopper,
                            connector = {
                                if (!networkAllowed()) {
                                    stopper.stop(StopReason.SYSTEM)
                                    throw IOException("Waiting for Wi-Fi")
                                }
                                SftpRemote.connect(config)
                            },
                            onProgress = publish,
                            onQueue = { itemsState.value = it }
                        ).run(files)
                    }
                } finally {
                    finished = true
                    watcher.cancel()
                }
            }
            return Outcome(profile, entry.manual, result)
        } finally {
            control = null
            currentState.value = null
            val end = progressState.value.copy(
                phase = Phase.FINISHED, currentName = "", bytesPerSecond = 0, etaSeconds = null
            )
            progressState.value = end
            summarize(profile.id, end)
        }
    }
}
