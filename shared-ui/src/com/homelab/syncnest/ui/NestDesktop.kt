package com.homelab.syncnest.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.io.Closeable
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * An app on the SyncNest Desktop. [content] draws it inside its window; it runs on this device and
 * reaches the server only for what it shows (a folder listing, a reading, a shell).
 */
class DesktopApp(
    val id: String,
    val title: String,
    val icon: ImageVector,
    /** More than one window at a time (terminals). */
    val multiple: Boolean = false,
    val content: @Composable (DesktopWindow) -> Unit
)

class DesktopWindow internal constructor(val id: Int, val app: DesktopApp, x: Float, y: Float, w: Float, h: Float) {
    var x by mutableFloatStateOf(x)
    var y by mutableFloatStateOf(y)
    var width by mutableFloatStateOf(w)
    var height by mutableFloatStateOf(h)
    var minimized by mutableStateOf(false)
    var maximized by mutableStateOf(false)
    var title by mutableStateOf(app.title)
    internal var z by mutableIntStateOf(0)

    private val held = mutableMapOf<String, Closeable>()

    /** Something this window owns (a terminal session), closed with the window. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Closeable> keep(key: String, create: () -> T): T = held.getOrPut(key, create) as T

    /** What [keep] stored under [key], if anything. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Closeable> kept(key: String): T? = held[key] as T?

    internal fun release() {
        held.values.forEach { runCatching { it.close() } }
        held.clear()
    }
}

/** The open windows. Lives as long as the app, so leaving the desktop and coming back keeps them. */
class DesktopState {
    val windows = mutableStateListOf<DesktopWindow>()
    private var nextId = 1
    private var nextZ = 1
    /** Data passed to the next window an app opens (for example a command to type). */
    internal val launchArgs = mutableMapOf<Int, String>()

    fun open(app: DesktopApp, arg: String? = null): DesktopWindow {
        if (!app.multiple) windows.firstOrNull { it.app.id == app.id }?.let { focus(it); return it }
        val n = windows.size
        val w = DesktopWindow(nextId++, app, 40f + 28f * (n % 6), 24f + 28f * (n % 6), 760f, 500f)
        arg?.let { launchArgs[w.id] = it }
        windows += w
        focus(w)
        return w
    }

    fun argument(w: DesktopWindow): String? = launchArgs[w.id]

    fun focus(w: DesktopWindow) {
        w.minimized = false
        w.z = nextZ++
    }

    fun close(w: DesktopWindow) {
        windows.remove(w)
        launchArgs.remove(w.id)
        w.release()
    }

    /** Closes every window, ending every terminal. */
    fun closeAll() {
        windows.toList().forEach(::close)
    }

    val front: DesktopWindow? get() = windows.filter { !it.minimized }.maxByOrNull { it.z }
}

/**
 * The SyncNest Desktop: a desktop that runs entirely on this phone, tablet or computer, with
 * windows for the file manager, server health and terminals. The server runs nothing for it; each
 * app connects over the existing SSH login only while it needs to. Wide screens get movable,
 * resizable windows; narrow ones show one app at a time with a dock to switch.
 */
@Composable
fun NestDesktop(
    state: DesktopState,
    apps: List<DesktopApp>,
    serverName: String,
    modifier: Modifier = Modifier,
    onExit: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.4f
    BoxWithConstraints(modifier.fillMaxSize().testTag("nest-desktop")) {
        val compact = maxWidth < 700.dp
        Wallpaper(dark)
        Column(Modifier.fillMaxSize()) {
            TopBar(serverName, state, onExit)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val areaW = maxWidth.value
                val areaH = maxHeight.value
                LauncherIcons(apps, state, compact)
                val shown = state.windows.filter { !it.minimized }.sortedBy { it.z }
                val front = state.front
                for (w in shown) {
                    androidx.compose.runtime.key(w.id) {
                        WindowFrame(w, state, focused = w === front, compact = compact, areaW = areaW, areaH = areaH)
                    }
                }
                if (state.windows.isEmpty()) {
                    Text(
                        "Everything here runs on this device. The server only works while an app asks it something.",
                        style = MaterialTheme.typography.bodySmall,
                        color = (if (dark) Color.White else Color.Black).copy(alpha = 0.55f),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                    )
                }
            }
            Dock(apps, state)
        }
    }
}

@Composable
private fun Wallpaper(dark: Boolean) {
    val s = MaterialTheme.colorScheme
    val base = if (dark) lerp(s.background, Color.Black, 0.25f) else lerp(s.background, Color.White, 0.2f)
    val a = s.primary.copy(alpha = if (dark) 0.38f else 0.28f)
    val b = s.tertiary.copy(alpha = if (dark) 0.30f else 0.22f)
    val c = s.secondary.copy(alpha = if (dark) 0.26f else 0.2f)
    // Drawn once; nothing on the desktop animates while it is idle.
    Canvas(Modifier.fillMaxSize()) {
        drawRect(base)
        drawCircle(Brush.radialGradient(listOf(a, Color.Transparent), Offset(size.width * 0.15f, size.height * 0.2f), size.maxDimension * 0.55f),
            size.maxDimension * 0.55f, Offset(size.width * 0.15f, size.height * 0.2f))
        drawCircle(Brush.radialGradient(listOf(b, Color.Transparent), Offset(size.width * 0.9f, size.height * 0.85f), size.maxDimension * 0.6f),
            size.maxDimension * 0.6f, Offset(size.width * 0.9f, size.height * 0.85f))
        drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), Offset(size.width * 0.75f, size.height * 0.05f), size.maxDimension * 0.35f),
            size.maxDimension * 0.35f, Offset(size.width * 0.75f, size.height * 0.05f))
    }
}

