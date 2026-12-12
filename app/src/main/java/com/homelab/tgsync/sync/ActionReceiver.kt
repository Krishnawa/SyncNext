package com.homelab.tgsync.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Pause and Cancel on the progress notification act on the module being synchronized. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val current = SyncManager.current.value ?: return
        when (intent.action) {
            PAUSE -> Scheduler.pause(context, current)
            CANCEL -> Scheduler.cancel(context, current)
        }
    }

    companion object {
        const val PAUSE = "com.homelab.tgsync.PAUSE"
        const val CANCEL = "com.homelab.tgsync.CANCEL"
    }
}
