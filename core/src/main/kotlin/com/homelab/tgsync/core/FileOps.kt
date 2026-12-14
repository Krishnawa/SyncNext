package com.homelab.tgsync.core

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A file manager operation that was refused before anything changed. */
class FileOpException(message: String) : IOException(message)

/** Bytes done so far for the whole operation, its total (0 when unknown) and the current item. */
data class OpProgress(val done: Long, val total: Long, val current: String)

/**
 * Server-side file management over one SSH session: copy, move, rename, new folder, delete,
 * upload and download.
 *
 * Rules shared with sync: nothing is ever overwritten (a pasted item that clashes gets a
 * "name (2).ext" style name), and partial uploads and copies live in hidden ".part" files that
 * only get their real name when complete.
 */
class FileOps(
    private val remote: SftpRemote,
    private val stopped: () -> Boolean = { false },
    private val onProgress: (OpProgress) -> Unit = {}
) {
    private var done = 0L
    private var total = 0L

    private fun check() {
        if (stopped()) throw FileOpException("Cancelled.")
    }

    fun list(dir: String): List<RemoteEntry> =
        remote.list(dir).sortedWith(compareBy<RemoteEntry>({ !it.isDirectory }, { it.name.lowercase() }))

    fun makeFolder(dir: String, name: String): String {
        val path = join(dir, validName(name))
        remote.makeDirectory(path)
        return path
    }

    /** Renames in place. Fails if the new name is taken. */
    fun rename(path: String, newName: String): String {
        val target = join(parent(path), validName(newName))
        if (target == path) return path
        remote.moveNoReplace(path, target)
        return target
    }

    /** Moves each item into [destDir]. A clashing name gets a free variant. Returns the new paths. */
    fun move(paths: List<String>, destDir: String): List<String> = paths.map { from ->
        check()
        refuseInsideItself(from, destDir, "move")
        if (parent(from) == destDir.trimEnd('/').ifEmpty { "/" }) return@map from
        val target = freeName(destDir, name(from))
        onProgress(OpProgress(done, total, name(from)))
        remote.moveNoReplace(from, target)
        target
    }

    /**
     * Copies each item into [destDir]. Uses the server's own `cp` when the account has a shell
     * (fast, no traffic); otherwise streams the data through this device.
     */
    fun copy(paths: List<String>, destDir: String): List<String> {
        val entries = paths.map { remote.entry(it) ?: throw FileOpException("${name(it)} no longer exists.") }
        entries.forEach { refuseInsideItself(it.path, destDir, "copy") }
        total = entries.sumOf { sizeOf(it) }
        done = 0
        return entries.map { entry ->
            check()
            val target = freeName(destDir, entry.name)
            onProgress(OpProgress(done, total, entry.name))
            val result = remote.command(listOf("cp", "-a", "-n", "-T", "--", entry.path, target))
            when {
                result == null -> streamCopy(entry, target)
                result.exitStatus != 0 -> throw IOException(result.output.trim().ifEmpty { "The server could not copy ${entry.name}." })
                else -> done += sizeOf(entry)
            }
            onProgress(OpProgress(done, total, entry.name))
            target
        }
    }

    /** Deletes files and whole folders. Links are removed, never followed. */
    fun delete(paths: List<String>) {
        paths.forEach { path ->
            check()
            val entry = remote.entry(path) ?: return@forEach
            onProgress(OpProgress(0, 0, entry.name))
            deleteTree(entry)
        }
    }

    /**
     * Streams [input] to a new file in [destDir]. Returns the final path, which has a free variant
     * of [name] if that name is taken.
     */
    fun upload(input: InputStream, size: Long, destDir: String, name: String): String {
        total = size
        done = 0
        val clean = validName(name)
        val temp = join(destDir, ".$clean.syncnest.part")
        try {
            remote.write(temp, counting(input, clean), append = false)
            check()
            return publishFree(temp, destDir, clean)
        } catch (e: Exception) {
            cleanUp(temp)
            throw e
        }
    }

    /** Streams a server file to [output]. */
    fun download(path: String, output: OutputStream) {
        val entry = remote.entry(path) ?: throw FileOpException("${name(path)} no longer exists.")
        if (entry.isDirectory) throw FileOpException("Folders cannot be downloaded; open it and pick files.")
        total = entry.size
        done = 0
        try {
            remote.openRead(path).use { input -> counting(input, entry.name).copyTo(output, 64 * 1024) }
        } catch (e: Exception) {
            runCatching { remote.resetChannel() }
            throw e
        }
    }

    /** Removes an unfinished ".part" file on a fresh channel (the old one may be out of step). */
    private fun cleanUp(temp: String) {
        runCatching { remote.resetChannel() }
        runCatching { remote.delete(temp) }
    }

    private fun publishFree(temp: String, destDir: String, name: String): String {
        repeat(50) {
            val target = freeName(destDir, name)
            if (remote.publish(temp, target)) return target
        }
        throw FileOpException("Could not find a free name for $name.")
    }

    private fun sizeOf(entry: RemoteEntry): Long {
        if (!entry.isDirectory || entry.isLink) return entry.size
        return remote.folderStats(entry.path, stopped)?.bytes ?: 0
    }

    private fun streamCopy(entry: RemoteEntry, target: String) {
        check()
        when {
            entry.isLink -> throw FileOpException("${entry.name} is a link; this server only allows file transfer, so links cannot be copied.")
            entry.isDirectory -> {
                remote.makeDirectory(target)
                remote.list(entry.path).forEach { streamCopy(it, join(target, it.name)) }
            }
            else -> {
                val temp = join(parent(target), ".${entry.name}.syncnest.part")
                try {
                    remote.openReadSeparately(entry.path).use { remote.write(temp, counting(it, entry.name), append = false) }
                    check()
                    if (!remote.publish(temp, target)) throw FileExistsException(target)
                    remote.setModified(target, entry.modified)
                } catch (e: Exception) {
                    cleanUp(temp)
                    throw e
                }
            }
        }
    }

    private fun deleteTree(entry: RemoteEntry) {
        check()
        if (entry.isDirectory && !entry.isLink) {
            remote.list(entry.path).forEach { deleteTree(if (it.isLink) it.copy(isDirectory = false) else it) }
            remote.removeOne(entry.path, isDirectory = true)
        } else {
            remote.removeOne(entry.path, isDirectory = false)
        }
    }

    private fun freeName(dir: String, name: String): String {
        if (!remote.exists(join(dir, name))) return join(dir, name)
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        for (i in 2..9999) {
            val candidate = join(dir, "$stem ($i)$ext")
            if (!remote.exists(candidate)) return candidate
        }
        throw FileOpException("Could not find a free name for $name.")
    }

    private fun refuseInsideItself(from: String, destDir: String, verb: String) {
        val src = from.trimEnd('/')
        val dest = destDir.trimEnd('/')
        if (dest == src || dest.startsWith("$src/")) throw FileOpException("Cannot $verb ${name(from)} into itself.")
    }

    private fun counting(source: InputStream, current: String): InputStream = object : FilterInputStream(source) {
        private var last = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            check()
            val n = super.read(b, off, len)
            if (n > 0) {
                done += n
                val now = System.currentTimeMillis()
                if (now - last > 200) {
                    last = now
                    onProgress(OpProgress(done, total, current))
                }
            }
            return n
        }
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }
    }

    companion object {
        fun join(dir: String, name: String): String {
            val base = dir.trimEnd('/')
            return if (base.isEmpty()) "/$name" else "$base/$name"
        }

        fun parent(path: String): String =
            path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

        fun name(path: String): String = path.trimEnd('/').substringAfterLast('/')

        /** Folders from the root to [path], for a breadcrumb bar. */
        fun crumbs(path: String): List<Pair<String, String>> {
            val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
            return listOf("/" to "/") + parts.indices.map { i -> parts[i] to "/" + parts.take(i + 1).joinToString("/") }
        }

        fun validName(name: String): String {
            val clean = name.trim()
            if (clean.isEmpty() || clean == "." || clean == ".." || '/' in clean || '\u0000' in clean) {
                throw FileOpException("\"$name\" is not a valid name.")
            }
            return clean
        }
    }
}
