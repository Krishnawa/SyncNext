package com.homelab.tgsync.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.data.Settings
import kotlinx.coroutines.CancellationException

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val settings = Settings(context)
        val trigger = inputData.getString(KEY_TRIGGER) ?: TRIGGER_PERIODIC
        val manual = trigger == TRIGGER_MANUAL

        if (settings.paused) return Result.success()
        if (!manual && !settings.autoSync) return Result.success()
        if (!manual && !settings.allowMobile && !onWifiOrEthernet(context)) return Result.success()

        val problem = when {
            settings.folderUri == null -> "Choose the Telegram folder in Settings."
            !settings.hasCredentials -> "Enter the server password or key in Settings."
            settings.trustedFingerprint == null -> "Run Test connection in Settings to trust the server."
            else -> null
        }
        if (problem != null) {
            if (trigger != TRIGGER_PERIODIC) Notifications.result(context, "Sync needs setup", problem)
            return Result.success()
        }

        // Android may refuse a foreground service for background starts while battery optimised.
        // The sync still runs; long uploads are then cut short and resumed on a later attempt.
        try {
            setForeground(getForegroundInfo())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }

        var lastUpdate = 0L
        var lastPhase = Phase.IDLE
        return try {
            val result = SyncRunner.run(context, waitForTurn = trigger != TRIGGER_PERIODIC) { p ->
                val now = System.currentTimeMillis()
                if (p.phase != lastPhase || now - lastUpdate > 1_000) {
                    lastPhase = p.phase
                    lastUpdate = now
                    if (p.phase != Phase.FINISHED) Notifications.update(context, p)
                }
            } ?: return Result.success()

            Notifications.clearProgress(context)
            val p = result.progress
            val counts = "${p.uploaded} uploaded, ${p.skipped} skipped, ${p.failed} failed"
            when {
                result.stopped != null -> Result.success()
                result.error != null -> {
                    Notifications.result(context, "Sync failed", "${result.error} ($counts)")
                    if (result.retryable && runAttemptCount < 5) Result.retry() else Result.success()
                }
                else -> {
                    if (p.failed > 0) {
                        Notifications.result(context, "Some uploads failed", "$counts. ${p.message}")
                    } else if (manual || p.uploaded > 0) {
                        Notifications.result(context, "Sync complete", counts)
                    }
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            Notifications.clearProgress(context)
            throw e
        } catch (e: Exception) {
            Notifications.clearProgress(context)
            Notifications.result(context, "Sync failed", e.message ?: e.javaClass.simpleName)
            Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = Notifications.progress(applicationContext, Progress(Phase.SCANNING))
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(Notifications.PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Notifications.PROGRESS_ID, notification)
        }
    }

    private fun onWifiOrEthernet(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        const val TRIGGER_MANUAL = "manual"
        const val TRIGGER_LAUNCH = "launch"
        const val TRIGGER_PERIODIC = "periodic"
    }
}
