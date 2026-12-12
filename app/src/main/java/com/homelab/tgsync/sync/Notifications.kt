package com.homelab.tgsync.sync

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.homelab.tgsync.R
import com.homelab.tgsync.core.Phase
import com.homelab.tgsync.core.Progress
import com.homelab.tgsync.ui.MainActivity
import com.homelab.tgsync.ui.formatBytes

object Notifications {
    const val PROGRESS_ID = 1
    private const val PROGRESS_CHANNEL = "progress"
    private const val RESULT_CHANNEL = "results"

    private fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, "SyncNest transfers", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(RESULT_CHANNEL, "SyncNest results and errors", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun action(context: Context, name: String, code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, ActionReceiver::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE
    )

    fun progress(context: Context, module: String?, p: Progress): Notification {
        createChannels(context)
        val uploading = p.phase == Phase.UPLOADING
        val percent = if (p.overallTotal > 0) (p.overallSent * 100 / p.overallTotal).toInt() else 0
        val text = when {
            uploading -> "${p.currentName} · $percent% · ${formatBytes(p.bytesPerSecond)}/s"
            p.phase == Phase.VERIFYING -> "Verifying ${p.currentName}"
            p.phase == Phase.RETRYING -> "Connection problem, retrying"
            else -> "Checking for new files"
        }
        return NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (module == null) "SyncNest" else "SyncNest · $module")
            .setContentText(text)
            .setProgress(100, percent, !uploading)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
            .addAction(0, "Pause", action(context, ActionReceiver.PAUSE, 1))
            .addAction(0, "Cancel", action(context, ActionReceiver.CANCEL, 2))
            .build()
    }

    private fun allowed(context: Context) =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission")
    fun update(context: Context, module: String, p: Progress) {
        if (allowed(context)) NotificationManagerCompat.from(context).notify(PROGRESS_ID, progress(context, module, p))
    }

    /** One result notification per module; a newer one replaces the older. */
    @Suppress("MissingPermission")
    fun result(context: Context, key: String, title: String, text: String) {
        createChannels(context)
        if (!allowed(context)) return
        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        NotificationManagerCompat.from(context).notify(key, 2, notification)
    }

    fun clearProgress(context: Context) = NotificationManagerCompat.from(context).cancel(PROGRESS_ID)
}
