package com.homelab.tgsync.sync

import android.content.Context
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.core.StopReason
import com.homelab.tgsync.core.SyncControl
import com.homelab.tgsync.core.SyncEngine
import com.homelab.tgsync.core.SyncResult
import com.homelab.tgsync.data.History
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.data.scanFolder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** The only place a sync runs, so two can never run at once. */
object SyncRunner {
    private val mutex = Mutex()
    @Volatile private var control: SyncControl? = null

    private val progressState = MutableStateFlow(Progress())
    val progress = progressState.asStateFlow()
    private val runningState = MutableStateFlow(false)
    val running = runningState.asStateFlow()

    fun stop(reason: StopReason) {
        control?.stop(reason)
    }

    /** Returns null when [waitForTurn] is false and another sync is already running. */
    suspend fun run(context: Context, waitForTurn: Boolean, onProgress: (Progress) -> Unit): SyncResult? {
        if (waitForTurn) mutex.lock() else if (!mutex.tryLock()) return null
        val current = SyncControl()
        control = current
        runningState.value = true
        try {
            return coroutineScope {
                // If WorkManager cancels us (e.g. Wi-Fi lost), ask the blocking transfer to stop.
                var finished = false
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished) current.stop(StopReason.SYSTEM)
                    }
                }
                try {
                    withContext(Dispatchers.IO) {
                        val settings = Settings(context)
                        val publish: (Progress) -> Unit = {
                            progressState.value = it
                            onProgress(it)
                        }
                        publish(Progress(Phase.SCANNING))
                        val files = scanFolder(context, settings.folderUri!!)
                        SyncEngine(settings.serverConfig(), History.get(context), current, publish).run(files)
                    }
                } finally {
                    finished = true
                    watcher.cancel()
                }
            }
        } finally {
            control = null
            runningState.value = false
            val last = progressState.value
            progressState.value = last.copy(phase = Phase.FINISHED, currentName = "", bytesPerSecond = 0, etaSeconds = null)
            mutex.unlock()
        }
    }

    /** Scan without contacting the server. */
    suspend fun scanOnly(context: Context) = withContext(Dispatchers.IO) {
        val files = scanFolder(context, Settings(context).folderUri ?: error("Choose a source folder first."))
        if (!runningState.value) {
            progressState.value = Progress(found = files.size, totalBytes = files.sumOf { it.size })
        }
        files.size
    }
}
