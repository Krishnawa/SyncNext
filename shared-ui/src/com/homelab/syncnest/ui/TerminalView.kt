package com.homelab.syncnest.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homelab.tgsync.core.TermAttr
import com.homelab.tgsync.core.TermColor
import com.homelab.tgsync.core.TermLine
import com.homelab.tgsync.core.TermSnapshot

/** Terminal colours, picked to match the app's theme. */
class TermPalette(val background: Color, val foreground: Color, val cursor: Color, val selection: Color, val ansi: List<Color>) {
    fun color(c: Int, default: Color): Color = when {
        c == TermColor.DEFAULT -> default
        TermColor.isRgb(c) -> Color(0xFF000000.toInt() or TermColor.rgbValue(c))
        c < 16 -> ansi[c]
        c < 232 -> {
            val i = c - 16
            fun level(v: Int) = if (v == 0) 0 else 55 + v * 40
            Color(level(i / 36), level((i / 6) % 6), level(i % 6))
        }
        else -> (8 + (c - 232) * 10).let { Color(it, it, it) }
    }

    companion object {
        private fun hex(vararg v: Long) = v.map { Color(0xFF000000 or it) }

        /** One Dark-style colours on a deep background tinted by the theme. */
        private val darkAnsi = hex(
            0x3B4048, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xC8CCD4,
            0x5C6370, 0xFF7A85, 0xB5E890, 0xFFD68A, 0x82C4FF, 0xDE9BF0, 0x7FD6E0, 0xFFFFFF
        )
        private val lightAnsi = hex(
            0x383A42, 0xCA1243, 0x3E8B2E, 0x986801, 0x2F6FD6, 0xA626A4, 0x0184BC, 0x8A8F98,
            0x696C77, 0xE45649, 0x50A14F, 0xC18401, 0x4078F2, 0xB751B6, 0x0997B3, 0x202227
        )

        @Composable
        fun fromTheme(): TermPalette {
            val s = MaterialTheme.colorScheme
            val dark = s.background.luminance() < 0.4f
            return if (dark) {
                TermPalette(
                    background = lerp(s.background, Color.Black, 0.35f),
                    foreground = lerp(s.onBackground, Color.White, 0.1f),
                    cursor = s.primary,
                    selection = s.primary.copy(alpha = 0.3f),
                    ansi = darkAnsi
                )
            } else {
                TermPalette(
                    background = lerp(s.background, Color.White, 0.6f),
                    foreground = Color(0xFF24292F),
                    cursor = s.primary,
                    selection = s.primary.copy(alpha = 0.25f),
                    ansi = lightAnsi
                )
            }
        }
    }
}

private const val SENTINEL = "  "

/**
 * The terminal: the screen, a slim tool bar and, on touch screens, a row of keys the on-screen
 * keyboard lacks (Esc, Tab, Ctrl, arrows...). The screen is only redrawn when the server sends
 * something; the cursor does not blink, so an idle terminal costs nothing.
 */
