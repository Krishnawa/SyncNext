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
    private const val RESULT_ID = 2
    private const val PROGRESS_CHANNEL = "progress"
    private const val RESULT_CHANNEL = "results"

    private fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, "Sync progress", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(RESULT_CHANNEL, "Sync results and errors", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun action(context: Context, name: String, code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, ActionReceiver::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE
    )

    fun progress(context: Context, p: Progress): Notification {
        createChannels(context)
        val uploading = p.phase == Phase.UPLOADING
        val percent = if (p.overallTotal > 0) (p.overallSent * 100 / p.overallTotal).toInt() else 0
        return NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (uploading) "Uploading ${p.currentName}" else "Sync started")
            .setContentText(
                if (uploading) "$percent% overall · ${formatBytes(p.bytesPerSecond)}/s" else "Checking for new videos"
            )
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
    fun update(context: Context, p: Progress) {
        if (allowed(context)) NotificationManagerCompat.from(context).notify(PROGRESS_ID, progress(context, p))
    }

    @Suppress("MissingPermission")
    fun result(context: Context, title: String, text: String) {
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
        NotificationManagerCompat.from(context).notify(RESULT_ID, notification)
    }

    fun clearProgress(context: Context) = NotificationManagerCompat.from(context).cancel(PROGRESS_ID)
}
