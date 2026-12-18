package com.homelab.tgsync.core

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * One row of the terminal screen. Colours are [TermColor] values; attributes are [TermAttr] bits.
 * A wide character (CJK, most emoji) takes two cells: the second holds [WIDE_TAIL].
 */
class TermLine(cols: Int) {
    var cp = IntArray(cols) { ' '.code }; private set
    var fg = IntArray(cols) { TermColor.DEFAULT }; private set
    var bg = IntArray(cols) { TermColor.DEFAULT }; private set
    var at = IntArray(cols); private set
    /** True when the text runs on into the next line (it wrapped at the right edge). */
    var wrapped = false

    val cols get() = cp.size

    fun clear(from: Int, to: Int, background: Int) {
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(cols)) {
            cp[i] = ' '.code; fg[i] = TermColor.DEFAULT; bg[i] = background; at[i] = 0
        }
    }

    fun resize(n: Int) {
        if (n == cols) return
        val old = cols
        cp = cp.copyOf(n); fg = fg.copyOf(n); bg = bg.copyOf(n); at = at.copyOf(n)
        if (n > old) clear(old, n, TermColor.DEFAULT)
    }

    fun copy(): TermLine = TermLine(0).also {
        it.cp = cp.copyOf(); it.fg = fg.copyOf(); it.bg = bg.copyOf(); it.at = at.copyOf(); it.wrapped = wrapped
    }

    internal fun copyCell(from: Int, to: Int) {
        cp[to] = cp[from]; fg[to] = fg[from]; bg[to] = bg[from]; at[to] = at[from]
    }

    fun text(): String = buildString {
        for (c in cp) if (c != WIDE_TAIL) appendCodePoint(c)
    }.trimEnd()

    companion object {
        const val WIDE_TAIL = 0
    }
}

/** Colour encoding: [DEFAULT], a palette index 0-255, or [rgb]. */
object TermColor {
    const val DEFAULT = -1
    private const val RGB_FLAG = 1 shl 24
    fun rgb(r: Int, g: Int, b: Int) = RGB_FLAG or ((r and 255) shl 16) or ((g and 255) shl 8) or (b and 255)
    fun isRgb(c: Int) = c >= RGB_FLAG
    fun rgbValue(c: Int) = c and 0xFFFFFF
}

object TermAttr {
    const val BOLD = 1
    const val DIM = 2
    const val ITALIC = 4
    const val UNDERLINE = 8
    const val INVERSE = 16
    const val STRIKE = 32
    const val HIDDEN = 64
}

/** What the screen shows at one moment, for drawing. */
class TermSnapshot(
    val lines: List<TermLine>,
    val cols: Int,
    /** -1 when the cursor is hidden or scrolled out of view. */
    val cursorX: Int,
    val cursorY: Int,
    val scrollback: Int,
    val alternate: Boolean
)

/**
 * A VT100/xterm screen: enough of xterm for shells, less, nano, vim, htop, mc and tmux.
 * [feed] is called with the bytes the server sends; [reply] receives answers to the server's
 * questions (cursor position, device attributes). Thread-safe: feed and snapshot may be called
 * from different threads.
 */