@Composable
fun TerminalView(
    session: TerminalSession,
    modifier: Modifier = Modifier,
    touchKeys: Boolean = false,
    showToolbar: Boolean = true,
    fontSize: Float = 14f,
    onFontSize: (Float) -> Unit = {}
) {
    val palette = TermPalette.fromTheme()
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val density = LocalDensity.current
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var scrolledBack by remember { mutableIntStateOf(0) }
    var field by remember { mutableStateOf(TextFieldValue(SENTINEL, TextRange(SENTINEL.length))) }
    val version by session.changes.collectAsState()

    val baseStyle = remember(fontSize) {
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = fontSize.sp, lineHeight = (fontSize * 1.3f).sp)
    }
    val cell = remember(baseStyle, density) {
        val probe = measurer.measure("MMMMMMMMMM", baseStyle)
        Size(probe.size.width / 10f, probe.size.height.toFloat())
    }

    fun sendInput(text: String) {
        var out = text
        if (ctrl || alt) {
            val first = out.firstOrNull()
            if (first != null) {
                var head = first.toString()
                if (ctrl) controlCode(first)?.let { head = it.toString() }
                if (alt) head = "\u001b$head"
                out = head + out.drop(1)
            }
            ctrl = false
            alt = false
        }
        scrolledBack = 0
        session.send(out)
    }

    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val app = session.emulator.applicationCursorKeys
        val mods = modifierCode(e.isShiftPressed, e.isAltPressed, e.isCtrlPressed)
        fun cursor(letter: Char) = when {
            mods > 1 -> "\u001b[1;$mods$letter"
            app -> "\u001bO$letter"
            else -> "\u001b[$letter"
        }
        fun tilde(n: Int) = if (mods > 1) "\u001b[$n;$mods~" else "\u001b[$n~"
        if (e.isCtrlPressed && e.isShiftPressed) {
            when (e.key) {
                Key.V -> { clipboard.getText()?.text?.let { scrolledBack = 0; session.paste(it) }; return true }
                Key.C -> { clipboard.setText(AnnotatedString(session.emulator.text(includeHistory = false))); return true }
            }
        }
        val seq: String? = when (e.key) {
            Key.Enter, Key.NumPadEnter -> "\r"
            Key.Backspace -> if (e.isCtrlPressed) "\u0008" else "\u007f"
            Key.Tab -> if (e.isShiftPressed) "\u001b[Z" else "\t"
            Key.Escape -> "\u001b"
            Key.DirectionUp -> cursor('A')
            Key.DirectionDown -> cursor('B')
            Key.DirectionRight -> cursor('C')
            Key.DirectionLeft -> cursor('D')
            Key.MoveHome -> cursor('H')
            Key.MoveEnd -> cursor('F')
            Key.PageUp -> if (e.isShiftPressed && !session.emulator.alternate) {
                scrolledBack = (scrolledBack + session.emulator.rows - 1).coerceAtMost(session.emulator.scrollbackSize); return true
            } else tilde(5)
            Key.PageDown -> if (e.isShiftPressed && !session.emulator.alternate) {
                scrolledBack = (scrolledBack - session.emulator.rows + 1).coerceAtLeast(0); return true
            } else tilde(6)
            Key.Insert -> tilde(2)
            Key.Delete -> tilde(3)
            Key.F1 -> "\u001bOP"
            Key.F2 -> "\u001bOQ"
            Key.F3 -> "\u001bOR"
            Key.F4 -> "\u001bOS"
            Key.F5 -> tilde(15)
            Key.F6 -> tilde(17)
            Key.F7 -> tilde(18)
            Key.F8 -> tilde(19)
            Key.F9 -> tilde(20)
            Key.F10 -> tilde(21)
            Key.F11 -> tilde(23)
            Key.F12 -> tilde(24)
            else -> null
        }
        if (seq != null) {
            ctrl = false; alt = false
            scrolledBack = 0
            session.send(seq)
            return true
        }
        val cp = e.utf16CodePoint
        if ((e.isCtrlPressed || e.isAltPressed) && cp > 0) {
            val ch = cp.toChar()
            var text = if (e.isCtrlPressed) controlCode(ch)?.toString() ?: return false else ch.toString()
            if (e.isAltPressed) text = "\u001b$text"
            scrolledBack = 0
            session.send(text)
            return true
        }
        return false
    }

    Column(modifier.background(palette.background)) {
        if (showToolbar) {
            TerminalToolbar(session, palette, fontSize, onFontSize,
                paste = { clipboard.getText()?.text?.let { scrolledBack = 0; session.paste(it) } },
                copy = { clipboard.setText(AnnotatedString(session.emulator.text(includeHistory = false))) })
        }
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    focus.requestFocus()
                    keyboard?.show()
                }
                .scrollable(
                    orientation = Orientation.Vertical,
                    state = rememberScrollableState { delta ->
                        if (session.emulator.alternate) return@rememberScrollableState 0f
                        val lines = (delta / cell.height).toInt()
                        if (lines != 0) {
                            scrolledBack = (scrolledBack + lines).coerceIn(0, session.emulator.scrollbackSize)
                            lines * cell.height
                        } else 0f
                    }
                )
                .testTag("terminal-screen")
        ) {
            val pad = with(density) { 8.dp.toPx() }
            val widthPx = constraints.maxWidth - 2 * pad
            val heightPx = constraints.maxHeight - 2 * pad
            val cols = (widthPx / cell.width).toInt().coerceAtLeast(10)
            val rows = (heightPx / cell.height).toInt().coerceAtLeast(3)
            LaunchedEffect(cols, rows) {
                session.resize(cols, rows)
                session.start()
            }
            val snap = remember(version, scrolledBack, cols, rows) { session.emulator.snapshot(scrolledBack) }
            Canvas(Modifier.fillMaxSize()) {
                drawScreen(snap, palette, cell, pad, baseStyle, measurer, focused)
            }
            // Receives typing: hardware keys arrive as key events, the on-screen keyboard as text.
            BasicTextField(
                value = field,
                onValueChange = { v ->
                    // Compared with the last text this field held, not with a fixed value: typing
                    // can arrive before a reset reaches the field, and must not be sent twice.
                    val old = field.text
                    val now = v.text
                    when {
                        now.length > old.length && now.startsWith(old) -> sendInput(now.substring(old.length).replace('\n', '\r'))
                        now.length < old.length -> repeat(old.length - now.length) { sendInput("\u007f") }
                        now != old -> {
                            val common = now.commonPrefixWith(old).length
                            repeat(old.length - common) { sendInput("\u007f") }
                            sendInput(now.substring(common).replace('\n', '\r'))
                        }
                    }
                    // Keep what was typed (so the next change is measured from it), and start
                    // again only when it gets long or the keyboard has deleted into the padding.
                    field = if (now.length in SENTINEL.length..200 && now.startsWith(SENTINEL)) {
                        TextFieldValue(now, TextRange(now.length))
                    } else TextFieldValue(SENTINEL, TextRange(SENTINEL.length))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(onSend = { sendInput("\r") }, onDone = { sendInput("\r") }, onGo = { sendInput("\r") }),
                modifier = Modifier.size(1.dp).alpha(0f)
                    .focusRequester(focus)
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent(::onKey)
                    .testTag("terminal-input")
            )
            if (scrolledBack > 0) {
                Text(
                    "↑ $scrolledBack lines back · tap a key to return",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.background,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                        .clip(RoundedCornerShape(8.dp)).background(palette.foreground.copy(alpha = 0.8f))
                        .clickable { scrolledBack = 0 }.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            when (val s = session.status) {
                TermStatus.Idle, TermStatus.Connecting -> Row(
                    Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp))
                        .background(palette.foreground.copy(alpha = 0.08f)).padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.cursor)
                    Text("Connecting to the server…", color = palette.foreground)
                }
                is TermStatus.Ended -> Column(
                    Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(s.reason, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = session::reconnect, modifier = Modifier.testTag("terminal-reconnect")) { Text("Reconnect") }
                }
                TermStatus.Connected -> {}
            }
        }
        if (touchKeys) {
            ExtraKeys(palette, ctrl, alt,
                onCtrl = { ctrl = !ctrl }, onAlt = { alt = !alt },
                send = { scrolledBack = 0; ctrl = false; alt = false; session.send(it) },
                cursor = { letter -> if (session.emulator.applicationCursorKeys) "\u001bO$letter" else "\u001b[$letter" },
                keyboard = { focus.requestFocus(); keyboard?.show() })
        }
    }
    LaunchedEffect(session.status) {
        if (session.status == TermStatus.Connected) runCatching { focus.requestFocus() }
    }
}

