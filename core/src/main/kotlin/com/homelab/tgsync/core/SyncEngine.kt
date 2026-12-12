package com.homelab.tgsync.core

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SftpException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

private class Stopped : Exception()
private class PermanentFailure(message: String) : Exception(message)

/**
 * The one engine used by every module. Guarantees:
 *  - source files are only read
 *  - data goes to a hidden ".part" file and is renamed only once complete (and checksum-verified)
 *  - an existing server file is never overwritten
 */
class SyncEngine(
    private val options: SyncOptions,
    private val history: HistoryStore,
    private val control: SyncControl,
    private val connector: () -> SftpRemote,
    private val onProgress: (Progress) -> Unit = {},
    private val onQueue: (List<QueueItem>) -> Unit = {},
    private val minAgeMillis: Long = 60_000,
    private val retryDelaysMillis: List<Long> = listOf(2_000, 8_000, 20_000)
) {
    private var progress = Progress()
    private var remote: SftpRemote? = null
    private var lastEmit = 0L
    private val samples = ArrayDeque<Pair<Long, Long>>() // time, bytes actually transferred
    private var transferred = 0L
    private val queue = mutableListOf<QueueItem>()
    private val hashes = HashMap<String, String>()

    private fun emit(force: Boolean = true, change: Progress.() -> Progress) {
        progress = progress.change()
        val now = System.currentTimeMillis()
        if (force || now - lastEmit >= 400) {
            lastEmit = now
            onProgress(progress)
        }
    }

    private fun mark(index: Int, state: ItemState) {
        queue[index] = queue[index].copy(state = state)
        onQueue(queue.toList())
    }

    private fun checkStop() {
        if (control.reason != null) throw Stopped()
    }

    private fun session(): SftpRemote = remote ?: connector().also {
        remote = it
        emit { copy(via = it.endpoint.label) }
    }

    private fun disconnect() {
        remote?.close()
        remote = null
    }

    fun run(files: List<SourceFile>): SyncResult {
        val matching = files.filter { options.filter.accepts(it.name) }.sortedBy { it.lastModified }
        progress = Progress(Phase.SCANNING, found = matching.size, totalBytes = matching.sumOf { it.size })
        onProgress(progress)
        var error: String? = null
        var retryable = false
        try {
            emit { copy(phase = Phase.CONNECTING) }
            withRetries { session() }
            ensureRoot()
            val pending = plan(matching)
            emit { copy(overallTotal = pending.sumOf { it.size }) }
            queue.addAll(pending.map { QueueItem(it.relativePath, it.size, ItemState.WAITING) })
            onQueue(queue.toList())
            var finishedBytes = 0L
            for ((index, file) in pending.withIndex()) {
                checkStop()
                upload(index, file, finishedBytes)
                finishedBytes += file.size
                emit { copy(overallSent = finishedBytes) }
            }
        } catch (e: Stopped) {
            // Reported through SyncResult.stopped.
        } catch (e: Exception) {
            if (control.reason == null) {
                error = describeError(e)
                retryable = isTransient(e)
            }
        } finally {
            disconnect()
        }
        emit {
            copy(phase = Phase.FINISHED, currentName = "", bytesPerSecond = 0, etaSeconds = null, message = error ?: "")
        }
        return SyncResult(progress, error, retryable, control.reason)
    }

    private fun ensureRoot() {
        try {
            withRetries { session().makeDirectories(options.remoteDir) }
        } catch (e: SftpException) {
            throw PermanentFailure(
                "The folder ${options.remoteDir} does not exist on the server and could not be created. " +
                    describeError(e)
            )
        }
    }

    private fun remember(file: SourceFile, status: Status, message: String) = history.add(
        HistoryRecord(
            options.destination, file.relativePath, file.size, file.lastModified,
            hashes[file.relativePath].orEmpty(), status, message
        )
    )

    private fun targetOf(file: SourceFile): String {
        val relative = file.targetPath()
        if (relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw PermanentFailure("Unsafe destination path: $relative")
        }
        return options.path(relative)
    }

    private fun localHash(file: SourceFile): String = hashes.getOrPut(file.relativePath) {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = try {
            file.open(0)
        } catch (e: Exception) {
            throw PermanentFailure("Cannot read the file on the tablet: ${e.message}")
        }
        input.use {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkStop()
                val n = try {
                    it.read(buffer)
                } catch (e: IOException) {
                    throw PermanentFailure("Cannot read the file on the tablet: ${e.message}")
                }
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        sha256Hex(digest)
    }

    private fun remoteHash(path: String): String =
        session().sha256(path) { control.reason != null } ?: throw Stopped()

    /** Decides which files need uploading. */
    private fun plan(files: List<SourceFile>): List<SourceFile> {
        emit { copy(phase = Phase.CHECKING) }
        val pending = mutableListOf<SourceFile>()
        for (file in files) {
            checkStop()
            try {
                if (needsUpload(file)) pending += file else emit(false) { copy(skipped = skipped + 1) }
            } catch (e: PermanentFailure) {
                // One unreadable file must not stop the others.
                remember(file, Status.FAILED, e.message!!)
                emit { copy(failed = failed + 1, message = "${file.name}: ${e.message}") }
            } catch (e: SftpException) {
                if (isTransient(e)) throw e
                val reason = describeError(e)
                remember(file, Status.FAILED, reason)
                emit { copy(failed = failed + 1, message = "${file.name}: $reason") }
            }
        }
        return pending
    }

    private fun needsUpload(file: SourceFile): Boolean {
        val prior = history.find(options.destination, file.relativePath, file.size)
        if (prior != null && (prior.modified == 0L || prior.modified == file.lastModified)) return false
        // Still being written? Leave it for a later run.
        val now = file.refresh()
        if (now == null || file.size <= 0 || now.first != file.size || now.second != file.lastModified ||
            System.currentTimeMillis() - file.lastModified < minAgeMillis
        ) return false
        // Touched since it was synced, but is the content the same?
        if (prior != null && prior.sha256.isNotEmpty() && localHash(file) == prior.sha256) {
            remember(file, Status.ON_SERVER, "Unchanged content") // so it is not hashed again
            return false
        }

        val target = targetOf(file)
        val existing = withRetries { session().size(target) } ?: return true
        recordExisting(file, target, existing)
        return false
    }

    /** A file is already at the destination. It stays exactly as it is. */
    private fun recordExisting(file: SourceFile, target: String, serverSize: Long) {
        if (serverSize != file.size) {
            remember(file, Status.CONFLICT,
                "A different file with this name is on the server ($serverSize bytes). Not overwritten.")
            return
        }
        if (options.verifyChecksum) {
            emit { copy(phase = Phase.VERIFYING, currentName = file.name) }
            val local = localHash(file)
            val same = withRetries { remoteHash(target) } == local
            emit(false) { copy(phase = Phase.CHECKING, currentName = "") }
            if (!same) {
                remember(file, Status.CONFLICT,
                    "A file with this name and size but different content is on the server. Not overwritten.")
                return
            }
        }
        remember(file, Status.ON_SERVER, "Already on the server")
    }

    private fun upload(index: Int, file: SourceFile, finishedBytes: Long) {
        var temp: String? = null
        samples.clear()
        emit {
            copy(phase = Phase.UPLOADING, currentName = file.name, fileSent = 0, fileSize = file.size,
                bytesPerSecond = 0, etaSeconds = null, message = "")
        }
        mark(index, ItemState.ACTIVE)
        try {
            if (options.skipDuplicateContent &&
                history.hasContent(options.destination, localHash(file))
            ) {
                remember(file, Status.DUPLICATE, "Identical content was already synchronized")
                emit { copy(skipped = skipped + 1) }
                mark(index, ItemState.SKIPPED)
                return
            }
            val target = targetOf(file)
            val part = "${target.substringBeforeLast('/')}/${tempName(file)}"
            temp = part
            val uploaded = withRetries { transfer(file, part, target, finishedBytes) }
            mark(index, if (uploaded) ItemState.UPLOADED else ItemState.SKIPPED)
        } catch (e: Stopped) {
            if (control.reason == StopReason.CANCEL && temp != null) {
                // Remove only our own partial file. Pause and system stops keep it for resuming.
                runCatching { disconnect(); session().delete(temp!!) }
            }
            mark(index, ItemState.WAITING)
            throw e
        } catch (e: Exception) {
            if (control.reason != null) throw Stopped()
            val reason = describeError(e)
            remember(file, Status.FAILED, reason)
            emit { copy(failed = failed + 1, message = "${file.name}: $reason") }
            mark(index, ItemState.FAILED)
            // If the server is gone there is no point trying the remaining files.
            if (isTransient(e)) throw e
        }
    }

    /** Returns false if the file turned out to be on the server already. */
    private fun transfer(file: SourceFile, temp: String, target: String, finishedBytes: Long): Boolean {
        val sftp = session()
        val directory = target.substringBeforeLast('/')
        sftp.size(target)?.let {
            recordExisting(file, target, it)
            session().delete(temp)
            emit { copy(skipped = skipped + 1) }
            return false
        }
        val expected = if (options.verifyChecksum) {
            emit { copy(phase = Phase.VERIFYING) }
            localHash(file)
        } else null
        sftp.makeDirectories(directory)
        var offset = resumeOffset(sftp, file, temp)
        sftp.volume(directory)?.let {
            if (it.freeBytes < file.size - offset) throw PermanentFailure("Not enough free space on the server.")
        }
        emit {
            copy(phase = Phase.UPLOADING, fileSent = offset, overallSent = finishedBytes + offset, message = "")
        }
        if (offset < file.size) {
            val source = try {
                file.open(offset)
            } catch (e: Exception) {
                throw PermanentFailure("Cannot read the file on the tablet: ${e.message}")
            }
            counting(source, file.size - offset) { count ->
                offset += count
                transferred += count
                updateSpeed(offset, finishedBytes)
            }.use { sftp.write(temp, it, append = offset > 0) }
        }
        checkStop()
        val written = sftp.size(temp)
        if (file.refresh() != file.size to file.lastModified) {
            sftp.delete(temp)
            throw PermanentFailure("The file changed while uploading. It will be tried again next time.")
        }
        if (written != file.size) throw IOException("Incomplete upload: $written of ${file.size} bytes")
        if (expected != null) {
            emit { copy(phase = Phase.VERIFYING, bytesPerSecond = 0, etaSeconds = null) }
            if (remoteHash(temp) != expected) {
                sftp.delete(temp)
                throw IOException("Checksum mismatch after upload")
            }
        }

        sftp.setModified(temp, file.lastModified)
        sftp.makeReadable(temp)
        // Never replaces: something else may have created the target during a long upload.
        if (!sftp.publish(temp, target)) {
            recordExisting(file, target, sftp.size(target) ?: -1)
            session().delete(temp)
            emit { copy(skipped = skipped + 1) }
            return false
        }
        remember(file, Status.UPLOADED, "Uploaded")
        emit { copy(uploaded = uploaded + 1, fileSent = file.size) }
        return true
    }

    /** How much of an earlier partial upload can be kept. Its tail is compared with the source. */
    private fun resumeOffset(sftp: SftpRemote, file: SourceFile, temp: String): Long {
        val existing = sftp.size(temp) ?: return 0
        if (existing in 1..file.size) {
            val length = minOf(existing, 256L * 1024).toInt()
            val local = ByteArray(length)
            var n = 0
            file.open(existing - length).use {
                while (n < length) {
                    val r = it.read(local, n, length - n)
                    if (r < 0) break
                    n += r
                }
            }
            if (n == length && sftp.read(temp, existing - length, length).contentEquals(local)) return existing
        }
        sftp.delete(temp)
        return 0
    }

    private fun updateSpeed(sent: Long, finishedBytes: Long) {
        val now = System.currentTimeMillis()
        if (samples.isEmpty() || now - samples.last().first >= 250) samples.addLast(now to transferred)
        while (samples.size > 2 && now - samples.first().first > 5_000) samples.removeFirst()
        val span = now - samples.first().first
        val speed = if (span > 0) (transferred - samples.first().second) * 1000 / span else 0
        val overall = finishedBytes + sent
        emit(false) {
            copy(fileSent = sent, overallSent = overall, bytesPerSecond = speed,
                etaSeconds = if (speed > 0) (overallTotal - overall).coerceAtLeast(0) / speed else null)
        }
    }

    /** Ends the stream early on a stop request, so the SFTP transfer winds down cleanly. */
    private fun counting(source: InputStream, limit: Long, onRead: (Int) -> Unit): InputStream =
        object : FilterInputStream(source) {
            private var left = limit
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (control.reason != null || left <= 0) return -1
                val n = super.read(b, off, minOf(len.toLong(), left).toInt())
                if (n > 0) {
                    left -= n
                    onRead(n)
                }
                return n
            }

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) == 1) one[0].toInt() and 0xff else -1
            }
        }

    private fun isTransient(e: Throwable): Boolean = when (e) {
        is PermanentFailure, is UntrustedHostException -> false
        is SftpException -> e.id != ChannelSftp.SSH_FX_PERMISSION_DENIED &&
            e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE
        is JSchException -> !isLoginProblem(e)
        else -> e is IOException
    }

    /** Retries network problems with a fresh connection each time. */
    private fun <T> withRetries(block: () -> T): T {
        var attempt = 0
        while (true) {
            checkStop()
            try {
                return block()
            } catch (e: Stopped) {
                throw e
            } catch (e: Exception) {
                checkStop()
                if (!isTransient(e) || attempt >= retryDelaysMillis.size) throw e
                disconnect()
                val delay = retryDelaysMillis[attempt++]
                emit { copy(phase = Phase.RETRYING, bytesPerSecond = 0, etaSeconds = null,
                    message = "${describeError(e)} Retrying ($attempt/${retryDelaysMillis.size})...") }
                val until = System.currentTimeMillis() + delay
                while (System.currentTimeMillis() < until) {
                    checkStop()
                    Thread.sleep(minOf(200, delay))
                }
            }
        }
    }

    companion object {
        /** Stable per source file, so an interrupted upload is found again. Hidden from Jellyfin. */
        fun tempName(file: SourceFile): String {
            val hash = MessageDigest.getInstance("SHA-1")
                .digest("${file.relativePath}|${file.size}|${file.lastModified}".toByteArray())
                .joinToString("") { "%02x".format(it) }
            return ".tgsync-$hash.part"
        }
    }
}
