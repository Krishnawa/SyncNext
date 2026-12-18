package com.homelab.tgsync.core

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/** One way of reaching the server. */
data class Endpoint(val label: String, val host: String)

data class ServerConfig(
    /** Tried in order; the first that answers with a trusted identity is used. */
    val endpoints: List<Endpoint>,
    val port: Int,
    val username: String,
    val password: String? = null,
    val privateKey: String? = null,
    val passphrase: String? = null,
    /** "SHA256:..." of server keys the user accepted. Empty means nothing is trusted yet. */
    val trustedFingerprints: Set<String> = emptySet()
)

class UntrustedHostException(val fingerprint: String, val changed: Boolean, val host: String) : Exception(
    if (changed) "The identity key of $host does not match your server (got $fingerprint). Not connecting. If you reinstalled the server, run Test connection and trust the new key."
    else "Server identity not yet trusted. Open Settings and tap Test connection."
)

fun sha256Hex(digest: MessageDigest): String = digest.digest().joinToString("") { "%02x".format(it) }

private fun fingerprintOf(key: ByteArray): String =
    "SHA256:" + Base64.getEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

private class PinnedKeys(private val trusted: Set<String>) : HostKeyRepository {
    var seen: String? = null

    override fun check(host: String, key: ByteArray): Int {
        val fp = fingerprintOf(key)
        seen = fp
        return when {
            fp in trusted -> HostKeyRepository.OK
            trusted.isEmpty() -> HostKeyRepository.NOT_INCLUDED
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "pinned"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

data class Volume(val totalBytes: Long, val usedBytes: Long, val freeBytes: Long)
data class FolderStats(val files: Long, val bytes: Long)
data class ScriptResult(val exitStatus: Int, val output: String)

/** One entry in a server folder, as shown by the file manager. */
data class RemoteEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val isLink: Boolean,
    val size: Long,
    val modified: Long,
    val permissions: String
)

/** Something is already at [path]; nothing was replaced. */
class FileExistsException(val path: String) : IOException("$path already exists. Nothing was replaced.")

/** Thin wrapper over one SSH session. All paths are literal (no wildcard expansion). */
class SftpRemote private constructor(
    private val session: Session,
    private var sftp: ChannelSftp,
    val endpoint: Endpoint
) : Closeable {
    internal var shellWorks = true

    /** JSch treats paths as glob patterns, so wildcard characters in filenames must be escaped. */
    private fun literal(path: String) =
        path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")

    /** Size of the file, or null if nothing exists at [path]. */
    fun size(path: String): Long? = try {
        sftp.lstat(literal(path)).size
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
    }

    fun isDirectory(path: String): Boolean = try {
        sftp.stat(literal(path)).isDir
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    /** Creates [path] and any missing parents. */
    fun makeDirectories(path: String) {
        val clean = path.trimEnd('/')
        if (clean.isEmpty() || isDirectory(clean)) return
        makeDirectories(clean.substringBeforeLast('/'))
        try {
            sftp.mkdir(literal(clean))
            runCatching { sftp.chmod(493 /* 0755 */, literal(clean)) }
        } catch (e: SftpException) {
            if (!isDirectory(clean)) throw e
        }
    }

    fun read(path: String, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        sftp.get(literal(path), null, offset).use { input ->
            var n = 0
            while (n < length) {
                val r = input.read(out, n, length - n)
                if (r < 0) return out.copyOf(n)
                n += r
            }
        }
        return out
    }

    /** Streams [input] to [path], appending to what is there when [append] is true. */
    fun write(path: String, input: InputStream, append: Boolean) {
        sftp.put(input, literal(path), if (append) ChannelSftp.APPEND else ChannelSftp.OVERWRITE)
    }

    /**
     * SHA-256 of a server file. Uses `sha256sum` over SSH; accounts limited to SFTP fall back to
     * reading the file back, which costs as much traffic as the file. Returns null if [stopped].
     */
    fun sha256(path: String, stopped: () -> Boolean = { false }): String? {
        if (shellWorks) {
            val output = runCatching { execute("sha256sum -- " + quote(path), stopped) }.getOrNull()
            if (stopped()) return null
            val hash = output?.removePrefix("\\")?.substringBefore(' ')
            if (hash != null && hash.length == 64 && hash.all { it in "0123456789abcdef" }) return hash
            shellWorks = false
        }
        val digest = MessageDigest.getInstance("SHA-256")
        sftp.get(literal(path)).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (stopped()) return null
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return sha256Hex(digest)
    }

    /**
     * Feeds [script] to `python3 -`. The command line is a constant: nothing the user typed, and no
     * file name, is ever part of it. Output is capped and the whole run has a deadline.
     */
    fun runPython(script: ByteArray, timeoutMs: Long = 20_000): ScriptResult {
        val channel = session.openChannel("exec") as ChannelExec
        try {
            channel.setCommand(PYTHON)
            channel.inputStream = ByteArrayInputStream(script)
            val out = channel.inputStream
            channel.connect(10_000)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                while (out.available() > 0) {
                    val n = out.read(buffer)
                    if (n < 0) break
                    result.write(buffer, 0, n)
                    if (result.size() > MAX_OUTPUT) throw IOException("The server sent too much data.")
                }
                if (channel.isClosed && out.available() == 0) break
                if (!session.isConnected) throw IOException("session is down")
                if (System.nanoTime() > deadline) throw IOException("The server took too long to answer (timeout).")
                Thread.sleep(20)
            }
            return ScriptResult(channel.exitStatus, result.toString("UTF-8"))
        } finally {
            channel.disconnect()
        }
    }

    private fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"

    private fun execute(command: String, stopped: () -> Boolean): String? {
        val channel = session.openChannel("exec") as ChannelExec
        return try {
            channel.setCommand(command)
            channel.inputStream = ByteArrayInputStream(ByteArray(0))
            val out = channel.inputStream
            channel.connect(15_000)
            val result = StringBuilder()
            val buffer = ByteArray(1024)
            while (true) {
                while (out.available() > 0) {
                    val n = out.read(buffer)
                    if (n < 0) break
                    if (result.length < 4096) result.append(String(buffer, 0, n))
                }
                if (channel.isClosed && out.available() == 0) break
                if (stopped()) return null
                if (!session.isConnected) return null
                Thread.sleep(20)
            }
            if (channel.exitStatus == 0) result.toString() else null
        } finally {
            channel.disconnect()
        }
    }

    /**
     * Gives the finished upload [from] its real name [to], without ever replacing a file.
     * Returns false if [to] already exists.
     *
     * JSch's rename() uses posix-rename on OpenSSH, which silently overwrites. A hard link fails
     * instead, so that is used first. Filesystems without hard links (exFAT, SMB...) fall back to
     * check-then-rename.
     */
    fun publish(from: String, to: String): Boolean {
        try {
            sftp.hardlink(literal(from), literal(to))
        } catch (e: SftpException) {
            if (size(to) != null) return false
            sftp.rename(literal(from), literal(to))
            return true
        }
        runCatching { delete(from) }
        return true
    }

    /** Only ever used on our own ".part" and probe files. */
    fun delete(path: String) {
        if (size(path) != null) sftp.rm(literal(path))
    }

    /** Best effort: make the file readable by the Jellyfin service user. */
    fun makeReadable(path: String) {
        runCatching { sftp.chmod(420 /* 0644 */, literal(path)) }
    }

    /** Best effort: keep the original modification time. */
    fun setModified(path: String, millis: Long) {
        if (millis > 0) runCatching { sftp.setMtime(literal(path), (millis / 1000).toInt()) }
    }

    /** Space on the filesystem holding [dir], or null if the server cannot say. */
    fun volume(dir: String): Volume? = runCatching {
        val v = sftp.statVFS(literal(dir))
        Volume(
            v.blocks * v.fragmentSize,
            (v.blocks - v.freeBlocks) * v.fragmentSize,
            v.availBlocks * v.fragmentSize
        )
    }.getOrNull()

    /** Total size of the files below [dir], or null if it does not exist. Links are not followed. */
    fun folderStats(dir: String, stopped: () -> Boolean = { false }): FolderStats? {
        if (!isDirectory(dir)) return null
        var files = 0L
        var bytes = 0L
        val waiting = ArrayDeque(listOf(dir.trimEnd('/').ifEmpty { "/" }))
        while (waiting.isNotEmpty() && !stopped()) {
            val current = waiting.removeFirst()
            val entries = try {
                sftp.ls(literal(current))
            } catch (e: SftpException) {
                if (e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED) continue else throw e
            }
            for (item in entries) {
                val entry = item as ChannelSftp.LsEntry
                if (entry.filename == "." || entry.filename == "..") continue
                if (entry.attrs.isDir) waiting.add("$current/${entry.filename}")
                else if (entry.attrs.isReg && !entry.filename.startsWith(".")) {
                    files++
                    bytes += entry.attrs.size
                }
            }
        }
        return FolderStats(files, bytes)
    }

    // ---- File manager primitives. Every one refuses to replace an existing entry. ----

    /** Entries of [dir], without "." and "..". Symbolic links are reported, not followed. */
    fun list(dir: String): List<RemoteEntry> {
        val base = dir.trimEnd('/').ifEmpty { "/" }
        return sftp.ls(literal(base)).mapNotNull { item ->
            val entry = item as ChannelSftp.LsEntry
            if (entry.filename == "." || entry.filename == "..") return@mapNotNull null
            val path = if (base == "/") "/${entry.filename}" else "$base/${entry.filename}"
            val attrs = entry.attrs
            val linkIsDir = attrs.isLink && runCatching { sftp.stat(literal(path)).isDir }.getOrDefault(false)
            RemoteEntry(
                entry.filename, path, attrs.isDir || linkIsDir, attrs.isLink, attrs.size,
                attrs.mTime * 1000L, attrs.permissionsString
            )
        }
    }

    /** Details of one entry, or null if nothing is there. Links are not followed. */
    fun entry(path: String): RemoteEntry? = try {
        val attrs = sftp.lstat(literal(path))
        val clean = path.trimEnd('/').ifEmpty { "/" }
        RemoteEntry(
            clean.substringAfterLast('/').ifEmpty { "/" }, clean, attrs.isDir, attrs.isLink, attrs.size,
            attrs.mTime * 1000L, attrs.permissionsString
        )
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
    }

    fun exists(path: String): Boolean = entry(path) != null

    /** The user's home folder on the server. */
    fun home(): String = runCatching { sftp.home }.getOrNull()?.takeIf { it.startsWith("/") } ?: "/"

    fun makeDirectory(path: String) {
        if (exists(path)) throw FileExistsException(path)
        sftp.mkdir(literal(path))
    }

    /**
     * Moves or renames [from] to [to] on the same server, never replacing anything at [to].
     * Files use a hard link first (which fails instead of replacing); folders are checked first,
     * because a rename onto an empty folder would silently replace it.
     */
    fun moveNoReplace(from: String, to: String) {
        if (exists(to)) throw FileExistsException(to)
        val source = entry(from) ?: throw SftpException(ChannelSftp.SSH_FX_NO_SUCH_FILE, "$from no longer exists")
        if (!source.isDirectory && !source.isLink) {
            val linked = runCatching { sftp.hardlink(literal(from), literal(to)) }.isSuccess
            if (linked) {
                sftp.rm(literal(from))
                return
            }
        }
        try {
            sftp.rename(literal(from), literal(to))
        } catch (e: SftpException) {
            // Different filesystems: let the server's own mv do it (it copies, then removes).
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE || e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED) throw e
            val result = command(listOf("mv", "-n", "-T", "--", from, to))
            if (result == null || result.exitStatus != 0 || exists(from)) {
                throw IOException(result?.output?.trim()?.ifEmpty { null } ?: "The server could not move $from.")
            }
        }
    }

    /** False once the network dropped or the server closed the login. */
    val isAlive: Boolean get() = session.isConnected && sftp.isConnected && !sftp.isClosed

    /**
     * Opens a fresh SFTP channel on the same login. Needed after a transfer was aborted midway,
     * because the old channel may still have answers in flight and misread the next ones.
     */
    fun resetChannel() {
        runCatching { sftp.disconnect() }
        val channel = session.openChannel("sftp") as ChannelSftp
        channel.connect(15_000)
        channel.bulkRequests = 64
        sftp = channel
    }

    /** Opens [path] for reading from [offset]. The caller closes the stream. */
    fun openRead(path: String, offset: Long = 0): InputStream = sftp.get(literal(path), null, offset)

    /**
     * Like [openRead] but on a separate SFTP channel, so the data can be written back to the same
     * server while it is read (one channel cannot read and write at the same time).
     */
    fun openReadSeparately(path: String): InputStream {
        val channel = session.openChannel("sftp") as ChannelSftp
        channel.connect(15_000)
        val input = try {
            channel.get(literal(path))
        } catch (e: Exception) {
            channel.disconnect()
            throw e
        }
        return object : java.io.FilterInputStream(input) {
            override fun close() {
                runCatching { super.close() }
                channel.disconnect()
            }
        }
    }

    /** Removes one file or link (never follows the link), or one empty folder. */
    fun removeOne(path: String, isDirectory: Boolean) {
        if (isDirectory) sftp.rmdir(literal(path)) else sftp.rm(literal(path))
    }

    /** Sets permission bits, for files copied without a shell. Best effort. */
    fun chmod(path: String, mode: Int) {
        runCatching { sftp.chmod(mode, literal(path)) }
    }

    /**
     * Runs a program with arguments; every argument is quoted, so file names are never
     * interpreted by the shell. Returns null when the account has no shell (SFTP only).
     */
    fun command(args: List<String>, timeoutMs: Long = 10 * 60_000): ScriptResult? {
        if (!shellWorks) return null
        val channel = session.openChannel("exec") as ChannelExec
        try {
            channel.setCommand(args.joinToString(" ") { quote(it) } + " 2>&1")
            channel.inputStream = ByteArrayInputStream(ByteArray(0))
            val out = channel.inputStream
            channel.connect(15_000)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                while (out.available() > 0) {
                    val n = out.read(buffer)
                    if (n < 0) break
                    if (result.size() < 16_384) result.write(buffer, 0, n)
                }
                if (channel.isClosed && out.available() == 0) break
                if (!session.isConnected) throw IOException("session is down")
                if (System.nanoTime() > deadline) throw IOException("The server took too long to answer (timeout).")
                Thread.sleep(20)
            }
            val text = result.toString("UTF-8")
            // 126/127: no such program or the account cannot run commands.
            if (channel.exitStatus == 127 || channel.exitStatus == 126 || "This service allows sftp connections only" in text) {
                shellWorks = false
                return null
            }
            return ScriptResult(channel.exitStatus, text)
        } catch (e: JSchException) {
            shellWorks = false
            return null
        } finally {
            channel.disconnect()
        }
    }

