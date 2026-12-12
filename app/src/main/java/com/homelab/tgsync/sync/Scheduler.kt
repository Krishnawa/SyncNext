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
import com.homelab.tgsync.data.Profiles
import java.util.concurrent.TimeUnit

object Scheduler {
    private const val NOW = "sync-now"
    /** The single periodic job of version 1. */
    private const val OLD_PERIODIC = "sync-periodic"
    private fun periodicName(profileId: String) = "periodic-$profileId"

    // Whether Wi-Fi is required is checked when the job runs, per module. A VPN such as Tailscale
    // can make Wi-Fi look metered to a job constraint.
    private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Starts working on the queue. A running sync picks up new entries by itself. */
    private fun kick(context: Context, trigger: String) {
        if (SyncManager.current.value != null) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(SyncWorker.KEY_TRIGGER to trigger))
            .setConstraints(connected)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /** Also resumes a paused module. */
    fun syncNow(context: Context, profileId: String) {
        val profiles = Profiles.get(context)
        profiles.update(profileId) { it.copy(paused = false) }
        if (profiles.get(profileId)?.ready != true) return
        if (SyncManager.current.value == profileId) return
        SyncManager.request(context, profileId, manual = true)
        kick(context, SyncWorker.TRIGGER_MANUAL)
    }

    fun syncAll(context: Context) {
        Profiles.get(context).all.value.filter { it.ready && !it.paused }.forEach {
            if (SyncManager.current.value != it.id) SyncManager.request(context, it.id, manual = true)
        }
        kick(context, SyncWorker.TRIGGER_MANUAL)
    }

    fun syncOnLaunch(context: Context) {
        if (Profiles.get(context).all.value.any { it.ready && it.autoSync && !it.paused }) {
            kick(context, SyncWorker.TRIGGER_LAUNCH)
        }
    }

    /** Stops the module but keeps its partial upload for later. */
    fun pause(context: Context, profileId: String) {
        Profiles.get(context).update(profileId) { it.copy(paused = true) }
        SyncManager.remove(context, profileId)
        SyncManager.stop(StopReason.PAUSE, profileId)
    }

    /** Ends this module's sync and removes its unfinished upload. */
    fun cancel(context: Context, profileId: String) {
        Profiles.get(context).update(profileId) { it.copy(paused = false) }
        SyncManager.remove(context, profileId)
        SyncManager.stop(StopReason.CANCEL, profileId)
    }

    fun cancelAll(context: Context) {
        SyncManager.load(context)
        SyncManager.queue.value.forEach { SyncManager.remove(context, it.profileId) }
        SyncManager.stop(StopReason.CANCEL)
        if (SyncManager.current.value == null) WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    /** Call at startup and whenever a module's automation settings change. */
    fun applyPeriodic(context: Context) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(OLD_PERIODIC)
        for (profile in Profiles.get(context).all.value) {
            if (!profile.ready || !profile.autoSync) {
                manager.cancelUniqueWork(periodicName(profile.id))
                continue
            }
            val request = PeriodicWorkRequestBuilder<SyncWorker>(profile.intervalMinutes.toLong(), TimeUnit.MINUTES)
                .setInputData(
                    workDataOf(
                        SyncWorker.KEY_TRIGGER to SyncWorker.TRIGGER_PERIODIC,
                        SyncWorker.KEY_PROFILE to profile.id
                    )
                )
                .setConstraints(connected)
                .build()
            manager.enqueueUniquePeriodicWork(periodicName(profile.id), ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }

    fun forget(context: Context, profileId: String) {
        cancel(context, profileId)
        WorkManager.getInstance(context).cancelUniqueWork(periodicName(profileId))
    }
}
