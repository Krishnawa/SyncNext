package com.homelab.syncnest.desktop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.homelab.syncnest.ui.AppIcons
import com.homelab.syncnest.ui.SyncNestTheme
import com.homelab.syncnest.ui.Themes
import kotlinx.coroutines.launch
import javax.swing.UIManager

const val APP_VERSION = "2.4.0"

enum class Screen(val label: String) { HOME("Home"), FILES("Files"), HEALTH("Health"), DESKTOP("Desktop"), TERMINAL("Terminal"), SYNC("Sync"), HISTORY("History"), SETTINGS("Settings") }

@Composable
private fun icon(s: Screen): ImageVector = when (s) {
    Screen.HOME -> AppIcons.Dashboard
    Screen.FILES -> AppIcons.Folder
    Screen.HEALTH -> AppIcons.Speed
    Screen.DESKTOP -> AppIcons.Desktop
    Screen.TERMINAL -> AppIcons.Terminal
    Screen.SYNC -> AppIcons.Sync
    Screen.HISTORY -> AppIcons.History
    Screen.SETTINGS -> Icons.Filled.Settings
}

fun main() {
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    application {
        val scope = rememberCoroutineScope()
        val model = remember { Model(scope) }
        var visible by remember { mutableStateOf(true) }
        val tray = remember { java.awt.SystemTray.isSupported() }
        val windowState = rememberWindowState(size = DpSize(1240.dp, 820.dp))
        val appIcon = painterResource("syncnest.png")

        fun quit() {
            model.shutdown()
            exitApplication()
        }

        if (tray) {
            Tray(
                icon = appIcon,
                tooltip = "SyncNest",
                onAction = { visible = true },
                menu = {
                    Item("Open SyncNest", onClick = { visible = true })
                    Item("Sync all now", onClick = { model.syncAll() })
                    Separator()
                    Item("Quit", onClick = ::quit)
                }
            )
        }

        Window(
            onCloseRequest = {
                // With automatic sync on, keep running in the tray.
                if (tray && model.config.autoSyncMinutes > 0) visible = false else quit()
            },
            visible = visible,
            state = windowState,
            title = "SyncNest",
            icon = appIcon,
            onPreviewKeyEvent = { e -> handleKeys(model, e) }
        ) {
            window.minimumSize = java.awt.Dimension(900, 600)
            model.windowShown = visible && !windowState.isMinimized
            val systemDark = isSystemInDarkTheme()
            SyncNestTheme(Themes.resolve(model.config.theme, systemDark)) {
                App(model)
            }
        }
    }
}

var currentScreen by mutableStateOf(
    System.getenv("SYNCNEST_START_SCREEN")?.let { s -> Screen.entries.firstOrNull { it.name == s } } ?: Screen.HOME
)

private fun handleKeys(model: Model, e: androidx.compose.ui.input.key.KeyEvent): Boolean {
    if (currentScreen != Screen.FILES || e.type != KeyEventType.KeyDown) return false
    val fm = model.files
    if (fm.dialog != null) return false
    return when {
        e.isCtrlPressed && e.key == Key.C && fm.selected.isNotEmpty() -> { fm.copy(); true }
        e.isCtrlPressed && e.key == Key.X && fm.selected.isNotEmpty() -> { fm.cut(); true }
        e.isCtrlPressed && e.key == Key.V && fm.clip != null -> { fm.paste(); true }
        e.isCtrlPressed && e.key == Key.A && fm.filter.isEmpty() -> { fm.selectAll(); true }
        e.key == Key.Delete && fm.selected.isNotEmpty() -> { fm.requestDelete(); true }
        e.key == Key.F2 && fm.selected.size == 1 -> { fm.requestRename(); true }
        e.key == Key.F5 -> { fm.refresh(); true }
        e.key == Key.Escape && fm.selected.isNotEmpty() -> { fm.clearSelection(); true }
        else -> false
    }
}

@Composable
fun App(model: Model) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Server readings only while something on screen shows them: the window is open and it is on
    // Home, Health, or the desktop with its Health window open.
    val wantsHealth = model.configured && model.windowShown && when (currentScreen) {
        Screen.HOME, Screen.HEALTH -> true
        Screen.DESKTOP -> model.desktop.windows.any { it.app.id == "health" && !it.minimized }
        else -> false
    }
    LaunchedEffect(wantsHealth) { if (wantsHealth) model.startHealth() else model.stopHealth() }
    LaunchedEffect(model.files.message) {
        model.files.message?.let { text ->
            model.files.message = null
            snackbar.currentSnackbarData?.dismiss()
            scope.launch { snackbar.showSnackbar(text) }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Row {
            NavigationRail(
                Modifier.fillMaxHeight(),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                header = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 12.dp)) {
                        androidx.compose.foundation.Image(painterResource("syncnest.png"), null, Modifier.size(44.dp))
                        Spacer(Modifier.height(4.dp))
                        Text("SyncNest", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(16.dp))
                    }
                }
            ) {
                Screen.entries.forEach { s ->
                    NavigationRailItem(
                        selected = currentScreen == s,
                        onClick = { currentScreen = s },
                        icon = { Icon(icon(s), s.label) },
                        label = { Text(s.label) },
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                AnimatedContent(
                    currentScreen,
                    transitionSpec = {
                        (fadeIn(tween(260)) + slideInVertically(tween(320)) { it / 18 }) togetherWith fadeOut(tween(180))
                    },
                    label = "screen"
                ) { screen ->
                    when (screen) {
                        Screen.HOME -> HomeScreen(model)
                        Screen.FILES -> FilesScreen(model)
                        Screen.HEALTH -> HealthScreen(model)
                        Screen.DESKTOP -> DesktopScreen(model)
                        Screen.TERMINAL -> TerminalScreen(model)
                        Screen.SYNC -> SyncScreen(model)
                        Screen.HISTORY -> HistoryScreen(model)
                        Screen.SETTINGS -> SettingsScreen(model)
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
            }
        }
    }

    model.message?.let { text ->
        AlertDialog(
            onDismissRequest = { model.message = null },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { model.message = null }) { Text("OK") } }
        )
    }
    model.untrusted?.let { host ->
        AlertDialog(
            onDismissRequest = { model.untrusted = null },
            title = { Text(if (host.changed) "Different server key" else "Trust this server?") },
            text = {
                Text(
                    (if (host.changed) "This can mean something is impersonating your server.\n\n" else "") +
                        "${host.host} presented this key fingerprint:\n${host.fingerprint}\n\n" +
                        "To check it, run this on the server:\nssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"
                )
            },
            confirmButton = { TextButton(onClick = { model.trust(host.fingerprint) }) { Text("Trust") } },
            dismissButton = { TextButton(onClick = { model.untrusted = null }) { Text("Cancel") } }
        )
    }
}
