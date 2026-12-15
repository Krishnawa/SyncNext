package com.homelab.tgsync.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.homelab.syncnest.ui.WebDesktopPanel

/** The Web Desktop card on the Server tab. */
@Composable
fun WebDesktopTab(model: MainViewModel, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        WebDesktopPanel(model.webDesktop, "Open")
        Text(
            "Tip: turn the phone sideways for a wider desktop. The keyboard button is in the panel on the left edge.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp)
        )
    }
}

/** The server's desktop, full screen inside the app. Back closes it; the desktop keeps running. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebDesktopView(url: String, onTitle: (String) -> Unit = {}, close: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var view by remember { mutableStateOf<WebView?>(null) }
    BackHandler(onBack = close)
    // The password field's keyboard would otherwise stay open over the desktop.
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    DisposableEffect(Unit) {
        onDispose { view?.destroy() }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close, modifier = Modifier.testTag("wd-close")) { Icon(Icons.Filled.Close, "Close") }
            Text("Web Desktop", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { view?.reload() }) { Icon(Icons.Filled.Refresh, "Reload") }
        }
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(AndroidColor.BLACK)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        settings.setSupportZoom(false)
                        webChromeClient = object : WebChromeClient() {
                            // noVNC sets "<desktop name> - noVNC" once the desktop is connected.
                            override fun onReceivedTitle(view: WebView, title: String?) {
                                onTitle(title.orEmpty())
                            }
                            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                                android.util.Log.d("SyncNestWeb", "console ${message.messageLevel()}: ${message.message()}")
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            // Only the relay on this device; anything else opens nowhere.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.url.host != "127.0.0.1"
                            override fun onReceivedError(
                                view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError
                            ) {
                                android.util.Log.d("SyncNestWeb", "load error ${error.errorCode} ${error.description} ${request.url.path}")
                            }
                            override fun onPageFinished(view: WebView, url: String?) {
                                loading = false
                            }
                        }
                        loadUrl(url)
                        view = this
                    }
                },
                modifier = Modifier.fillMaxSize().testTag("wd-view")
            )
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
}
