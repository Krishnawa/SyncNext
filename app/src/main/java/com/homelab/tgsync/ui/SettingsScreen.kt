package com.homelab.tgsync.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.R
import com.homelab.tgsync.data.ConnectionMode

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    lines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = lines == 1,
        maxLines = lines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboard,
            autoCorrectEnabled = false
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(model: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val current by model.current.collectAsState()
    var notifyCompleted by remember { mutableStateOf(model.settings.notifyCompleted) }
    var notifyFailed by remember { mutableStateOf(model.settings.notifyFailed) }
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var n = 0
                    while (n < buffer.size) {
                        val r = input.read(buffer, n, buffer.size - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buffer, 0, n)
                }
            }.getOrNull()
            if (text != null && "PRIVATE KEY" in text) model.form = model.form.copy(privateKey = text)
            else model.message = "That file is not a private key."
        }
    }
    val form = model.form

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Section("Server") {
            Field("Server name", form.serverName, { model.form = form.copy(serverName = it) })
            Field("Local IP address", form.host, { model.form = form.copy(host = it) }, keyboard = KeyboardType.Uri)
            Field("Tailscale IP (away from home)", form.tailscaleHost, { model.form = form.copy(tailscaleHost = it) },
                keyboard = KeyboardType.Uri)
            Field("MagicDNS name (optional)", form.magicDnsHost, { model.form = form.copy(magicDnsHost = it) },
                keyboard = KeyboardType.Uri)
            Text("Connection")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectionMode.entries.forEach { mode ->
                    FilterChip(form.mode == mode, { model.form = form.copy(mode = mode) }, { Text(mode.label) })
                }
            }
            Field("Port", form.port, { model.form = form.copy(port = it) }, keyboard = KeyboardType.Number)
            Field("Username", form.username, { model.form = form.copy(username = it) })
            Text("Protocol: SFTP", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!form.useKey, { model.form = form.copy(useKey = false) }, { Text("Password") })
                FilterChip(form.useKey, { model.form = form.copy(useKey = true) }, { Text("SSH key") })
            }
            if (form.useKey) {
                Field("Private key (paste or import)", form.privateKey,
                    { model.form = form.copy(privateKey = it) }, lines = 4)
                OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }) { Text("Import key file") }
                Field("Key passphrase (if any)", form.passphrase, { model.form = form.copy(passphrase = it) }, secret = true)
            } else {
                Field("Password", form.password, { model.form = form.copy(password = it) }, secret = true)
            }
            Button(
                onClick = { if (model.saveServer()) model.testConnection() },
                enabled = !model.testing && current == null
            ) { Text(if (model.testing) "Testing..." else "Save and test connection") }
        }

        Section("Theme") {
            com.homelab.syncnest.ui.ThemePicker(
                model.theme, model::chooseTheme, androidx.compose.foundation.isSystemInDarkTheme()
            )
        }

        Section("File manager") {
            var start by remember { mutableStateOf(model.settings.filesStart) }
            Field("Folder the Files tab opens first", start, {
                start = it
                model.settings.filesStart = it
            }, keyboard = KeyboardType.Uri)
        }

        Section("Notifications") {
            SwitchRow("Completed transfers", notifyCompleted) {
                notifyCompleted = it
                model.settings.notifyCompleted = it
            }
            SwitchRow("Failed transfers", notifyFailed) {
                notifyFailed = it
                model.settings.notifyFailed = it
            }
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)
                )
            }) { Text("System notification settings") }
        }

        Section("App") {
            Text("For large uploads with the screen off, set this app's battery usage to Unrestricted.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(
                        SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
            }) { Text("Open app battery settings") }
            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            Text("SyncNest $version · ${stringResource(R.string.tagline)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
