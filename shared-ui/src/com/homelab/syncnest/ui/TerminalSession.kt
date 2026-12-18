package com.homelab.syncnest.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homelab.tgsync.core.RemoteShell
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.core.TerminalEmulator
import com.homelab.tgsync.core.describeError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException

sealed interface TermStatus {
    data object Idle : TermStatus
    data object Connecting : TermStatus
    data object Connected : TermStatus
    data class Ended(val reason: String) : TermStatus
}

/**
 * One terminal: an SSH shell on the server, drawn by a [TerminalEmulator] on this device.
 *
 * Nothing runs while nobody types and the server sends nothing: one thread waits on the network
 * and the screen is only redrawn when bytes arrive. The server runs just the shell itself (and
 * the SSH connection), and only from [start] until [close] or the shell's own exit.
 */
class TerminalSession(
    private val scope: CoroutineScope,
    private val connect: () -> SftpRemote,
    /** Typed into the shell once it starts, without pressing Enter. */
    private val initialInput: String? = null
) : Closeable {
    val emulator = TerminalEmulator(80, 24, reply = { send(it) })

    var status by mutableStateOf<TermStatus>(TermStatus.Idle)
        private set
    var title by mutableStateOf("")
        private set

    private val _changes = MutableStateFlow(0L)
    /** Changes whenever the screen does. */
    val changes: StateFlow<Long> = _changes

    @Volatile private var remote: SftpRemote? = null
    @Volatile private var shell: RemoteShell? = null
    @Volatile private var closed = false
    private var generation = 0
    private val outgoing = Channel<ByteArray>(Channel.UNLIMITED)
    private var size = 80 to 24

    init {
        // Writes go out in order on one coroutine, off the UI thread.
        scope.launch(Dispatchers.IO) {
            for (bytes in outgoing) {
                try { shell?.write(bytes) } catch (_: Exception) {}
            }
        }
    }

    /** Connects, if not connected already. Call once the screen size is known. */
    fun start() {
        if (closed || status == TermStatus.Connecting || status == TermStatus.Connected) return
        status = TermStatus.Connecting
        val gen = ++generation
        val (cols, rows) = size
        emulator.resize(cols, rows)
        Thread({ run(gen, cols, rows) }, "SyncNest terminal").apply { isDaemon = true }.start()
    }

    private fun run(gen: Int, cols: Int, rows: Int) {
        var reason = "Session ended."
        var r: SftpRemote? = null
        var s: RemoteShell? = null
        try {
            r = connect()
            if (gen == generation) remote = r
            s = r.openShell(cols, rows)
            if (gen == generation) shell = s
            if (closed || gen != generation) { s.close(); r.close(); return }
            val (c2, r2) = size
            if (c2 != cols || r2 != rows) s.resize(c2, r2)
            ui { status = TermStatus.Connected }
            initialInput?.takeIf { gen == 1 }?.let { send(it.toByteArray()) }
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = try { s.input.read(buffer) } catch (_: IOException) { -1 }
                if (n < 0) break
                if (n == 0) continue
                emulator.feed(buffer, n)
                _changes.value = _changes.value + 1
                val t = emulator.title
                if (t != title) ui { title = t }
            }
            val code = s.exitStatus
            reason = if (code >= 0) "The shell exited (status $code)." else "The connection was closed."
        } catch (e: Exception) {
            reason = describeError(e)
        } finally {
            runCatching { s?.close() }
            runCatching { r?.close() }
            if (shell === s) shell = null
            if (remote === r) remote = null
            if (gen == generation && !closed) ui { status = TermStatus.Ended(reason) }
            _changes.value = _changes.value + 1
        }
    }

    private fun ui(block: () -> Unit) {
        scope.launch { block() }
    }

    fun send(bytes: ByteArray) {
        if (shell != null) outgoing.trySend(bytes)
    }

    fun send(text: String) = send(text.toByteArray())

    /** Pastes text, marked as a paste when the program asked for that (so it is not run line by line). */
    fun paste(text: String) {
        val clean = text.replace("\r\n", "\r").replace('\n', '\r')
        send(if (emulator.bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean)
    }

    fun resize(cols: Int, rows: Int) {
        if (cols < 2 || rows < 2 || (cols to rows) == size) return
        size = cols to rows
        emulator.resize(cols, rows)
        _changes.value = _changes.value + 1
        val s = shell ?: return
        scope.launch(Dispatchers.IO) { s.resize(cols, rows) }
    }

    fun reconnect() {
        if (closed) return
        val s = shell
        val r = remote
        generation++
        status = TermStatus.Idle
        scope.launch(Dispatchers.IO) { runCatching { s?.close() }; runCatching { r?.close() } }
        start()
    }

    val isLive: Boolean get() = status == TermStatus.Connected || status == TermStatus.Connecting

    override fun close() {
        if (closed) return
        closed = true
        generation++
        outgoing.close()
        val s = shell
        val r = remote
        shell = null
        remote = null
        Thread({ runCatching { s?.close() }; runCatching { r?.close() } }, "SyncNest terminal close").apply { isDaemon = true }.start()
        status = TermStatus.Ended("Closed.")
    }
}
