package com.homelab.tgsync.core

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

data class ServerConfig(
    val host: String,
    val port: Int,
    val username: String,
    val remoteDir: String,
    val password: String? = null,
    val privateKey: String? = null,
    val passphrase: String? = null,
    /** "SHA256:..." of the server key the user accepted. Null means nothing is trusted yet. */
    val trustedFingerprint: String? = null
) {
    val destinationKey: String get() = "$username@$host:$port:${remoteDir.trimEnd('/')}"
    fun path(name: String): String = "${remoteDir.trimEnd('/')}/$name"
}

class UntrustedHostException(val fingerprint: String, val changed: Boolean) : Exception(
    if (changed) "The server's identity key has CHANGED (now $fingerprint). Not connecting. If you reinstalled the server, open Settings, tap Test connection and trust the new key."
    else "Server identity not yet trusted. Open Settings and tap Test connection."
)

private fun fingerprintOf(key: ByteArray): String =
    "SHA256:" + Base64.getEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

private class PinnedKey(private val trusted: String?) : HostKeyRepository {
    var seen: String? = null

    override fun check(host: String, key: ByteArray): Int {
        val fp = fingerprintOf(key)
        seen = fp
        return when (trusted) {
            null -> HostKeyRepository.NOT_INCLUDED
            fp -> HostKeyRepository.OK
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

/** Thin wrapper over one SFTP session. All paths are literal (no wildcard expansion). */
class SftpRemote private constructor(
    private val session: Session,
    private val sftp: ChannelSftp
) : Closeable {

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

    fun delete(path: String) {
        if (size(path) != null) sftp.rm(literal(path))
    }

    /** Best effort: make the file readable by the Jellyfin service user. */
    fun makeReadable(path: String) {
        runCatching { sftp.chmod(420 /* 0644 */, literal(path)) }
    }

    /** Free bytes available to this user, or null if the server cannot say. */
    fun freeBytes(dir: String): Long? = runCatching {
        val v = sftp.statVFS(literal(dir))
        v.availForNonRoot * v.fragmentSize / 1024 * 1024
    }.getOrNull()

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session.disconnect() }
    }

    companion object {
        fun connect(config: ServerConfig, timeoutMs: Int = 15_000): SftpRemote {
            val jsch = JSch()
            val pinned = PinnedKey(config.trustedFingerprint)
            jsch.hostKeyRepository = pinned
            config.privateKey?.takeIf { it.isNotBlank() }?.let {
                jsch.addIdentity(
                    "key",
                    (it.replace("\r\n", "\n").trim() + "\n").toByteArray(),
                    null,
                    config.passphrase?.takeIf { p -> p.isNotEmpty() }?.toByteArray()
                )
            }
            val session = jsch.getSession(config.username, config.host, config.port)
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
                return SftpRemote(session, channel)
            } catch (e: JSchException) {
                session.disconnect()
                val seen = pinned.seen
                if (seen != null && seen != config.trustedFingerprint) {
                    throw UntrustedHostException(seen, changed = config.trustedFingerprint != null)
                }
                throw e
            }
        }

        /** Connects and checks that the destination exists and is writable. Returns a summary. */
        fun test(config: ServerConfig): String = connect(config).use { remote ->
            check(remote.isDirectory(config.remoteDir)) {
                "Connected, but the folder ${config.remoteDir} does not exist on the server."
            }
            val probe = config.path(".tgsync-probe-${System.nanoTime()}")
            try {
                remote.write(probe, ByteArrayInputStream(byteArrayOf(1)), append = false)
            } finally {
                runCatching { remote.delete(probe) }
            }
            val free = remote.freeBytes(config.remoteDir)
            "Connected. ${config.remoteDir} is writable" +
                (free?.let { ", %.1f GB free.".format(it / 1e9) } ?: ".")
        }
    }
}

/** Turns low-level errors into something a person can act on. */
fun describeError(e: Throwable): String {
    val text = generateSequence(e) { it.cause }.joinToString(" ") { "${it.javaClass.simpleName} ${it.message}" }
    return when {
        e is UntrustedHostException -> e.message!!
        e is SftpException && e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED ->
            "Permission denied on the server. Check that your user can write to the destination folder."
        "Auth fail" in text || "Auth cancel" in text -> "Login failed. Check the username and password or key."
        "invalid privatekey" in text -> "The private key could not be read. Check the key and its passphrase."
        "UnknownHost" in text -> "Server address not found. Check the host setting."
        "refused" in text -> "Connection refused. Is SSH running on that port?"
        "timeout" in text.lowercase() || "NoRouteToHost" in text || "unreachable" in text ->
            "Server unreachable. Check that the tablet is on your home network and the server is on."
        "session is down" in text || "inputstream is closed" in text || "Broken pipe" in text || "reset" in text ->
            "The connection to the server was lost."
        else -> e.message ?: e.javaClass.simpleName
    }
}
