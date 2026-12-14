package com.homelab.tgsync.core

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** File manager operations against a real SSH server sharing this machine's filesystem. */
class FileOpsTest {
    private lateinit var root: File
    private lateinit var remote: SftpRemote

    private fun config(): ServerConfig {
        val port = System.getenv("SFTP_TEST_PORT")
        assumeTrue("No SFTP test server configured", port != null)
        val base = ServerConfig(
            listOf(Endpoint("Local", "127.0.0.1")), port!!.toInt(), System.getenv("SFTP_TEST_USER")!!,
            privateKey = File(System.getenv("SFTP_TEST_KEY")!!).readText()
        )
        val fingerprint = try {
            SftpRemote.connect(base).close()
            error("Connected without a trusted host key")
        } catch (e: UntrustedHostException) {
            e.fingerprint
        }
        return base.copy(trustedFingerprints = setOf(fingerprint))
    }

    @Before fun setUp() {
        val config = config()
        root = Files.createTempDirectory("fileops").toFile()
        root.setWritable(true, false)
        remote = SftpRemote.connect(config)
    }

    @After fun tearDown() {
        if (::remote.isInitialized) remote.close()
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun file(path: String, bytes: Int = 1000): ByteArray {
        val data = Random.nextBytes(bytes)
        File(root, path).apply { parentFile.mkdirs(); writeBytes(data) }
        return data
    }

    private val r get() = root.absolutePath

    @Test fun listsFoldersFirstWithDetails() {
        file("b.txt", 10)
        file("A folder/x.bin")
        File(root, "a.mkv").writeBytes(ByteArray(5))
        val list = FileOps(remote).list(r)
        assertEquals(listOf("A folder", "a.mkv", "b.txt"), list.map { it.name })
        assertTrue(list[0].isDirectory)
        assertEquals(10L, list[2].size)
        assertEquals("$r/b.txt", list[2].path)
    }

    @Test fun copyKeepsOriginalAndNeverOverwrites() {
        val data = file("src/movie.mkv", 200_000)
        file("dest/movie.mkv", 10)
        val ops = FileOps(remote)
        val made = ops.copy(listOf("$r/src/movie.mkv"), "$r/dest")
        assertEquals(listOf("$r/dest/movie (2).mkv"), made)
        assertArrayEquals(data, File(root, "dest/movie (2).mkv").readBytes())
        assertEquals(10L, File(root, "dest/movie.mkv").length())
        assertTrue(File(root, "src/movie.mkv").exists())
    }

    @Test fun copiesWholeFolders() {
        val a = file("music/album/1.flac")
        file("music/album/sub/2.flac")
        File(root, "backup").mkdirs()
        FileOps(remote).copy(listOf("$r/music/album"), "$r/backup")
        assertArrayEquals(a, File(root, "backup/album/1.flac").readBytes())
        assertTrue(File(root, "backup/album/sub/2.flac").exists())
    }

    @Test fun copyWorksWithoutShellAccess() {
        remote.shellWorks = false
        val a = file("src/album/1.flac", 300_000)
        file("src/album/deep/2.flac")
        file("dest/album/old.txt")
        FileOps(remote).copy(listOf("$r/src/album"), "$r/dest")
        assertArrayEquals(a, File(root, "dest/album (2)/1.flac").readBytes())
        assertTrue(File(root, "dest/album (2)/deep/2.flac").exists())
        assertTrue(File(root, "dest").walk().none { it.name.endsWith(".part") })
    }

    @Test fun moveAndRenameNeverReplace() {
        file("a.txt", 3)
        file("b.txt", 4)
        File(root, "dir").mkdirs()
        val ops = FileOps(remote)
        try {
            ops.rename("$r/a.txt", "b.txt")
            fail("rename replaced a file")
        } catch (e: FileExistsException) { }
        assertEquals(4L, File(root, "b.txt").length())
        assertEquals("$r/c.txt", ops.rename("$r/a.txt", "c.txt"))
        file("dir/c.txt", 9)
        assertEquals(listOf("$r/dir/c (2).txt"), ops.move(listOf("$r/c.txt"), "$r/dir"))
        assertFalse(File(root, "c.txt").exists())
        assertEquals(3L, File(root, "dir/c (2).txt").length())
        assertEquals(9L, File(root, "dir/c.txt").length())
    }

    @Test fun folderRenameDoesNotReplaceEmptyFolder() {
        file("one/x")
        File(root, "two").mkdirs()
        try {
            FileOps(remote).rename("$r/one", "two")
            fail("rename replaced a folder")
        } catch (e: FileExistsException) { }
        assertTrue(File(root, "one/x").exists())
    }

    @Test fun refusesToMoveFolderIntoItself() {
        file("p/q/x")
        try {
            FileOps(remote).move(listOf("$r/p"), "$r/p/q")
            fail()
        } catch (e: FileOpException) { }
        assertTrue(File(root, "p/q/x").exists())
    }

    @Test fun deleteRemovesTreesButNotLinkTargets() {
        file("keep/important.txt")
        file("gone/a/b.txt")
        Files.createSymbolicLink(File(root, "gone/link").toPath(), File(root, "keep").toPath())
        FileOps(remote).delete(listOf("$r/gone"))
        assertFalse(File(root, "gone").exists())
        assertTrue(File(root, "keep/important.txt").exists())
    }

    @Test fun uploadAndDownloadRoundTrip() {
        val data = Random.nextBytes(3_000_000)
        file("up/photo.jpg", 5)
        val seen = mutableListOf<OpProgress>()
        val ops = FileOps(remote, onProgress = { seen += it })
        val path = ops.upload(ByteArrayInputStream(data), data.size.toLong(), "$r/up", "photo.jpg")
        assertEquals("$r/up/photo (2).jpg", path)
        assertArrayEquals(data, File(path).readBytes())
        assertTrue(File(root, "up").list()!!.none { it.endsWith(".part") })
        val out = ByteArrayOutputStream()
        ops.download(path, out)
        assertArrayEquals(data, out.toByteArray())
    }

    @Test fun cancelledUploadLeavesNothing() {
        File(root, "up").mkdirs()
        var cancel = false
        val ops = FileOps(remote, stopped = { cancel })
        var read = 0
        val input = object : java.io.InputStream() {
            override fun read(): Int = if (read++ < 5_000_000) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (read > 100_000) cancel = true
                val n = minOf(len, 5_000_000 - read).takeIf { it > 0 } ?: return -1
                read += n
                return n
            }
        }
        try {
            ops.upload(input, 5_000_000, "$r/up", "big.bin")
            fail()
        } catch (e: Exception) { }
        assertEquals(0, File(root, "up").list()!!.size)
    }

    @Test fun makeFolderAndNames() {
        val ops = FileOps(remote)
        ops.makeFolder(r, "New folder")
        assertTrue(File(root, "New folder").isDirectory)
        try { ops.makeFolder(r, "New folder"); fail() } catch (e: FileExistsException) { }
        try { ops.makeFolder(r, "a/b"); fail() } catch (e: FileOpException) { }
        assertEquals(listOf("/" to "/", "srv" to "/srv", "media" to "/srv/media"), FileOps.crumbs("/srv/media/"))
        assertEquals("/srv", FileOps.parent("/srv/media"))
        assertEquals("/", FileOps.parent("/srv"))
    }
}
