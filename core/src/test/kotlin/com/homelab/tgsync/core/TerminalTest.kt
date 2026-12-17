package com.homelab.tgsync.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class TerminalTest {
    private fun term(cols: Int = 20, rows: Int = 5, replies: ByteArrayOutputStream? = null) =
        TerminalEmulator(cols, rows, reply = { replies?.write(it) })

    private fun TerminalEmulator.row(i: Int) = snapshot().lines[i].text()

    @Test fun printsAndWraps() {
        val t = term(10, 3)
        t.feed("hello\r\nabcdefghijKL")
        assertEquals("hello", t.row(0))
        assertEquals("abcdefghij", t.row(1))
        assertEquals("KL", t.row(2))
        assertEquals("hello\nabcdefghijKL", t.text())
    }

    @Test fun scrollsIntoHistory() {
        val t = term(10, 3)
        t.feed("1\r\n2\r\n3\r\n4\r\n5")
        assertEquals(listOf("3", "4", "5"), (0..2).map { t.row(it) })
        assertEquals(2, t.scrollbackSize)
        assertEquals(listOf("1", "2", "3"), t.snapshot(2).lines.map { it.text() })
        assertEquals(-1, t.snapshot(2).cursorY)
    }

    @Test fun cursorMovesAndErases() {
        val t = term(10, 3)
        t.feed("abcdef\u001b[1;3HX\u001b[K")
        assertEquals("abX", t.row(0))
        t.feed("\u001b[2;1Hrow2\u001b[3;5Hz\u001b[2J")
        assertTrue((0..2).all { t.row(it).isEmpty() })
        val s = t.snapshot()
        assertEquals(5, s.cursorX); assertEquals(2, s.cursorY)
    }

    @Test fun colorsAndAttributes() {
        val t = term()
        t.feed("\u001b[1;31mR\u001b[0m\u001b[38;5;200mP\u001b[48;2;1;2;3mT\u001b[0m.")
        val line = t.snapshot().lines[0]
        assertEquals(1, line.fg[0]); assertTrue(line.at[0] and TermAttr.BOLD != 0)
        assertEquals(200, line.fg[1]); assertEquals(0, line.at[1])
        assertEquals(TermColor.rgb(1, 2, 3), line.bg[2])
        assertEquals(TermColor.DEFAULT, line.fg[3]); assertEquals(TermColor.DEFAULT, line.bg[3])
    }

    @Test fun alternateScreenKeepsTheShell() {
        val t = term(10, 3)
        t.feed("prompt$ ")
        t.feed("\u001b[?1049h\u001b[Hfull screen app")
        assertTrue(t.alternate)
        t.feed("\u001b[?1049l")
        assertFalse(t.alternate)
        assertEquals("prompt$", t.row(0))
        assertEquals(8, t.snapshot().cursorX)
    }

    @Test fun scrollRegionOnlyMovesItsLines() {
        val t = term(10, 4)
        t.feed("top\r\na\r\nb\r\nbottom\u001b[2;3r\u001b[3;1H\nc")
        assertEquals(listOf("top", "b", "c", "bottom"), (0..3).map { t.row(it) })
        assertEquals(0, t.scrollbackSize)
    }

    @Test fun insertAndDeleteCharacters() {
        val t = term(10, 2)
        t.feed("abcdef\u001b[1;2H\u001b[2P")
        assertEquals("adef", t.row(0))
        t.feed("\u001b[2@XY")
        assertEquals("aXYdef", t.row(0))
    }

    @Test fun answersCursorPositionAndAttributes() {
        val out = ByteArrayOutputStream()
        val t = term(replies = out)
        t.feed("\u001b[3;4H\u001b[6n\u001b[c")
        assertEquals("\u001b[3;4R\u001b[?62;22c", out.toString())
    }

    @Test fun utf8SplitAcrossReadsAndWideCharacters() {
        val t = term(10, 2)
        val bytes = "é漢x".toByteArray()
        t.feed(bytes.copyOfRange(0, 1), 1)
        t.feed(bytes.copyOfRange(1, bytes.size), bytes.size - 1)
        assertEquals("é漢x", t.row(0))
        assertEquals(4, t.snapshot().cursorX)
    }

    @Test fun lineDrawingCharset() {
        val t = term()
        t.feed("\u001b(0lqk\u001b(B")
        assertEquals("┌─┐", t.row(0))
    }

    @Test fun titleAndModes() {
        val t = term()
        t.feed("\u001b]0;user@server: ~\u0007\u001b[?1h\u001b[?2004h\u001b[?25l")
        assertEquals("user@server: ~", t.title)
        assertTrue(t.applicationCursorKeys)
        assertTrue(t.bracketedPaste)
        assertEquals(-1, t.snapshot().cursorX)
    }

    @Test fun resizeKeepsTheCursorLine() {
        val t = term(10, 4)
        t.feed("1\r\n2\r\n3\r\n4")
        t.resize(10, 2)
        assertEquals(listOf("3", "4"), (0..1).map { t.row(it) })
        t.resize(12, 4)
        assertEquals(listOf("1", "2", "3", "4"), (0..3).map { t.row(it) })
        assertEquals(3, t.snapshot().cursorY)
    }

    /** A real shell over SSH, when the CI test server is configured. */
    @Test fun shellOverSsh() {
        val port = System.getenv("SFTP_TEST_PORT")
        assumeTrue("No SFTP test server configured", port != null)
        val base = ServerConfig(
            listOf(Endpoint("Local", "127.0.0.1")), port!!.toInt(), System.getenv("SFTP_TEST_USER")!!,
            privateKey = File(System.getenv("SFTP_TEST_KEY")!!).readText()
        )
        val fingerprint = try {
            SftpRemote.connect(base).close(); error("Connected without a trusted host key")
        } catch (e: UntrustedHostException) { e.fingerprint }
        SftpRemote.connect(base.copy(trustedFingerprints = setOf(fingerprint))).use { remote ->
            val shell = remote.openShell(80, 24)
            val t = TerminalEmulator(80, 24, reply = { shell.write(it) })
            shell.write("echo sum-\$((6*7)); exit\n".toByteArray())
            val buffer = ByteArray(4096)
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                val n = try { shell.input.read(buffer) } catch (e: java.io.IOException) { -1 }
                if (n < 0) break
                t.feed(buffer, n)
            }
            assertTrue(t.text(), t.text().contains("sum-42"))
            shell.close()
        }
    }
}