    /**
     * Opens an interactive login shell on a pseudo-terminal of [cols] x [rows] characters, for the
     * app's terminal. It lives on this SSH connection: closing this [SftpRemote] ends it too.
     */
    fun openShell(cols: Int, rows: Int): RemoteShell {
        val channel = session.openChannel("shell") as ChannelShell
        channel.setPtyType("xterm-256color", cols, rows, 0, 0)
        channel.setEnv("COLORTERM", "truecolor")
        val input = channel.inputStream
        val output = channel.outputStream
        channel.connect(15_000)
        return RemoteShell(channel, input, output)
    }

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session.disconnect() }
    }

    companion object {
        private const val PYTHON = "python3 -"
        private const val MAX_OUTPUT = 512 * 1024

        /** Tries each address in turn. A wrong password stops at once; it would be wrong everywhere. */
        fun connect(config: ServerConfig, timeoutMs: Int = 15_000): SftpRemote {
            val endpoints = config.endpoints.filter { it.host.isNotBlank() }.distinctBy { it.host }
            require(endpoints.isNotEmpty()) { "No server address is configured." }
            var untrusted: UntrustedHostException? = null
            var failure: Exception? = null
            for ((index, endpoint) in endpoints.withIndex()) {
                try {
                    // Give up sooner when there is another address to try.
                    val timeout = if (index < endpoints.lastIndex) minOf(timeoutMs, 6_000) else timeoutMs
                    return connectTo(config, endpoint, timeout)
                } catch (e: UntrustedHostException) {
                    // Another machine may own this address on the current network. No password was sent.
                    if (untrusted == null) untrusted = e
                } catch (e: JSchException) {
                    if (isLoginProblem(e)) throw e
                    failure = e
                }
            }
            throw untrusted ?: failure!!
        }

        private fun connectTo(config: ServerConfig, endpoint: Endpoint, timeoutMs: Int): SftpRemote {
            val jsch = JSch()
            val pinned = PinnedKeys(config.trustedFingerprints)
            jsch.hostKeyRepository = pinned
            config.privateKey?.takeIf { it.isNotBlank() }?.let {
                jsch.addIdentity(
                    "key",
                    (it.replace("\r\n", "\n").trim() + "\n").toByteArray(),
                    null,
                    config.passphrase?.takeIf { p -> p.isNotEmpty() }?.toByteArray()
                )
            }
            val session = jsch.getSession(config.username, endpoint.host.trim(), config.port)
            try {
                config.password?.takeIf { it.isNotEmpty() }?.let { session.setPassword(it.toByteArray()) }
                session.setConfig("StrictHostKeyChecking", "yes")
                session.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive")
                session.serverAliveInterval = 10_000
                session.serverAliveCountMax = 3
                session.connect(timeoutMs)
                session.timeout = 30_000
                val channel = session.openChannel("sftp") as ChannelSftp
                channel.connect(timeoutMs)
                channel.bulkRequests = 64
                return SftpRemote(session, channel, endpoint)
            } catch (e: JSchException) {
                session.disconnect()
                val seen = pinned.seen
                if (seen != null && seen !in config.trustedFingerprints) {
                    throw UntrustedHostException(seen, config.trustedFingerprints.isNotEmpty(), endpoint.host)
                }
                throw e
            }
        }

        /** Connects and checks that each folder can be written to. Returns a readable summary. */
        fun test(config: ServerConfig, folders: List<String>): String = connect(config).use { remote ->
            val lines = mutableListOf("Connected via ${remote.endpoint.label} (${remote.endpoint.host}).")
            for (folder in folders.distinct()) {
                val dir = folder.trimEnd('/')
                lines += try {
                    if (!remote.isDirectory(dir)) {
                        "$folder does not exist yet; it will be created on first sync if permissions allow."
                    } else {
                        val probe = "$dir/.tgsync-probe-${System.nanoTime()}"
                        try {
                            remote.write(probe, ByteArrayInputStream(byteArrayOf(1)), append = false)
                        } finally {
                            runCatching { remote.delete(probe) }
                        }
                        "$folder is writable."
                    }
                } catch (e: SftpException) {
                    "$folder: ${describeError(e)}"
                }
            }
            lines.joinToString("\n")
        }
    }
}

