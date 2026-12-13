package com.homelab.tgsync.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.R

private val tabs = listOf("Home", "Queue", "History", "Server", "Settings")

@Composable
private fun TabIcon(index: Int) {
    when (index) {
        0 -> Icon(Icons.Filled.Home, contentDescription = null)
        1 -> Icon(painterResource(R.drawable.ic_queue), contentDescription = null)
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
    val profiles by model.profiles.collectAsState()
    val module = profiles.firstOrNull { it.id == openModule }.takeIf { tab == 0 }

    BackHandler(enabled = tab != 0 || module != null) {
        if (module != null) openModule = null else tab = 0
    }

    Scaffold(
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
                        label = { Text(title) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val width = Modifier.widthIn(max = 840.dp).fillMaxWidth()
            when (tab) {
                0 -> if (module == null) {
                    Dashboard(
                        model, width, openModule = { openModule = it }, openSettings = { tab = 4 },
                        openHealth = { serverPage = 0; tab = 3 }
                    )
                } else {
                    ModuleScreen(model, module, width, closed = { openModule = null })
                }
                1 -> QueueScreen(model, width)
                2 -> HistoryScreen(model, width)
                3 -> Column(width) {
                    TabRow(selectedTabIndex = serverPage) {
                        listOf("Health", "Storage").forEachIndexed { index, title ->
                            Tab(selected = serverPage == index, onClick = { serverPage = index }, text = { Text(title) })
                        }
                    }
                    if (serverPage == 0) {
                        HealthScreen(model, Modifier.fillMaxWidth(), openSettings = { tab = 4 })
                    } else {
                        StorageScreen(model, Modifier.fillMaxWidth())
                    }
                }
                else -> SettingsScreen(model, width)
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
                        "To verify, run this on the server:\nssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub"
                )
            },
            confirmButton = { TextButton(onClick = { model.trust(host.fingerprint) }) { Text("Trust") } },
            dismissButton = { TextButton(onClick = { model.untrusted = null }) { Text("Cancel") } }
        )
    }
}