private fun controlCode(c: Char): Char? = when (c) {
    in 'a'..'z' -> (c.code - 'a'.code + 1).toChar()
    in 'A'..'Z' -> (c.code - 'A'.code + 1).toChar()
    '@', ' ', '2' -> 0.toChar()
    '[', '3' -> 27.toChar()
    '\\', '4' -> 28.toChar()
    ']', '5' -> 29.toChar()
    '^', '6' -> 30.toChar()
    '_', '-', '7' -> 31.toChar()
    '?', '8' -> 127.toChar()
    else -> null
}

private fun modifierCode(shift: Boolean, alt: Boolean, ctrl: Boolean): Int =
    1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

private fun DrawScope.drawScreen(
    snap: TermSnapshot,
    palette: TermPalette,
    cell: Size,
    pad: Float,
    base: TextStyle,
    measurer: androidx.compose.ui.text.TextMeasurer,
    focused: Boolean
) {
    drawRect(palette.background)
    val run = StringBuilder()
    snap.lines.forEachIndexed { row, line ->
        val top = pad + row * cell.height
        // Backgrounds first, in runs of one colour.
        var start = 0
        while (start < line.cols) {
            val bgc = cellBackground(line, start, palette)
            var end = start + 1
            while (end < line.cols && cellBackground(line, end, palette) == bgc) end++
            if (bgc != palette.background) {
                drawRect(bgc, Offset(pad + start * cell.width, top), Size((end - start) * cell.width, cell.height))
            }
            start = end
        }
        // Then text, in runs of one style. Anything that is not plain ASCII is drawn on its own at
        // its cell, so a font without that character cannot push the rest of the line sideways.
        var i = 0
        while (i < line.cols) {
            val cp = line.cp[i]
            if (cp == TermLine.WIDE_TAIL || (cp == ' '.code && line.at[i] and TermAttr.UNDERLINE == 0 && line.at[i] and TermAttr.STRIKE == 0)) { i++; continue }
            val style = spanFor(line, i, palette)
            run.setLength(0)
            var j = i
            if (cp < 0x7F) {
                while (j < line.cols && line.cp[j] in 0x20 until 0x7F && line.fg[j] == line.fg[i] && line.bg[j] == line.bg[i] && line.at[j] == line.at[i]) {
                    run.append(line.cp[j].toChar()); j++
                }
            } else {
                run.appendCodePoint(cp); j = i + 1
            }
            val layout: TextLayoutResult = measurer.measure(AnnotatedString(run.toString(), style), base, softWrap = false, maxLines = 1)
            drawText(layout, topLeft = Offset(pad + i * cell.width, top))
            i = j
        }
    }
    if (snap.cursorX >= 0 && snap.cursorY >= 0) {
        val topLeft = Offset(pad + snap.cursorX * cell.width, pad + snap.cursorY * cell.height)
        if (focused) {
            drawRect(palette.cursor.copy(alpha = 0.75f), topLeft, cell)
            val line = snap.lines[snap.cursorY]
            val cp = line.cp.getOrNull(snap.cursorX) ?: ' '.code
            if (cp != ' '.code && cp != TermLine.WIDE_TAIL) {
                val layout = measurer.measure(
                    AnnotatedString(String(Character.toChars(cp)), SpanStyle(color = palette.background)), base, softWrap = false, maxLines = 1
                )
                drawText(layout, topLeft = topLeft)
            }
        } else {
            drawRect(palette.cursor.copy(alpha = 0.8f), topLeft, cell, style = Stroke(width = 1.5f))
        }
    }
}