internal fun isLoginProblem(e: JSchException): Boolean = e.message.orEmpty().let {
    "Auth" in it || "privatekey" in it || "USERAUTH" in it
}

/** Turns low-level errors into something a person can act on. */
fun describeError(e: Throwable): String {
    val text = generateSequence(e) { it.cause }.joinToString(" ") { "${it.javaClass.simpleName} ${it.message}" }
    return when {
        e is UntrustedHostException -> e.message!!
        e is FileExistsException -> e.message!!
        e is FileOpException -> e.message!!
        e is SftpException && e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE ->
            "Not found on the server. It may have been moved or deleted; refresh the folder."
        e is SftpException && e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED ->
            "Permission denied on the server. Check that your user can write to the destination folder."
        "Auth fail" in text || "Auth cancel" in text -> "Login failed. Check the username and password or key."
        "invalid privatekey" in text -> "The private key could not be read. Check the key and its passphrase."
        "UnknownHost" in text -> "Server address not found. Check the address settings."
        "refused" in text -> "Connection refused. Is SSH running on that port?"
        "timeout" in text.lowercase() || "NoRouteToHost" in text || "unreachable" in text ->
            "Server unreachable. Away from home, check that Tailscale is connected on this device."
        "session is down" in text || "inputstream is closed" in text || "Broken pipe" in text || "reset" in text ->
            "The connection to the server was lost."
        else -> e.message ?: e.javaClass.simpleName
    }
}

/** An interactive shell on the server. Reading [input] blocks until the server sends something. */
class RemoteShell internal constructor(
    private val channel: ChannelShell,
    val input: InputStream,
    private val output: OutputStream
) : Closeable {
    val isOpen: Boolean get() = channel.isConnected && !channel.isClosed

    /** The shell's exit status once it has ended, or -1. */
    val exitStatus: Int get() = channel.exitStatus

    @Synchronized
    fun write(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    fun resize(cols: Int, rows: Int, widthPx: Int = 0, heightPx: Int = 0) {
        runCatching { channel.setPtySize(cols, rows, widthPx, heightPx) }
    }

    override fun close() {
        runCatching { channel.disconnect() }
    }
}
