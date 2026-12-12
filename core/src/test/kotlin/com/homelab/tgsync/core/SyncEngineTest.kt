package com.homelab.tgsync.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import kotlin.random.Random

/**
 * Runs against a real SSH server on this machine. Set SFTP_TEST_PORT, SFTP_TEST_USER and
 * SFTP_TEST_KEY (path to a private key); without them the server tests are skipped.
 * The server must share this machine's filesystem.
 */
class SyncEngineTest {
    private lateinit var local: File
    private lateinit var server: File
    private lateinit var history: MemoryHistory

    private class MemoryHistory : HistoryStore {
        val rows = mutableListOf<Pair<String, Status>>()
        private val done = mutableSetOf<String>()
        override fun isDone(destination: String, name: String, size: Long) = "$destination|$name|$size" in done
        override fun add(destination: String, name: String, size: Long, status: Status, message: String) {
            rows += name to status
            if (status == Status.UPLOADED || status == Status.ON_SERVER) done += "$destination|$name|$size"
        }
    }

    private open class LocalFile(val file: File) : SourceFile {
        override val name: String = file.name
        override val size = file.length()
        override val lastModified = file.lastModified()
        override fun open(offset: Long): InputStream {
            val raf = RandomAccessFile(file, "r")
            raf.seek(offset)
            return Channels.newInputStream(raf.channel)
        }
        override fun refresh() = if (file.exists()) file.length() to file.lastModified() else null
    }

    @Before fun setUp() {
        local = createTempDir("tablet")
        server = createTempDir("server")
        history = MemoryHistory()
    }

    private fun createTempDir(prefix: String) =
        java.nio.file.Files.createTempDirectory(prefix).toFile().also { it.deleteOnExit() }

    private fun video(name: String, bytes: Int = 300_000, seed: Int = name.hashCode()): File =
        File(local, name).apply {
            writeBytes(Random(seed).nextBytes(bytes))
            setLastModified(System.currentTimeMillis() - 3_600_000)
        }

    private fun config(): ServerConfig {
        val port = System.getenv("SFTP_TEST_PORT")
        assumeTrue("No SFTP test server configured", port != null)
        val base = ServerConfig(
            "127.0.0.1", port!!.toInt(), System.getenv("SFTP_TEST_USER")!!, server.absolutePath,
            privateKey = File(System.getenv("SFTP_TEST_KEY")!!).readText(),
            passphrase = System.getenv("SFTP_TEST_PASSPHRASE")
        )
        val fingerprint = try {
            SftpRemote.connect(base).close()
            error("Connected without a trusted host key")
        } catch (e: UntrustedHostException) {
            e.fingerprint
        }
        return base.copy(trustedFingerprint = fingerprint)
    }

    private fun sync(
        config: ServerConfig,
        files: List<SourceFile> = local.listFiles()!!.map { LocalFile(it) },
        control: SyncControl = SyncControl(),
        retries: List<Long> = listOf(10, 10)
    ) = SyncEngine(config, history, control, retryDelaysMillis = retries).run(files)

    private fun leftovers() = server.listFiles()!!.filter { it.name.endsWith(".part") }

    @Test fun filterAcceptsOnlyVideos() {
        VideoFilter.EXTENSIONS.forEach { assertTrue(VideoFilter.isVideo("a.${it.uppercase()}")) }
        listOf("a.pdf", "a.jpg", "a.srt", "a.txt", "a.docx", "mkv", ".hidden.mp4", "a.mp4.part")
            .forEach { assertFalse(it, VideoFilter.isVideo(it)) }
    }

    @Test fun uploadsVideosOnlyAndKeepsNamesAndSources() {
        val config = config()
        val names = listOf(
            "Movie (2024).mkv", "weird [1080p] {x} 'q' \"d\".mp4", "star*and?mark.mkv",
            "back\\slash.mp4", "ünï 映画 🎬.webm", "big.ts"
        )
        names.forEach { video(it, if (it == "big.ts") 20_000_000 else 100_000) }
        video("notes.pdf")
        video("sub.srt")
        val result = sync(config)
        assertNull(result.error)
        assertEquals(names.size, result.progress.uploaded)
        assertEquals(names.toSet(), server.list()!!.toSet())
        names.forEach { assertArrayEquals(File(local, it).readBytes(), File(server, it).readBytes()) }
        assertEquals(names.size + 2, local.list()!!.size)
    }

