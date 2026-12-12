package com.homelab.tgsync.core

import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

object VideoFilter {
    val EXTENSIONS = setOf("mkv", "mp4", "avi", "mov", "wmv", "m4v", "webm", "mpeg", "mpg", "ts")

    fun isVideo(name: String): Boolean =
        !name.startsWith(".") && '/' !in name &&
            name.substringAfterLast('.', "").lowercase() in EXTENSIONS
}

/** A read-only view of a file on the tablet. There is deliberately no write or delete operation. */
interface SourceFile {
    val name: String
    val size: Long
    val lastModified: Long

    /** Opens a stream positioned at [offset]. */
    fun open(offset: Long): InputStream

    /** Current (size, lastModified), or null if the file is gone. */
    fun refresh(): Pair<Long, Long>?
}

enum class Status { UPLOADED, ON_SERVER, CONFLICT, FAILED }

interface HistoryStore {
    /** True if this file was already uploaded to (or found on) this destination. */
    fun isDone(destination: String, name: String, size: Long): Boolean
    fun add(destination: String, name: String, size: Long, status: Status, message: String)
}

enum class StopReason { PAUSE, CANCEL, SYSTEM }

class SyncControl {
    private val state = AtomicReference<StopReason?>(null)
    val reason: StopReason? get() = state.get()

    /** The first stop request wins. */
    fun stop(reason: StopReason) {
        state.compareAndSet(null, reason)
    }
}

enum class Phase { IDLE, SCANNING, CONNECTING, CHECKING, UPLOADING, RETRYING, FINISHED }

data class Progress(
    val phase: Phase = Phase.IDLE,
    val found: Int = 0,
    val totalBytes: Long = 0,
    val uploaded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val currentName: String = "",
    val fileSent: Long = 0,
    val fileSize: Long = 0,
    val overallSent: Long = 0,
    val overallTotal: Long = 0,
    val bytesPerSecond: Long = 0,
    val etaSeconds: Long? = null,
    val message: String = ""
)

data class SyncResult(
    val progress: Progress,
    /** Set when the run could not complete. */
    val error: String? = null,
    /** True when trying again later may help (network or server unavailable). */
    val retryable: Boolean = false,
    val stopped: StopReason? = null
)
