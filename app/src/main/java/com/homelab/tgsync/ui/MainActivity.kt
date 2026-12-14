package com.homelab.tgsync.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.homelab.syncnest.ui.SyncNestTheme
import com.homelab.syncnest.ui.Themes
import com.homelab.tgsync.health.HealthWorker
import com.homelab.tgsync.sync.Scheduler

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            autoStart()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val palette = Themes.resolve(model.theme, isSystemInDarkTheme())
            SyncNestTheme(palette) { AppScreen(model) }
        }
        if (savedInstanceState == null) {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                autoStart()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.refreshServer()
    }

    private fun autoStart() {
        Scheduler.applyPeriodic(this)
        HealthWorker.apply(this)
        Scheduler.syncOnLaunch(this)
    }
}