    @Test fun skipsSameAndNeverOverwritesDifferent() {
        val config = config()
        video("same.mkv").copyTo(File(server, "same.mkv"))
        video("clash.mkv")
        File(server, "clash.mkv").writeText("precious")
        val result = sync(config)
        assertEquals(0, result.progress.uploaded)
        assertEquals(2, result.progress.skipped)
        assertEquals("precious", File(server, "clash.mkv").readText())
        assertTrue("clash.mkv" to Status.CONFLICT in history.rows)
    }

    @Test fun doesNotReuploadAfterFileIsMovedOnServer() {
        val config = config()
        video("a.mkv")
        sync(config)
        File(server, "a.mkv").delete()
        val again = sync(config)
        assertEquals(0, again.progress.uploaded)
        assertEquals(1, again.progress.skipped)
    }

    @Test fun leavesFilesThatMayStillBeDownloading() {
        val config = config()
        video("fresh.mkv").setLastModified(System.currentTimeMillis())
        assertEquals(0, sync(config).progress.uploaded)
        assertEquals(0, server.list()!!.size)
    }

    @Test fun pauseKeepsPartAndResumes() {
        val config = config()
        val file = video("long.mkv", 8_000_000)
        val control = SyncControl()
        val pausing = object : LocalFile(file) {
            override fun open(offset: Long) = object : FilterInputStream(super.open(offset)) {
                var seen = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    seen += maxOf(n, 0)
                    if (seen > 2_000_000) control.stop(StopReason.PAUSE)
                    return n
                }
            }
        }
        val paused = sync(config, listOf(pausing), control)
        assertEquals(StopReason.PAUSE, paused.stopped)
        assertFalse(File(server, "long.mkv").exists())
        val partial = leftovers().single().length()
        assertTrue(partial in 2_000_000 until file.length())

        var resumedFrom = -1L
        val resuming = object : LocalFile(file) {
            override fun open(offset: Long): InputStream {
                resumedFrom = offset
                return super.open(offset)
            }
        }
        assertEquals(1, sync(config, listOf(resuming)).progress.uploaded)
        assertEquals(partial, resumedFrom)
        assertArrayEquals(file.readBytes(), File(server, "long.mkv").readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test fun cancelRemovesPartialFile() {
        val config = config()
        val file = video("long.mkv", 8_000_000)
        val control = SyncControl()
        val cancelling = object : LocalFile(file) {
            override fun open(offset: Long) = object : FilterInputStream(super.open(offset)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    control.stop(StopReason.CANCEL)
                    return n
                }
            }
        }
        assertEquals(StopReason.CANCEL, sync(config, listOf(cancelling), control).stopped)
        assertEquals(0, server.list()!!.size)
    }

    @Test fun corruptPartialFileIsRestarted() {
        val config = config()
        val file = video("a.mkv")
        File(server, SyncEngine.tempName(LocalFile(file))).writeText("garbage that does not match")
        assertEquals(1, sync(config).progress.uploaded)
        assertArrayEquals(file.readBytes(), File(server, "a.mkv").readBytes())
    }

