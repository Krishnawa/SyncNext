package com.homelab.tgsync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.R

private val tabs = listOf("Home", "Files", "Activity", "Server", "Settings")

@Composable
private fun TabIcon(index: Int) {
    when (index) {
        0 -> Icon(Icons.Filled.Home, contentDescription = null)
        1 -> Icon(com.homelab.syncnest.ui.AppIcons.Folder, contentDescription = null)
        2 -> Icon(painterResource(R.drawable.ic_history), contentDescription = null)
        3 -> Icon(painterResource(R.drawable.ic_storage), contentDescription = null)
        else -> Icon(Icons.Filled.Settings, contentDescription = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(model: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var openModule by rememberSaveable { mutableStateOf<String?>(null) }
    /** Inside the Server tab: 0 is health, 1 is storage. */
    var serverPage by rememberSaveable { mutableStateOf(0) }
    /** Inside the Activity tab: 0 is the queue, 1 is history. */
    var activityPage by rememberSaveable { mutableStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val files = model.files
    val profiles by model.profiles.collectAsState()
    val module = profiles.firstOrNull { it.id == openModule }.takeIf { tab == 0 }

    BackHandler(enabled = tab != 0 || module != null) {
        when {
            module != null -> openModule = null
            tab == 1 && files.selected.isNotEmpty() -> files.clearSelection()
            tab == 1 && files.dir.isNotEmpty() && files.dir != "/" && files.dir != model.settings.filesStart.trimEnd('/') -> files.up()
            else -> tab = 0
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(module?.name ?: if (tab == 0) "SyncNest" else tabs[tab]) },
                navigationIcon = {
                    if (module != null) {
                        IconButton(onClick = { openModule = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    } else if (tab == 0) {
                        Icon(
                            painterResource(R.drawable.ic_cloud), contentDescription = null,
                            modifier = Modifier.padding(start = 16.dp, end = 8.dp)
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index; openModule = null },
                        icon = { TabIcon(index) },
                        label = { Text(title) },
                        modifier = Modifier.testTag("tab-$title")
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val width = Modifier.widthIn(max = 840.dp).fillMaxWidth()
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(300)) { it / 6 * dir } + fadeIn(tween(300))) togetherWith
                        (slideOutHorizontally(tween(250)) { -it / 6 * dir } + fadeOut(tween(200)))
                },
                label = "tab"
            ) { shown ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    when (shown) {
                        0 -> AnimatedContent(module?.id, label = "module") { id ->
                            val m = profiles.firstOrNull { it.id == id }
                            if (m == null) {
                                Dashboard(
                                    model, width, openModule = { openModule = it }, openSettings = { tab = 4 },
                                    openHealth = { serverPage = 0; tab = 3 }
                                )
                            } else {
                                ModuleScreen(model, m, width, closed = { openModule = null })
                            }
                        }
                        1 -> FilesScreen(model, width) { text ->
                            // Show the newest message at once instead of queueing old ones.
                            snackbar.currentSnackbarData?.dismiss()
                            scope.launch { snackbar.showSnackbar(text) }
                        }
                        2 -> Column(width) {
                            TabRow(selectedTabIndex = activityPage) {
                                listOf("Queue", "History").forEachIndexed { index, title ->
                                    Tab(selected = activityPage == index, onClick = { activityPage = index }, text = { Text(title) })
                                }
                            }
                            if (activityPage == 0) QueueScreen(model, Modifier.fillMaxWidth()) else HistoryScreen(model, Modifier.fillMaxWidth())
                        }
                        3 -> Column(width) {
                            TabRow(selectedTabIndex = serverPage) {
                                listOf("Health", "Storage", "Desktop").forEachIndexed { index, title ->
                                    Tab(
                                        selected = serverPage == index, onClick = { serverPage = index }, text = { Text(title) },
                                        modifier = Modifier.testTag("server-$title")
                                    )
                                }
                            }
                            when (serverPage) {
                                0 -> HealthScreen(model, Modifier.fillMaxWidth(), openSettings = { tab = 4 })
                                1 -> StorageScreen(model, Modifier.fillMaxWidth())
                                else -> WebDesktopTab(model, Modifier.fillMaxWidth())
                            }
                        }
                        else -> SettingsScreen(model, width)
                    }
                }
            }
        }
    }

    androidx.compose.animation.AnimatedVisibility(
        model.webDesktopUrl != null,
        enter = androidx.compose.animation.fadeIn(tween(250)) + androidx.compose.animation.scaleIn(tween(300), initialScale = 0.96f),
        exit = androidx.compose.animation.fadeOut(tween(200))
    ) {
        // Keeps the last address while the exit animation runs.
        val url = remember { mutableStateOf("") }.apply { model.webDesktopUrl?.let { value = it } }.value
        if (url.isNotEmpty()) WebDesktopView(url, onTitle = { model.webDesktopTitle = it }) { model.webDesktopUrl = null }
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
                        "To verify, run this on the server:\nssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"
                )
            },
            confirmButton = { TextButton(onClick = { model.trust(host.fingerprint) }) { Text("Trust") } },
            dismissButton = { TextButton(onClick = { model.untrusted = null }) { Text("Cancel") } }
        )
    }
}
