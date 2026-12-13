package com.homelab.tgsync.health

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.homelab.tgsync.data.Settings
import java.util.concurrent.TimeUnit

/** One reading for the history graphs. A missed one simply leaves a gap, so it never retries. */
class HealthWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repository = HealthRepository.get(applicationContext)
        repository.refresh()
        repository.disconnect()
        return Result.success()
    }

    companion object {
        private const val NAME = "health-sampler"

        /** Call at startup and when the setting changes. There is only ever one sampler. */
        fun apply(context: Context) {
            val manager = WorkManager.getInstance(context)
            val settings = Settings(context)
            if (!settings.healthBackground || !settings.isConfigured) {
                manager.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<HealthWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
