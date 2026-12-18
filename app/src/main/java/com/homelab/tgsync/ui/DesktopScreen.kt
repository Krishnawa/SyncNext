package com.homelab.tgsync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.homelab.syncnest.ui.AppIcons
import com.homelab.syncnest.ui.DesktopApp
import com.homelab.syncnest.ui.NestDesktop
import com.homelab.syncnest.ui.Panel
import com.homelab.syncnest.ui.terminalApp

/** The Desktop card on the Server tab: opens the SyncNest Desktop or a terminal. */
@Composable
fun DesktopTab(model: MainViewModel, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel("SyncNest Desktop") {
            Text(
                "A desktop with windows for your server's files, its health and terminals. It runs on this " +
                    "device: the server installs nothing and only does work while an app asks it something.",
                style = MaterialTheme.typography.bodyMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { model.desktopOpen = true }, modifier = Modifier.testTag("open-desktop")) {
                    Icon(AppIcons.Desktop, null)
                    Text("  Open desktop")
                }
                OutlinedButton(onClick = { model.openTerminal() }, modifier = Modifier.testTag("open-terminal")) {
                    Icon(AppIcons.Terminal, null)
                    Text("  Terminal")
                }
            }
            val open = model.desktop.windows.size
            if (open > 0) {
                Text(
                    if (open == 1) "1 window is open." else "$open windows are open.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            "Tip: on a tablet or with the phone sideways, windows can be moved and resized. Terminals stay " +
                "connected until you close their window or use the power button in the dock.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** The desktop, full screen over the app. Back returns to the app; open windows stay open. */
@Composable
fun DesktopOverlay(model: MainViewModel, showMessage: (String) -> Unit) {
    BackHandler { model.desktopOpen = false }
    val apps = remember(model) { desktopApps(model, showMessage) }
    NestDesktop(
        model.desktop, apps, model.settings.serverName.ifBlank { model.settings.host },
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        onExit = { model.desktopOpen = false }
    )
}

private fun desktopApps(model: MainViewModel, showMessage: (String) -> Unit): List<DesktopApp> = listOf(
    DesktopApp("files", "Files", AppIcons.Folder) { FilesScreen(model, Modifier.fillMaxSize(), showMessage) },
    DesktopApp("health", "Health", AppIcons.Speed) { HealthScreen(model, Modifier.fillMaxSize(), openSettings = { model.desktopOpen = false }) },
    DesktopApp("storage", "Storage", AppIcons.Storage) { StorageScreen(model, Modifier.fillMaxSize()) },
    model.terminalApp
)
