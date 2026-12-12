package com.homelab.tgsync.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.homelab.tgsync.core.StopReason
import com.homelab.tgsync.data.Settings
import java.util.concurrent.TimeUnit

object Scheduler {
    private const val NOW = "sync-now"
    private const val PERIODIC = "sync-periodic"

    private fun constraints(settings: Settings, manual: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(
            if (manual || settings.allowMobile) NetworkType.CONNECTED else NetworkType.UNMETERED
        )
        .build()

    private fun enqueue(context: Context, trigger: String, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(SyncWorker.KEY_TRIGGER to trigger))
            .setConstraints(constraints(Settings(context), trigger == SyncWorker.TRIGGER_MANUAL))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, policy, request)
    }

    fun syncNow(context: Context) {
        Settings(context).paused = false
        if (!SyncRunner.running.value) enqueue(context, SyncWorker.TRIGGER_MANUAL, ExistingWorkPolicy.REPLACE)
    }

    fun syncOnLaunch(context: Context) {
        val settings = Settings(context)
        if (settings.autoSync && !settings.paused && !SyncRunner.running.value) {
            enqueue(context, SyncWorker.TRIGGER_LAUNCH, ExistingWorkPolicy.REPLACE)
        }
    }

    /** Stops the transfer but keeps the partial upload for later. */
    fun pause(context: Context) {
        Settings(context).paused = true
        if (SyncRunner.running.value) SyncRunner.stop(StopReason.PAUSE)
        else WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    /** Ends this sync and removes the unfinished upload. Automatic sync stays as configured. */
    fun cancel(context: Context) {
        Settings(context).paused = false
        if (SyncRunner.running.value) SyncRunner.stop(StopReason.CANCEL)
        else WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    /** Call at startup and whenever automation settings change. */
    fun applyPeriodic(context: Context) {
        val settings = Settings(context)
        val manager = WorkManager.getInstance(context)
        if (!settings.autoSync) {
            manager.cancelUniqueWork(PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<SyncWorker>(settings.intervalMinutes.toLong(), TimeUnit.MINUTES)
            .setInputData(workDataOf(SyncWorker.KEY_TRIGGER to SyncWorker.TRIGGER_PERIODIC))
            .setConstraints(constraints(settings, manual = false))
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
