package com.homelab.tgsync.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            PAUSE -> Scheduler.pause(context)
            CANCEL -> Scheduler.cancel(context)
        }
    }

    companion object {
        const val PAUSE = "com.homelab.tgsync.PAUSE"
        const val CANCEL = "com.homelab.tgsync.CANCEL"
    }
}