private fun cellBackground(line: TermLine, i: Int, p: TermPalette): Color =
    if (line.at[i] and TermAttr.INVERSE != 0) p.color(line.fg[i], p.foreground) else p.color(line.bg[i], p.background)

private fun spanFor(line: TermLine, i: Int, p: TermPalette): SpanStyle {
    val a = line.at[i]
    var color = if (a and TermAttr.INVERSE != 0) p.color(line.bg[i], p.background) else p.color(line.fg[i], p.foreground)
    if (a and TermAttr.DIM != 0) color = color.copy(alpha = 0.6f)
    if (a and TermAttr.HIDDEN != 0) color = Color.Transparent
    val decoration = when {
        a and TermAttr.UNDERLINE != 0 && a and TermAttr.STRIKE != 0 -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        a and TermAttr.UNDERLINE != 0 -> TextDecoration.Underline
        a and TermAttr.STRIKE != 0 -> TextDecoration.LineThrough
        else -> null
    }
    return SpanStyle(
        color = color,
        fontWeight = if (a and TermAttr.BOLD != 0) FontWeight.Bold else null,
        fontStyle = if (a and TermAttr.ITALIC != 0) FontStyle.Italic else null,
        textDecoration = decoration
    )
}

@Composable
private fun TerminalToolbar(
    session: TerminalSession,
    palette: TermPalette,
    fontSize: Float,
    onFontSize: (Float) -> Unit,
    paste: () -> Unit,
    copy: () -> Unit
) {
    val live = session.status == TermStatus.Connected
    Row(
        Modifier.fillMaxWidth().background(lerp(palette.background, palette.foreground, 0.06f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape).background(
                when (session.status) {
                    TermStatus.Connected -> Color(0xFF3FB950)
                    TermStatus.Connecting, TermStatus.Idle -> Color(0xFFD29922)
                    is TermStatus.Ended -> Color(0xFF8B949E)
                }
            )
        )
        Text(
            session.title.ifEmpty { if (live) "Connected" else "Terminal" },
            color = palette.foreground.copy(alpha = 0.8f),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        ToolChip("A−", palette) { onFontSize((fontSize - 1f).coerceAtLeast(8f)) }
        ToolChip("A+", palette) { onFontSize((fontSize + 1f).coerceAtMost(28f)) }
        ToolChip("Copy", palette, onClick = copy)
        ToolChip("Paste", palette, enabled = live, onClick = paste)
    }
}

@Composable
private fun ToolChip(label: String, palette: TermPalette, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label,
        color = palette.foreground.copy(alpha = if (enabled) 0.85f else 0.35f),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(RoundedCornerShape(8.dp))
            .border(1.dp, palette.foreground.copy(alpha = 0.15f), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun ExtraKeys(
    palette: TermPalette,
    ctrl: Boolean,
    alt: Boolean,
    onCtrl: () -> Unit,
    onAlt: () -> Unit,
    send: (String) -> Unit,
    cursor: (Char) -> String,
    keyboard: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().background(lerp(palette.background, palette.foreground, 0.08f))
            .horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        KeyCap("⌨", palette, onClick = keyboard)
        KeyCap("ESC", palette) { send("\u001b") }
        KeyCap("TAB", palette) { send("\t") }
        KeyCap("CTRL", palette, active = ctrl, onClick = onCtrl, tag = "key-ctrl")
        KeyCap("ALT", palette, active = alt, onClick = onAlt)
        KeyCap("←", palette) { send(cursor('D')) }
        KeyCap("↑", palette) { send(cursor('A')) }
        KeyCap("↓", palette) { send(cursor('B')) }
        KeyCap("→", palette) { send(cursor('C')) }
        KeyCap("HOME", palette) { send(cursor('H')) }
        KeyCap("END", palette) { send(cursor('F')) }
        KeyCap("PGUP", palette) { send("\u001b[5~") }
        KeyCap("PGDN", palette) { send("\u001b[6~") }
        listOf("|", "~", "/", "-", "_", "$", "*", ">", "&").forEach { k -> KeyCap(k, palette) { send(k) } }
        Spacer(Modifier.width(4.dp))
    }
}

@Composable
private fun KeyCap(label: String, palette: TermPalette, active: Boolean = false, tag: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier.height(36.dp).clip(shape)
            .background(if (active) palette.cursor else palette.foreground.copy(alpha = 0.09f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp)
            .let { if (tag != null) it.testTag(tag) else it },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (active) palette.background else palette.foreground,
            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace)
        )
    }
}