@Composable
private fun TopBar(serverName: String, state: DesktopState, onExit: (() -> Unit)?) {
    val s = MaterialTheme.colorScheme
    var time by remember { mutableStateOf(LocalTime.now()) }
    // Wakes once a minute, on the minute, to update the clock.
    LaunchedEffect(Unit) {
        while (true) {
            time = LocalTime.now()
            delay((60 - time.second) * 1000L - time.nano / 1_000_000 + 50)
        }
    }
    Row(
        Modifier.fillMaxWidth().height(34.dp).background(s.surface.copy(alpha = 0.55f)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(16.dp).clip(RoundedCornerShape(5.dp)).background(Brush.linearGradient(listOf(s.primary, s.tertiary))))
        Text("SyncNest", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text("·  $serverName", style = MaterialTheme.typography.labelMedium, color = s.onSurfaceVariant, maxLines = 1,
            modifier = Modifier.weight(1f))
        val live = state.windows.count { w -> w.app.id == "terminal" }
        if (live > 0) {
            Text(if (live == 1) "1 terminal" else "$live terminals", style = MaterialTheme.typography.labelMedium, color = s.onSurfaceVariant)
        }
        Text(time.format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.labelLarge)
        if (onExit != null) {
            Text(
                "Exit", style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onExit)
                    .padding(horizontal = 8.dp, vertical = 2.dp).testTag("desktop-exit")
            )
        }
    }
}

