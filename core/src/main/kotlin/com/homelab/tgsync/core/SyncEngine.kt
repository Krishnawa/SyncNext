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
 * Uploads new videos to the server. Guarantees:
 *  - source files are only read
 *  - data goes to a hidden ".part" file and is renamed only once complete
 *  - an existing server file is never overwritten
 */
class SyncEngine(
    private val config: ServerConfig,
    private val history: HistoryStore,
    private val control: SyncControl,
    private val onProgress: (Progress) -> Unit = {},
    private val connector: (ServerConfig) -> SftpRemote = { SftpRemote.connect(it) },
    private val minAgeMillis: Long = 60_000,
    private val retryDelaysMillis: List<Long> = listOf(2_000, 8_000, 20_000)
) {
    private var progress = Progress()
    private var remote: SftpRemote? = null
    private var lastEmit = 0L
    private val samples = ArrayDeque<Pair<Long, Long>>() // time, bytes actually transferred
    private var transferred = 0L

    private fun emit(force: Boolean = true, change: Progress.() -> Progress) {
        progress = progress.change()
        val now = System.currentTimeMillis()
        if (force || now - lastEmit >= 400) {
            lastEmit = now
            onProgress(progress)
        }
    }

    private fun checkStop() {
        if (control.reason != null) throw Stopped()
    }

    private fun session(): SftpRemote = remote ?: connector(config).also { remote = it }

    private fun disconnect() {
        remote?.close()
        remote = null
    }

    fun run(files: List<SourceFile>): SyncResult {
        val videos = files.filter { VideoFilter.isVideo(it.name) }.sortedBy { it.lastModified }
        progress = Progress(Phase.SCANNING, found = videos.size, totalBytes = videos.sumOf { it.size })
        onProgress(progress)
        var error: String? = null
        var retryable = false
        try {
            emit { copy(phase = Phase.CONNECTING) }
            withRetries { session() }
            if (!withRetries { session().isDirectory(config.remoteDir) }) {
                throw PermanentFailure("The folder ${config.remoteDir} does not exist on the server.")
            }
            val pending = plan(videos)
            emit { copy(overallTotal = pending.sumOf { it.size }) }
            var finishedBytes = 0L
            for (file in pending) {
                checkStop()
                upload(file, finishedBytes)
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

    /** Decides which videos need uploading. */
    private fun plan(videos: List<SourceFile>): List<SourceFile> {
        emit { copy(phase = Phase.CHECKING) }
        val dest = config.destinationKey
        val pending = mutableListOf<SourceFile>()
        for (file in videos) {
            checkStop()
            if (history.isDone(dest, file.name, file.size)) {
                emit(false) { copy(skipped = skipped + 1) }
                continue
            }
            // Still being written? Leave it for a later run.
            val now = file.refresh()
            if (now == null || file.size <= 0 || now.first != file.size || now.second != file.lastModified ||
                System.currentTimeMillis() - file.lastModified < minAgeMillis
            ) {
                emit(false) { copy(skipped = skipped + 1) }
                continue
            }
            val existing = withRetries { session().size(config.path(file.name)) }
            if (existing == null) pending += file else recordExisting(file, existing)
        }
        return pending
    }

    private fun recordExisting(file: SourceFile, serverSize: Long) {
        val dest = config.destinationKey
        if (serverSize == file.size) {
            history.add(dest, file.name, file.size, Status.ON_SERVER, "Already on the server")
        } else {
            history.add(
                dest, file.name, file.size, Status.CONFLICT,
                "A different file with this name is on the server ($serverSize bytes). Not overwritten."
            )
        }
        emit { copy(skipped = skipped + 1) }
    }

    private fun upload(file: SourceFile, finishedBytes: Long) {
        val dest = config.destinationKey
        val target = config.path(file.name)
        val temp = config.path(tempName(file))
        samples.clear()
        emit {
            copy(phase = Phase.UPLOADING, currentName = file.name, fileSent = 0, fileSize = file.size,
                bytesPerSecond = 0, etaSeconds = null, message = "")
        }
        try {
            withRetries { transfer(file, temp, target, finishedBytes) }
        } catch (e: Stopped) {
            if (control.reason == StopReason.CANCEL) {
                // Remove only our own partial file. Pause and system stops keep it for resuming.
                runCatching { disconnect(); session().delete(temp) }
            }
            throw e
        } catch (e: Exception) {
            if (control.reason != null) throw Stopped()
            val reason = describeError(e)
            history.add(dest, file.name, file.size, Status.FAILED, reason)
            emit { copy(failed = failed + 1, message = "${file.name}: $reason") }
            // If the server is gone there is no point trying the remaining files.
            if (isTransient(e)) throw e
        }
    }

    private fun transfer(file: SourceFile, temp: String, target: String, finishedBytes: Long) {
        val sftp = session()
        val dest = config.destinationKey
        sftp.size(target)?.let {
            recordExisting(file, it)
            sftp.delete(temp)
            return
        }
        var offset = resumeOffset(sftp, file, temp)
        sftp.freeBytes(config.remoteDir)?.let {
            if (it < file.size - offset) throw PermanentFailure("Not enough free space on the server.")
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
                updateSpeed(file, offset, finishedBytes)
            }.use { sftp.write(temp, it, append = offset > 0) }
        }
        checkStop()
        val written = sftp.size(temp)
        if (file.refresh() != file.size to file.lastModified) {
            sftp.delete(temp)
            throw PermanentFailure("The file changed while uploading. It will be tried again next time.")
        }
        if (written != file.size) throw IOException("Incomplete upload: $written of ${file.size} bytes")

        sftp.makeReadable(temp)
        // Check again: something else may have created the target during a long upload.
        sftp.size(target)?.let {
            recordExisting(file, it)
            sftp.delete(temp)
            return
        }
        if (!sftp.publish(temp, target)) {
            recordExisting(file, sftp.size(target) ?: -1)
            sftp.delete(temp)
            return
        }
        history.add(dest, file.name, file.size, Status.UPLOADED, "Uploaded")
        emit { copy(uploaded = uploaded + 1, fileSent = file.size) }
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

    private fun updateSpeed(file: SourceFile, sent: Long, finishedBytes: Long) {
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

    private fun isTransient(e: Throwable): Boolean = when {
        e is PermanentFailure || e is UntrustedHostException -> false
        e is SftpException -> e.id != ChannelSftp.SSH_FX_PERMISSION_DENIED &&
            e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE
        e is JSchException -> e.message.orEmpty().let {
            "Auth" !in it && "privatekey" !in it && "USERAUTH" !in it
        }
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
                disconnect()
                if (!isTransient(e) || attempt >= retryDelaysMillis.size) throw e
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
                .digest("${file.name}|${file.size}|${file.lastModified}".toByteArray())
                .joinToString("") { "%02x".format(it) }
            return ".tgsync-$hash.part"
        }
    }
}