    @Test fun recoversFromAnInterruptionMidUpload() {
        val config = config()
        val file = video("a.mkv", 6_000_000)
        var failures = 1
        val flaky = object : LocalFile(file) {
            override fun open(offset: Long) = object : FilterInputStream(super.open(offset)) {
                var seen = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (seen > 2_000_000 && failures > 0) {
                        failures--
                        throw IOException("Connection reset")
                    }
                    return super.read(b, off, len).also { seen += maxOf(it, 0) }
                }
            }
        }
        val result = sync(config, listOf(flaky))
        assertNull(result.error)
        assertEquals(1, result.progress.uploaded)
        assertArrayEquals(file.readBytes(), File(server, "a.mkv").readBytes())
    }

    @Test fun fileThatChangesDuringUploadIsNotPublished() {
        val config = config()
        val file = video("a.mkv")
        val growing = object : LocalFile(file) {
            override fun open(offset: Long): InputStream {
                val stream = super.open(offset)
                file.appendText("more")
                return stream
            }
        }
        assertEquals(1, sync(config, listOf(growing)).progress.failed)
        assertEquals(0, server.list()!!.size)
    }

    @Test fun serverDownIsRetryable() {
        video("a.mkv")
        val result = sync(ServerConfig("127.0.0.1", 1, "x", "/tmp", password = "y"))
        assertNotNull(result.error)
        assertTrue(result.retryable)
    }

    @Test fun wrongKeyAndChangedHostAreNotRetried() {
        val config = config()
        video("a.mkv")
        val changed = sync(config.copy(trustedFingerprint = "SHA256:someoneElse"))
        assertFalse(changed.retryable)
        assertTrue(changed.error!!.contains("CHANGED"))
        val badLogin = sync(config.copy(privateKey = null, password = "wrong"))
        assertFalse(badLogin.retryable)
        assertEquals(0, server.list()!!.size)
    }

    @Test fun connectionTestReportsWritableFolderAndLeavesNothing() {
        assertTrue(SftpRemote.test(config()).contains("writable"))
        assertEquals(0, server.list()!!.size)
    }

    @Test fun publishingNeverReplacesAnExistingFile() {
        SftpRemote.connect(config()).use { remote ->
            File(server, "from").writeText("new")
            File(server, "to.mkv").writeText("old")
            assertFalse(remote.publish("${server.absolutePath}/from", "${server.absolutePath}/to.mkv"))
            assertEquals("old", File(server, "to.mkv").readText())
            assertTrue(remote.publish("${server.absolutePath}/from", "${server.absolutePath}/new.mkv"))
            assertEquals("new", File(server, "new.mkv").readText())
            assertFalse(File(server, "from").exists())
        }
    }

    /** Cuts the real TCP connection part way through, then lets the reconnect through. */
    @Test fun survivesADroppedNetworkConnection() {
        val config = config()
        val file = video("a.mkv", 12_000_000)
        val listener = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val drops = java.util.concurrent.atomic.AtomicInteger(1)
        var connections = 0
        kotlin.concurrent.thread(isDaemon = true) {
            while (!listener.isClosed) {
                val client = runCatching { listener.accept() }.getOrNull() ?: break
                connections++
                val upstream = java.net.Socket("127.0.0.1", config.port)
                fun pump(from: java.net.Socket, to: java.net.Socket, limit: Long) =
                    kotlin.concurrent.thread(isDaemon = true) {
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        runCatching {
                            while (true) {
                                val n = from.getInputStream().read(buffer)
                                if (n < 0) break
                                to.getOutputStream().write(buffer, 0, n)
                                total += n
                                if (total > limit && drops.getAndDecrement() > 0) break
                            }
                        }
                        from.close()
                        to.close()
                    }
                pump(client, upstream, 4_000_000)
                pump(upstream, client, Long.MAX_VALUE)
            }
        }
        val result = sync(config.copy(port = listener.localPort))
        listener.close()
        assertNull(result.error)
        assertEquals(1, result.progress.uploaded)
        assertEquals(2, connections)
        assertArrayEquals(file.readBytes(), File(server, "a.mkv").readBytes())
        assertTrue(leftovers().isEmpty())
    }

    @Test fun passwordLogin() {
        val user = System.getenv("SFTP_TEST_PASSWORD_USER")
        assumeTrue("No password test user", user != null)
        val config = config().copy(username = user!!, privateKey = null,
            password = System.getenv("SFTP_TEST_PASSWORD"))
        server.setReadable(true, false); server.setWritable(true, false); server.setExecutable(true, false)
        video("a.mkv")
        val result = sync(config)
        assertNull(result.error)
        assertEquals(1, result.progress.uploaded)
    }
}