class TerminalEmulator(
    cols: Int,
    rows: Int,
    private val scrollbackLimit: Int = 5000,
    private val reply: (ByteArray) -> Unit = {}
) {
    private val lock = Any()

    var cols = cols.coerceAtLeast(2); private set
    var rows = rows.coerceAtLeast(2); private set

    private var main = MutableList(this.rows) { TermLine(this.cols) }
    private var alt = MutableList(this.rows) { TermLine(this.cols) }
    private val history = ArrayDeque<TermLine>()
    private var screen = main
    val alternate get() = screen === alt

    private var x = 0
    private var y = 0
    private var wrapPending = false
    private var top = 0
    private var bottom = this.rows - 1

    private var fg = TermColor.DEFAULT
    private var bg = TermColor.DEFAULT
    private var attr = 0

    private var saved = SavedCursor(0, 0, TermColor.DEFAULT, TermColor.DEFAULT, 0, false)
    private data class SavedCursor(val x: Int, val y: Int, val fg: Int, val bg: Int, val attr: Int, val origin: Boolean)

    /** DECCKM: the arrow keys send ESC O A instead of ESC [ A. */
    @Volatile var applicationCursorKeys = false; private set
    @Volatile var bracketedPaste = false; private set
    @Volatile var cursorVisible = true; private set
    @Volatile var title = ""; private set
    private var autowrap = true
    private var originMode = false
    private var insertMode = false
    private var g0Graphics = false
    private var g1Graphics = false
    private var shiftOut = false
    private var lastChar = ' '.code

    // ---- Parser state ----
    private enum class State { GROUND, ESC, ESC_INTER, CSI, OSC, STRING, STRING_ESC, OSC_ESC }
    private var state = State.GROUND
    private val params = StringBuilder()
    private var csiPrivate = 0.toChar()
    private var csiInter = 0.toChar()
    private var escInter = 0.toChar()
    private val osc = StringBuilder()
    private var highSurrogate = 0.toChar()

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pending = ByteBuffer.allocate(0)
    private val chars = CharBuffer.allocate(8192)

    /** Feeds bytes from the server. */
    fun feed(bytes: ByteArray, length: Int = bytes.size) = synchronized(lock) {
        val input = if (pending.hasRemaining()) {
            ByteBuffer.allocate(pending.remaining() + length).put(pending).put(bytes, 0, length).also { it.flip() }
        } else ByteBuffer.wrap(bytes, 0, length)
        while (true) {
            chars.clear()
            val result = decoder.decode(input, chars, false)
            chars.flip()
            while (chars.hasRemaining()) process(chars.get())
            if (!result.isOverflow) break
        }
        pending = if (input.hasRemaining()) ByteBuffer.allocate(input.remaining()).put(input).also { it.flip() } else ByteBuffer.allocate(0)
    }

    /** Feeds text, for tests. */
    fun feed(text: String) = text.toByteArray().let { feed(it, it.size) }

    private fun process(c: Char) {
        if (Character.isHighSurrogate(c)) { highSurrogate = c; return }
        val cp = if (Character.isLowSurrogate(c) && highSurrogate != 0.toChar()) {
            Character.toCodePoint(highSurrogate, c).also { highSurrogate = 0.toChar() }
        } else c.code
        when (state) {
            State.GROUND -> ground(cp)
            State.ESC -> escape(cp)
            State.ESC_INTER -> { escCharset(escInter, cp); state = State.GROUND }
            State.CSI -> csi(cp)
            State.OSC -> when (cp) {
                0x07 -> { endOsc(); state = State.GROUND }
                0x1B -> state = State.OSC_ESC
                else -> if (osc.length < 4096) osc.appendCodePoint(cp)
            }
            State.OSC_ESC -> { endOsc(); state = State.GROUND; if (cp != '\\'.code) escape(cp) }
            State.STRING -> when (cp) {
                0x07 -> state = State.GROUND
                0x1B -> state = State.STRING_ESC
            }
            State.STRING_ESC -> state = if (cp == '\\'.code) State.GROUND else State.STRING
        }
    }

    private fun ground(cp: Int) {
        if (cp < 0x20 || cp == 0x7F) control(cp) else print(cp)
    }

    private fun control(cp: Int) {
        when (cp) {
            0x08 -> { if (x > 0) x--; wrapPending = false }
            0x09 -> { x = ((x / 8) + 1) * 8; if (x >= cols) x = cols - 1; wrapPending = false }
            0x0A, 0x0B, 0x0C -> { index(); wrapPending = false }
            0x0D -> { x = 0; wrapPending = false }
            0x0E -> shiftOut = true
            0x0F -> shiftOut = false
            0x1B -> { state = State.ESC }
        }
    }

    private fun print(code: Int) {
        var cp = code
        if (if (shiftOut) g1Graphics else g0Graphics) cp = decGraphics(cp)
        val width = charWidth(cp)
        if (width == 0) return
        if (wrapPending && autowrap) {
            screen[y].wrapped = true
            x = 0
            index()
        }
        wrapPending = false
        if (width == 2 && x == cols - 1) {
            if (!autowrap) return
            screen[y].clear(x, cols, bg)
            screen[y].wrapped = true
            x = 0
            index()
        }
        val line = screen[y]
        if (insertMode) {
            for (i in cols - 1 downTo x + width) line.copyCell(i - width, i)
        }
        // Writing over half of a wide character blanks the other half.
        if (line.cp[x] == TermLine.WIDE_TAIL && x > 0) line.clear(x - 1, x, bg)
        line.cp[x] = cp; line.fg[x] = fg; line.bg[x] = bg; line.at[x] = attr
        if (width == 2) {
            line.cp[x + 1] = TermLine.WIDE_TAIL; line.fg[x + 1] = fg; line.bg[x + 1] = bg; line.at[x + 1] = attr
        } else if (x + 1 < cols && line.cp[x + 1] == TermLine.WIDE_TAIL) {
            line.clear(x + 1, x + 2, bg)
        }
        lastChar = cp
        x += width
        if (x >= cols) { x = cols - 1; wrapPending = true }
    }

    private fun escape(cp: Int) {
        state = State.GROUND
        when (cp.toChar()) {
            '[' -> { params.setLength(0); csiPrivate = 0.toChar(); csiInter = 0.toChar(); state = State.CSI }
            ']' -> { osc.setLength(0); state = State.OSC }
            'P', '_', '^', 'X' -> state = State.STRING
            '(', ')', '*', '+', '#', '%' -> { escInter = cp.toChar(); state = State.ESC_INTER }
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> { index(); wrapPending = false }
            'E' -> { x = 0; index(); wrapPending = false }
            'M' -> { reverseIndex(); wrapPending = false }
            'c' -> reset()
            else -> {} // '=', '>' (keypad modes) and anything unknown
        }
    }

    private fun escCharset(inter: Char, cp: Int) {
        when (inter) {
            '(' -> g0Graphics = cp == '0'.code
            ')' -> g1Graphics = cp == '0'.code
            '#' -> if (cp == '8'.code) screen.forEach { line ->
                for (i in 0 until cols) { line.cp[i] = 'E'.code; line.fg[i] = TermColor.DEFAULT; line.bg[i] = TermColor.DEFAULT; line.at[i] = 0 }
            }
        }
    }

    private fun csi(cp: Int) {
        val c = cp.toChar()
        when {
            cp < 0x20 -> control(cp)
            c in '0'..'9' || c == ';' || c == ':' -> if (params.length < 256) params.append(if (c == ':') ';' else c)
            c in "?>=<" && params.isEmpty() -> csiPrivate = c
            cp in 0x20..0x2F -> csiInter = c
            cp in 0x40..0x7E -> { state = State.GROUND; dispatchCsi(c) }
            else -> state = State.GROUND
        }
    }

    private fun parsedParams(): IntArray =
        if (params.isEmpty()) IntArray(0)
        else params.split(';').map { it.toIntOrNull()?.coerceAtMost(65535) ?: -1 }.toIntArray()

    private fun dispatchCsi(c: Char) {
        val p = parsedParams()
        fun arg(i: Int, default: Int) = p.getOrNull(i)?.takeIf { it > 0 } ?: default
        fun arg0(i: Int) = p.getOrNull(i)?.takeIf { it >= 0 } ?: 0
        if (csiInter != 0.toChar()) {
            // DECSCUSR (cursor style, ESC [ n SP q) and other intermediates: nothing to do.
            return
        }
        when (csiPrivate) {
            '?' -> when (c) {
                'h' -> p.forEach { setPrivateMode(it, true) }
                'l' -> p.forEach { setPrivateMode(it, false) }
            }
            '>' -> if (c == 'c') reply("\u001b[>0;10;1c")
            0.toChar() -> when (c) {
                '@' -> insertChars(arg(0, 1))
                'A' -> moveTo(x, (y - arg(0, 1)).coerceAtLeast(if (y >= top) top else 0))
                'B', 'e' -> moveTo(x, (y + arg(0, 1)).coerceAtMost(if (y <= bottom) bottom else rows - 1))
                'C', 'a' -> moveTo(x + arg(0, 1), y)
                'D' -> moveTo(x - arg(0, 1), y)
                'E' -> moveTo(0, (y + arg(0, 1)).coerceAtMost(bottom))
                'F' -> moveTo(0, (y - arg(0, 1)).coerceAtLeast(top))
                'G', '`' -> moveTo(arg(0, 1) - 1, y)
                'H', 'f' -> {
                    val row = arg(0, 1) - 1 + if (originMode) top else 0
                    moveTo(arg(1, 1) - 1, row.coerceAtMost(if (originMode) bottom else rows - 1))
                }
                'd' -> moveTo(x, arg(0, 1) - 1 + if (originMode) top else 0)
                'J' -> eraseDisplay(arg0(0))
                'K' -> eraseLine(arg0(0))
                'L' -> insertLines(arg(0, 1))
                'M' -> deleteLines(arg(0, 1))
                'P' -> deleteChars(arg(0, 1))
                'X' -> { screen[y].clear(x, x + arg(0, 1), bg); wrapPending = false }
                'S' -> scrollUp(arg(0, 1))
                'T' -> scrollDown(arg(0, 1))
                'b' -> repeat(arg(0, 1).coerceAtMost(cols * rows)) { print(lastChar) }
                'm' -> sgr(p)
                'r' -> {
                    val t = arg(0, 1) - 1
                    val b = arg(1, rows) - 1
                    if (t < b && b < rows) { top = t; bottom = b } else { top = 0; bottom = rows - 1 }
                    moveTo(0, if (originMode) top else 0)
                }
                's' -> saveCursor()
                'u' -> restoreCursor()
                'h' -> if (p.contains(4)) insertMode = true
                'l' -> if (p.contains(4)) insertMode = false
                'n' -> when (arg0(0)) {
                    5 -> reply("\u001b[0n")
                    6 -> reply("\u001b[${y + 1 - if (originMode) top else 0};${x + 1}R")
                }
                'c' -> if (arg0(0) == 0) reply("\u001b[?62;22c")
                'g', 't' -> {}
            }
        }
    }

    private fun reply(text: String) = reply(text.toByteArray())

    private fun setPrivateMode(mode: Int, on: Boolean) {
        when (mode) {
            1 -> applicationCursorKeys = on
            6 -> { originMode = on; moveTo(0, if (on) top else 0) }
            7 -> autowrap = on
            25 -> cursorVisible = on
            47, 1047 -> useAlternate(on, clear = mode == 1047)
            1049 -> {
                if (on) { saveCursor(); useAlternate(true, clear = true) } else { useAlternate(false, clear = false); restoreCursor() }
            }
            2004 -> bracketedPaste = on
        }
    }

    private fun useAlternate(on: Boolean, clear: Boolean) {
        if (on == alternate) return
        screen = if (on) alt else main
        if (on && clear) alt.forEach { it.clear(0, cols, TermColor.DEFAULT); it.wrapped = false }
        top = 0; bottom = rows - 1
        wrapPending = false
    }

    private fun sgr(p: IntArray) {
        if (p.isEmpty()) { fg = TermColor.DEFAULT; bg = TermColor.DEFAULT; attr = 0; return }
        var i = 0
        while (i < p.size) {
            when (val n = p[i].coerceAtLeast(0)) {
                0 -> { fg = TermColor.DEFAULT; bg = TermColor.DEFAULT; attr = 0 }
                1 -> attr = attr or TermAttr.BOLD
                2 -> attr = attr or TermAttr.DIM
                3 -> attr = attr or TermAttr.ITALIC
                4 -> attr = attr or TermAttr.UNDERLINE
                7 -> attr = attr or TermAttr.INVERSE
                8 -> attr = attr or TermAttr.HIDDEN
                9 -> attr = attr or TermAttr.STRIKE
                21 -> attr = attr or TermAttr.UNDERLINE
                22 -> attr = attr and (TermAttr.BOLD or TermAttr.DIM).inv()
                23 -> attr = attr and TermAttr.ITALIC.inv()
                24 -> attr = attr and TermAttr.UNDERLINE.inv()
                27 -> attr = attr and TermAttr.INVERSE.inv()
                28 -> attr = attr and TermAttr.HIDDEN.inv()
                29 -> attr = attr and TermAttr.STRIKE.inv()
                in 30..37 -> fg = n - 30
                39 -> fg = TermColor.DEFAULT
                in 40..47 -> bg = n - 40
                49 -> bg = TermColor.DEFAULT
                in 90..97 -> fg = n - 90 + 8
                in 100..107 -> bg = n - 100 + 8
                38, 48 -> {
                    val mode = p.getOrNull(i + 1)
                    var color: Int? = null
                    if (mode == 5 && i + 2 < p.size) {
                        color = p[i + 2].coerceIn(0, 255); i += 2
                    } else if (mode == 2 && i + 4 < p.size) {
                        color = TermColor.rgb(p[i + 2], p[i + 3], p[i + 4]); i += 4
                    } else i = p.size
                    if (color != null) { if (n == 38) fg = color else bg = color }
                }
            }
            i++
        }
    }

    private fun moveTo(col: Int, row: Int) {
        x = col.coerceIn(0, cols - 1)
        y = row.coerceIn(0, rows - 1)
        wrapPending = false
    }

    private fun index() {
        if (y == bottom) scrollUp(1) else if (y < rows - 1) y++
    }

    private fun reverseIndex() {
        if (y == top) scrollDown(1) else if (y > 0) y--
    }

    private fun blank() = TermLine(cols).also { it.clear(0, cols, bg) }

    private fun scrollUp(n: Int) {
        repeat(n.coerceAtMost(bottom - top + 1)) {
            val gone = screen.removeAt(top)
            if (top == 0 && !alternate && scrollbackLimit > 0) {
                history.addLast(gone)
                while (history.size > scrollbackLimit) history.removeFirst()
            }
            screen.add(bottom, blank())
        }
    }

    private fun scrollDown(n: Int) {
        repeat(n.coerceAtMost(bottom - top + 1)) {
            screen.removeAt(bottom)
            screen.add(top, blank())
        }
    }

    private fun insertLines(n: Int) {
        if (y !in top..bottom) return
        repeat(n.coerceAtMost(bottom - y + 1)) { screen.removeAt(bottom); screen.add(y, blank()) }
        x = 0; wrapPending = false
    }

    private fun deleteLines(n: Int) {
        if (y !in top..bottom) return
        repeat(n.coerceAtMost(bottom - y + 1)) { screen.removeAt(y); screen.add(bottom, blank()) }
        x = 0; wrapPending = false
    }

    private fun insertChars(n: Int) {
        val line = screen[y]
        val count = n.coerceAtMost(cols - x)
        for (i in cols - 1 downTo x + count) line.copyCell(i - count, i)
        line.clear(x, x + count, bg)
        wrapPending = false
    }

    private fun deleteChars(n: Int) {
        val line = screen[y]
        val count = n.coerceAtMost(cols - x)
        for (i in x until cols - count) line.copyCell(i + count, i)
        line.clear(cols - count, cols, bg)
        wrapPending = false
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { screen[y].clear(x, cols, bg); for (r in y + 1 until rows) screen[r].clear(0, cols, bg) }
            1 -> { for (r in 0 until y) screen[r].clear(0, cols, bg); screen[y].clear(0, x + 1, bg) }
            2 -> screen.forEach { it.clear(0, cols, bg); it.wrapped = false }
            3 -> { history.clear(); screen.forEach { it.clear(0, cols, bg); it.wrapped = false } }
        }
        wrapPending = false
    }

    private fun eraseLine(mode: Int) {
        when (mode) {
            0 -> screen[y].clear(x, cols, bg)
            1 -> screen[y].clear(0, x + 1, bg)
            2 -> screen[y].clear(0, cols, bg)
        }
        wrapPending = false
    }

    private fun saveCursor() {
        saved = SavedCursor(x, y, fg, bg, attr, originMode)
    }

    private fun restoreCursor() {
        x = saved.x.coerceIn(0, cols - 1); y = saved.y.coerceIn(0, rows - 1)
        fg = saved.fg; bg = saved.bg; attr = saved.attr; originMode = saved.origin
        wrapPending = false
    }

    private fun reset() {
        main = MutableList(rows) { TermLine(cols) }
        alt = MutableList(rows) { TermLine(cols) }
        screen = main
        history.clear()
        x = 0; y = 0; top = 0; bottom = rows - 1
        fg = TermColor.DEFAULT; bg = TermColor.DEFAULT; attr = 0
        applicationCursorKeys = false; bracketedPaste = false; cursorVisible = true
        autowrap = true; originMode = false; insertMode = false
        g0Graphics = false; g1Graphics = false; shiftOut = false; wrapPending = false
    }

    private fun endOsc() {
        val text = osc.toString()
        val split = text.indexOf(';')
        if (split > 0) {
            when (text.substring(0, split)) {
                "0", "2" -> title = text.substring(split + 1).take(200)
            }
        }
    }

    /** Changes the screen size. Lines pushed off the top go into the scrollback. */
    fun resize(newCols: Int, newRows: Int) = synchronized(lock) {
        val c = newCols.coerceIn(2, 1000)
        val r = newRows.coerceIn(2, 500)
        if (c == cols && r == rows) return@synchronized
        for (s in listOf(main, alt)) {
            s.forEach { it.resize(c) }
        }
        history.forEach { it.resize(c) }
        // Fewer rows: keep the cursor's line on screen by moving the top lines into the scrollback.
        val mainCursor = if (alternate) saved.y else y
        var mainY = mainCursor
        while (main.size > r) {
            if (main.size - 1 > mainY && main.last().text().isEmpty()) {
                main.removeAt(main.size - 1)
            } else {
                history.addLast(main.removeAt(0))
                mainY--
            }
        }
        var altY = if (alternate) y else 0
        while (alt.size > r) {
            if (alt.size - 1 > altY) alt.removeAt(alt.size - 1) else { alt.removeAt(0); altY-- }
        }
        if (alternate) y = altY else y = mainY
        // More rows: bring lines back from the scrollback first.
        while (main.size < r) {
            if (!alternate && history.isNotEmpty()) { main.add(0, history.removeLast()); y++ } else main.add(TermLine(c))
        }
        if (alternate) saved = saved.copy(y = mainY)
        while (alt.size < r) alt.add(TermLine(c))
        while (history.size > scrollbackLimit) history.removeFirst()
        cols = c; rows = r
        top = 0; bottom = r - 1
        x = x.coerceIn(0, c - 1); y = y.coerceIn(0, r - 1)
        saved = saved.copy(x = saved.x.coerceIn(0, c - 1), y = saved.y.coerceIn(0, r - 1))
        wrapPending = false
    }

    /** The screen, [scrolledBack] lines up into the history (0 = the live screen). */
    fun snapshot(scrolledBack: Int = 0): TermSnapshot = synchronized(lock) {
        val back = if (alternate) 0 else scrolledBack.coerceIn(0, history.size)
        val lines = ArrayList<TermLine>(rows)
        for (i in 0 until rows) {
            val index = i - back
            lines += if (index < 0) history.elementAt(history.size + index).copy() else screen[index].copy()
        }
        val cursorRow = y + back
        val showCursor = cursorVisible && cursorRow < rows
        TermSnapshot(lines, cols, if (showCursor) x else -1, if (showCursor) cursorRow else -1, history.size, alternate)
    }

    val scrollbackSize: Int get() = synchronized(lock) { history.size }

    /** All text: the scrollback, then the screen. */
    fun text(includeHistory: Boolean = true): String = synchronized(lock) {
        val all = (if (includeHistory && !alternate) history.toList() else emptyList()) + screen
        val out = StringBuilder()
        all.forEachIndexed { i, line ->
            out.append(line.text())
            if (!line.wrapped && i < all.lastIndex) out.append('\n')
        }
        out.toString().trimEnd()
    }

    companion object {
        /** DEC special graphics (line drawing), used by dialog boxes and some prompts. */
        private const val GRAPHICS = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        private fun decGraphics(cp: Int): Int =
            if (cp in 0x60..0x7E) GRAPHICS[cp - 0x60].code else cp

        /** Cells a character takes: 0 for combining marks, 2 for wide East Asian characters and emoji. */
        fun charWidth(cp: Int): Int {
            if (cp < 0x300) return 1
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
                cp == 0x200B || cp == 0x200D || cp in 0xFE00..0xFE0F
            ) return 0
            return if (
                cp in 0x1100..0x115F || cp in 0x2E80..0x303E || cp in 0x3041..0x33FF ||
                cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xA000..0xA4CF ||
                cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE4F ||
                cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1F64F ||
                cp in 0x1F900..0x1F9FF || cp in 0x1F680..0x1F6FF || cp in 0x20000..0x3FFFD
            ) 2 else 1
        }
    }
}
