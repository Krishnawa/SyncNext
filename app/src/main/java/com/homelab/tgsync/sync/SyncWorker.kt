package com.homelab.tgsync.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.data.Profiles
import com.homelab.tgsync.data.Settings
import kotlinx.coroutines.CancellationException

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val settings = Settings(context)
        val trigger = inputData.getString(KEY_TRIGGER) ?: TRIGGER_PERIODIC
        val profiles = Profiles.get(context)

        // Manual requests are already in the queue. Automatic triggers add theirs here.
        if (trigger != TRIGGER_MANUAL) {
            val only = inputData.getString(KEY_PROFILE)
            profiles.all.value
                .filter { (only == null || it.id == only) && it.ready && it.autoSync && !it.paused }
                .filter { it.allowMobile || Network.onWifiOrEthernet(context) }
                .forEach { SyncManager.request(context, it.id, manual = false) }
        }
        SyncManager.load(context)
        if (SyncManager.queue.value.isEmpty()) return Result.success()

        val problem = when {
            !settings.hasCredentials -> "Enter the server password or key in Settings."
            settings.trustedFingerprints.isEmpty() -> "Run Test connection in Settings to trust the server."
            else -> null
        }
        if (problem != null) {
            if (trigger != TRIGGER_PERIODIC) Notifications.result(context, "setup", "SyncNest needs setup", problem)
            SyncManager.queue.value.forEach { SyncManager.remove(context, it.profileId) }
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
            val outcomes = SyncManager.drain(context) { profile, p ->
                val now = System.currentTimeMillis()
                if (p.phase != lastPhase || now - lastUpdate > 1_000) {
                    lastPhase = p.phase
                    lastUpdate = now
                    if (p.phase != Phase.FINISHED) Notifications.update(context, profile.name, p)
                }
            } ?: return Result.success()

            Notifications.clearProgress(context)
            var retry = false
            for (outcome in outcomes) {
                val (profile, manual, result) = outcome
                val p = result.progress
                val counts = "${p.uploaded} uploaded, ${p.skipped} skipped, ${p.failed} failed"
                val title = "SyncNest · ${profile.name}"
                if (result.stopped != null) continue
                if (result.error != null && result.retryable && runAttemptCount < 5) {
                    retry = true
                    SyncManager.request(context, profile.id, manual)
                }
                when {
                    result.error != null || p.failed > 0 -> if (settings.notifyFailed) {
                        Notifications.result(
                            context, profile.id, "$title: sync failed",
                            "${result.error ?: p.message} ($counts)"
                        )
                    }
                    (manual || p.uploaded > 0) && settings.notifyCompleted ->
                        Notifications.result(context, profile.id, "$title: sync complete", counts)
                }
            }
            if (retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            Notifications.clearProgress(context)
            throw e
        } catch (e: Exception) {
            Notifications.clearProgress(context)
            if (settings.notifyFailed) {
                Notifications.result(context, "error", "SyncNest: sync failed", e.message ?: e.javaClass.simpleName)
            }
            Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = Notifications.progress(applicationContext, null, Progress(Phase.SCANNING))
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(Notifications.PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Notifications.PROGRESS_ID, notification)
        }
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        const val KEY_PROFILE = "profile"
        const val TRIGGER_MANUAL = "manual"
        const val TRIGGER_LAUNCH = "launch"
        const val TRIGGER_PERIODIC = "periodic"
    }
}
