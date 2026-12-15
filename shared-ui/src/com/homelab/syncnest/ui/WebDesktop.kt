package com.homelab.syncnest.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.WebDesktop
import com.homelab.tgsync.core.WebDesktopCertificateException
import com.homelab.tgsync.core.WebDesktopInfo
import com.homelab.tgsync.core.WebDesktopProxy
import com.homelab.tgsync.core.describeError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where each app keeps the Web Desktop password (encrypted) and the pinned certificate. */
interface WebDesktopStore {
    var password: String
    var pin: String
}

sealed interface WdStatus {
    data object Unknown : WdStatus
    data object Checking : WdStatus
    data object NotInstalled : WdStatus
    data class Ready(val info: WebDesktopInfo) : WdStatus
    data class Failed(val reason: String) : WdStatus
}

/** A certificate the user is asked to confirm, because this account cannot read the server's copy. */
data class PendingTrust(val fingerprint: String, val changed: Boolean)

const val WEB_DESKTOP_INSTALL =
    "curl -fsSLO https://raw.githubusercontent.com/Krishnawa/SyncNext/main/server/web-desktop/syncnest-desktop.sh\n" +
        "sudo bash syncnest-desktop.sh install"

/**
 * Finds the Web Desktop over the app's SSH login and opens it through a local [WebDesktopProxy],
 * so the browser view needs no certificate warning and no login box. [onOpen] shows the desktop:
 * inside the app on Android, in its own window on Windows and Linux.
 */
class WebDesktopState(
    private val scope: CoroutineScope,
    private val connect: () -> SftpRemote,
    private val sshUser: () -> String,
    private val store: WebDesktopStore,
    private val onOpen: (url: String) -> Unit,
    private val log: (String) -> Unit = {}
) {
    var status by mutableStateOf<WdStatus>(WdStatus.Unknown)
        private set
    var password by mutableStateOf(store.password)
    var opening by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var trust by mutableStateOf<PendingTrust?>(null)
        private set

    private var proxy: WebDesktopProxy? = null
    private var proxyKey: List<Any>? = null

    val info: WebDesktopInfo? get() = (status as? WdStatus.Ready)?.info

    fun check() {
        if (status == WdStatus.Checking) return
        status = WdStatus.Checking
        scope.launch {
            status = withContext(Dispatchers.IO) {
                try {
                    connect().use { remote ->
                        val found = WebDesktop.probe(remote)
                        if (found == null) WdStatus.NotInstalled else {
                            // Read over the pinned SSH login, so it can be trusted without asking.
                            found.certSha256?.let { store.pin = it }
                            WdStatus.Ready(found)
                        }
                    }
                } catch (e: Exception) {
                    WdStatus.Failed(describeError(e))
                }
            }
        }
    }

    fun open() {
        val info = info ?: return check()
        if (opening) return
        if (password.isBlank()) {
            message = "Enter the Web Desktop password first. The server printed it when it was installed."
            return
        }
        opening = true
        scope.launch {
            try {
                val url = withContext(Dispatchers.IO) { prepare(info) }
                if (url != null) onOpen(url)
            } catch (e: Exception) {
                message = describeError(e)
            } finally {
                opening = false
            }
        }
    }

    /** Returns the sign-in link, or null when the user first has to confirm a certificate. */
    private fun prepare(info: WebDesktopInfo): String? {
        val pin = info.certSha256 ?: store.pin.ifEmpty { null }
        if (pin == null) {
            trust = PendingTrust(WebDesktop.fetchFingerprint(info.host, info.port), changed = false)
            return null
        }
        val user = info.user.ifEmpty { sshUser() }
        try {
            WebDesktop.checkLogin(info.host, info.port, pin, user, password)
        } catch (e: WebDesktopCertificateException) {
            if (info.certSha256 != null) throw e
            trust = PendingTrust(e.actual, changed = true)
            return null
        }
        store.password = password
        val key = listOf(info.host, info.port, pin, user, password)
        val current = proxy
        if (current != null && current.isOpen && key == proxyKey) return current.newUrl()
        current?.close()
        return WebDesktopProxy(info.host, info.port, pin, user, password, log = log).also {
            proxy = it
            proxyKey = key
        }.url
    }

    fun accept(fingerprint: String) {
        store.pin = fingerprint
        trust = null
        open()
    }

    fun reject() {
        trust = null
    }

    fun close() {
        proxy?.close()
        proxy = null
    }
}

/** The Web Desktop card: where it is, the password, and the button that opens it. */
@Composable
fun WebDesktopPanel(state: WebDesktopState, openLabel: String, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { if (state.status == WdStatus.Unknown) state.check() }
    Panel("Web Desktop", modifier) {
        Text(
            "The server's own graphical desktop, with windows, a file manager and a terminal.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        when (val s = state.status) {
            WdStatus.Unknown, WdStatus.Checking -> Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Looking for it on the server…")
            }
            WdStatus.NotInstalled -> {
                Text("Not installed on this server. To add it, run on the server:")
                SelectionContainer {
                    Text(WEB_DESKTOP_INSTALL, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
                Text("It prints a password; enter it here afterwards.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = state::check) { Text("Check again") }
            }
            is WdStatus.Failed -> {
                Text(s.reason, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = state::check) { Text("Try again") }
            }
            is WdStatus.Ready -> ReadyContent(state, s.info, openLabel)
        }
    }
    state.trust?.let { t ->
        AlertDialog(
            onDismissRequest = state::reject,
            title = { Text(if (t.changed) "Certificate changed" else "Trust this Web Desktop?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (t.changed) "The Web Desktop now shows a different certificate. That is expected after reinstalling it; otherwise do not continue."
                        else "Your login cannot read the desktop's certificate, so compare its fingerprint with the server's once."
                    )
                    Text("On the server:", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer {
                        Text(
                            "sudo openssl x509 -noout -fingerprint -sha256 -in ${WebDesktop.CERT}",
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text("This one:", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer {
                        Text(t.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { Button(onClick = { state.accept(t.fingerprint) }) { Text("They match, trust it") } },
            dismissButton = { TextButton(onClick = state::reject) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ReadyContent(state: WebDesktopState, info: WebDesktopInfo, openLabel: String) {
    InfoLine("Address", info.address)
    InfoLine("User name", info.user.ifEmpty { "your SSH user" })
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = state.password,
        onValueChange = { state.password = it.trim() },
        label = { Text("Web Desktop password") },
        singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { show = !show }) { Icon(AppIcons.Visibility, if (show) "Hide" else "Show") }
        },
        modifier = Modifier.fillMaxWidth().testTag("wd-password")
    )
    AnimatedVisibility(state.message != null) {
        Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { state.message = null; state.open() },
            enabled = !state.opening,
            modifier = Modifier.testTag("wd-open")
        ) {
            if (state.opening) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(AppIcons.Desktop, null)
            Text("  $openLabel")
        }
        TextButton(onClick = state::check) { Text("Refresh") }
    }
    Text(
        "Signs in for you and checks the server's certificate, so there is no browser warning. " +
            "The desktop keeps running when you close it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
