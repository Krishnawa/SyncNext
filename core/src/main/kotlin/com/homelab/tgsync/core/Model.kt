package com.homelab.tgsync.core

import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/** Which files a module picks up. [extensions] == null means every file. */
data class FileFilter(val extensions: Set<String>?) {
    fun accepts(name: String): Boolean {
        if (name.startsWith(".") || '/' in name) return false
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension in UNFINISHED) return false
        return extensions == null || extension in extensions
    }

    companion object {
        /** Suffixes used by downloaders for files that are not complete yet. */
        val UNFINISHED = setOf("part", "partial", "tmp", "temp", "crdownload", "download", "!qb", "pending")

        fun parse(text: String): FileFilter = FileFilter(
            text.split(',', ' ', ';').map { it.trim().removePrefix("*").removePrefix(".").lowercase() }
                .filter { it.isNotEmpty() }.toSet()
        )
    }
}

/**
 * The kinds of module. Adding a kind here (with its defaults) is all the engine, storage and
 * background scheduling need; BACKUP is reserved and not offered in the app yet.
 */
enum class ModuleType(
    val label: String,
    val defaultRemoteDir: String,
    val extensions: Set<String>?,
    val recursive: Boolean
) {
    MOVIES("Movies", "/srv/media/Movies/",
        setOf("mkv", "mp4", "avi", "mov", "wmv", "m4v", "webm", "mpeg", "mpg", "ts"), false),
    MUSIC("Music", "/srv/media/Music/",
        setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "alac", "aiff", "aif", "ape", "wma"), true),
    PHOTOS("Photos", "/srv/media/Photos/",
        setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "tif", "tiff", "dng"), true),
    DOCUMENTS("Documents", "/srv/media/Documents/",
        setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "epub"), true),
    CUSTOM("Custom folder", "/srv/media/Custom/", null, true),
    BACKUP("Backups", "/srv/media/Backups/", null, true)
}

/** A read-only view of a file on the tablet. There is deliberately no write or delete operation. */
interface SourceFile {
    val name: String
    val size: Long
    val lastModified: Long

    /** Path inside the source folder, using '/'. Identifies the file in the history. */
    val relativePath: String get() = name

    /** Where it goes inside the module's server folder. May be computed from file metadata. */
    fun targetPath(): String = relativePath

    /** Opens a stream positioned at [offset]. */
    fun open(offset: Long): InputStream

    /** Current (size, lastModified), or null if the file is gone. */
    fun refresh(): Pair<Long, Long>?
}

enum class Status { UPLOADED, ON_SERVER, DUPLICATE, CONFLICT, FAILED;
    val done: Boolean get() = this == UPLOADED || this == ON_SERVER || this == DUPLICATE
}

data class HistoryRecord(
    val destination: String,
    val path: String,
    val size: Long,
    val modified: Long,
    val sha256: String,
    val status: Status,
    val message: String
)

/** What is remembered about a file that is already safe on the server. */
data class Prior(val modified: Long, val sha256: String)

interface HistoryStore {
    /** A successful earlier outcome for this file, or null. */
    fun find(destination: String, path: String, size: Long): Prior?
    fun hasContent(destination: String, sha256: String): Boolean
    fun add(record: HistoryRecord)
}

data class SyncOptions(
    val remoteDir: String,
    /** Identifies server + folder in the history. Independent of which address is used. */
    val destination: String,
    val filter: FileFilter,
    /** Compare SHA-256 checksums, not only name and size. */
    val verifyChecksum: Boolean = true,
    /** Do not upload content that was already uploaded under another name. */
    val skipDuplicateContent: Boolean = false
) {
    fun path(relative: String): String = "${remoteDir.trimEnd('/')}/$relative"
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

enum class ItemState { WAITING, ACTIVE, UPLOADED, SKIPPED, FAILED }

data class QueueItem(val path: String, val size: Long, val state: ItemState)

enum class Phase { IDLE, SCANNING, CONNECTING, CHECKING, VERIFYING, UPLOADING, RETRYING, FINISHED }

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
    val via: String = "",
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