@Composable
private fun LauncherIcons(apps: List<DesktopApp>, state: DesktopState, compact: Boolean) {
    val s = MaterialTheme.colorScheme
    val size: Dp = if (compact) 64.dp else 76.dp
    val layout: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        if (compact) Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { inner() }
        else Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { inner() }
    }
    layout {
        apps.forEach { app ->
            Column(
                Modifier.width(size + 12.dp).clip(RoundedCornerShape(14.dp))
                    .clickable { state.open(app) }.padding(vertical = 6.dp).testTag("launch-${app.id}"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier.size(size - 16.dp).shadow(6.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
                        .background(Brush.linearGradient(listOf(lerp(s.primary, s.tertiary, appTint(app.id)), lerp(s.primary, s.secondary, 0.6f)))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(app.icon, null, tint = s.onPrimary, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text(app.title, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

private fun appTint(id: String): Float = (id.hashCode().and(0xFF)) / 255f

@Composable
private fun WindowFrame(w: DesktopWindow, state: DesktopState, focused: Boolean, compact: Boolean, areaW: Float, areaH: Float) {
    val s = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val full = compact || w.maximized
    // Keep windows reachable when the screen gets smaller.
    val width = if (full) areaW else w.width.coerceIn(320f, areaW.coerceAtLeast(320f))
    val height = if (full) areaH else w.height.coerceIn(220f, areaH.coerceAtLeast(220f))
    val x = if (full) 0f else w.x.coerceIn(-(width - 120f), (areaW - 120f).coerceAtLeast(0f))
    val y = if (full) 0f else w.y.coerceIn(0f, (areaH - 40f).coerceAtLeast(0f))
    val shape = if (full) RoundedCornerShape(0.dp) else RoundedCornerShape(14.dp)
    val shownX by androidx.compose.runtime.rememberUpdatedState(x)
    val shownY by androidx.compose.runtime.rememberUpdatedState(y)
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.94f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.96f),
        modifier = Modifier.offset { IntOffset(with(density) { x.dp.roundToPx() }, with(density) { y.dp.roundToPx() }) }
    ) {
        Column(
            Modifier.size(width.dp, height.dp)
                .shadow(if (focused) 22.dp else 8.dp, shape)
                .clip(shape)
                .background(s.surface)
                .border(1.dp, if (focused) s.primary.copy(alpha = 0.45f) else s.outlineVariant.copy(alpha = 0.5f), shape)
                .pointerInput(w) { detectTapGestures(onPress = { state.focus(w) }) }
                .testTag("window-${w.app.id}")
        ) {
            // Title bar: drag to move, double-click to maximize.
            Row(
                Modifier.fillMaxWidth().height(36.dp)
                    .background(if (focused) s.surfaceContainerHigh else s.surfaceContainer)
                    .pointerInput(w, full) {
                        if (!full) detectDragGestures(onDragStart = { state.focus(w); w.x = shownX; w.y = shownY }) { change, drag ->
                            change.consume()
                            w.x += drag.x / density.density
                            w.y += drag.y / density.density
                        }
                    }
                    .pointerInput(w, compact) {
                        detectTapGestures(onDoubleTap = { if (!compact) w.maximized = !w.maximized }, onPress = { state.focus(w) })
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrafficLight(Color(0xFFFF5F57), "Close", "close-${w.app.id}") { state.close(w) }
                TrafficLight(Color(0xFFFEBC2E), "Minimize", "min-${w.app.id}") { w.minimized = true }
                if (!compact) TrafficLight(Color(0xFF28C840), "Maximize", "max-${w.app.id}") { w.maximized = !w.maximized }
                Spacer(Modifier.width(4.dp))
                Icon(w.app.icon, null, Modifier.size(16.dp), tint = s.primary)
                Text(w.title, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                w.app.content(w)
                if (!full) ResizeHandle(w, width, height, Modifier.align(Alignment.BottomEnd))
            }
        }
    }
}

@Composable
private fun TrafficLight(color: Color, label: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(13.dp).clip(CircleShape).background(color)
            .border(0.5.dp, Color.Black.copy(alpha = 0.15f), CircleShape)
            .clickable(onClickLabel = label, onClick = onClick)
            .testTag(tag)
    )
}

@Composable
private fun ResizeHandle(w: DesktopWindow, width: Float, height: Float, modifier: Modifier) {
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val shownWidth by androidx.compose.runtime.rememberUpdatedState(width)
    val shownHeight by androidx.compose.runtime.rememberUpdatedState(height)
    Canvas(
        modifier.size(18.dp).pointerInput(w) {
            detectDragGestures(onDragStart = { w.width = shownWidth; w.height = shownHeight }) { change, drag ->
                change.consume()
                w.width = (w.width + drag.x / density.density).coerceAtLeast(320f)
                w.height = (w.height + drag.y / density.density).coerceAtLeast(220f)
            }
        }
    ) {
        for (i in 1..3) {
            val o = i * size.width / 4
            drawLine(color, Offset(size.width - 2f, o), Offset(o, size.height - 2f), strokeWidth = 1.5f)
        }
    }
}

@Composable
private fun Dock(apps: List<DesktopApp>, state: DesktopState) {
    val s = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(bottom = 10.dp, top = 6.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.shadow(12.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
                .background(s.surfaceContainerHigh.copy(alpha = 0.85f))
                .border(1.dp, s.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            apps.forEach { app ->
                val open = state.windows.filter { it.app.id == app.id }
                DockItem(app.icon, app.title, running = open.isNotEmpty(), tag = "dock-${app.id}") {
                    val target = open.maxByOrNull { it.z }
                    when {
                        target == null -> state.open(app)
                        target === state.front -> target.minimized = true
                        else -> state.focus(target)
                    }
                }
            }
            // Separately listed: each extra window (a second terminal...).
            val extras = state.windows.groupBy { it.app.id }.values.flatMap { it.sortedBy { w -> w.id }.drop(1) }
            if (extras.isNotEmpty()) {
                Box(Modifier.width(1.dp).height(28.dp).background(s.outlineVariant))
                extras.forEach { w ->
                    DockItem(w.app.icon, w.title, running = true, tag = "dock-window-${w.id}") {
                        if (w === state.front) w.minimized = true else state.focus(w)
                    }
                }
            }
            if (state.windows.isNotEmpty()) {
                Box(Modifier.width(1.dp).height(28.dp).background(s.outlineVariant))
                DockItem(AppIcons.Power, "Close all windows", running = false, tag = "dock-close-all") { state.closeAll() }
            }
        }
    }
}

@Composable
private fun DockItem(icon: ImageVector, label: String, running: Boolean, tag: String, onClick: () -> Unit) {
    val s = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                .background(if (running) s.primaryContainer else s.surfaceContainerHighest.copy(alpha = 0.6f))
                .clickable(onClickLabel = label, onClick = onClick)
                .testTag(tag),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, label, tint = if (running) s.primary else s.onSurfaceVariant, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(3.dp))
        Box(Modifier.size(4.dp).clip(CircleShape).background(if (running) s.primary else Color.Transparent))
    }
}

/** A terminal app for the desktop: each window is its own shell, ended when the window closes. */
fun terminalApp(
    state: DesktopState,
    scope: kotlinx.coroutines.CoroutineScope,
    connect: () -> com.homelab.tgsync.core.SftpRemote,
    touchKeys: Boolean,
    fontSize: () -> Float,
    onFontSize: (Float) -> Unit
): DesktopApp = DesktopApp("terminal", "Terminal", AppIcons.Terminal, multiple = true) { w ->
    val session = w.keep("session") { TerminalSession(scope, connect, state.argument(w)) }
    LaunchedEffect(session.title) {
        w.title = session.title.ifEmpty { "Terminal" }.take(48)
    }
    var size by remember { mutableFloatStateOf(fontSize()) }
    TerminalView(session, Modifier.fillMaxSize(), touchKeys = touchKeys, fontSize = size, onFontSize = { size = it; onFontSize(it) })
}
