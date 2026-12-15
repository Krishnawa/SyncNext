package com.homelab.tgsync.core

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/** The proxy against a small fake of the server's websockify: HTTPS, Basic login, a WebSocket echo. */
class WebDesktopTest {
    companion object {
        private lateinit var dir: File
        private lateinit var server: SSLServerSocket
        private lateinit var pin: String
        private val heads = Collections.synchronizedList(mutableListOf<String>())
        private const val PASSWORD = "k7mq-2xfa-rw9d"
        private val goodAuth = "Basic " + Base64.getEncoder().encodeToString("desk:$PASSWORD".toByteArray())

        @BeforeClass @JvmStatic
        fun start() {
            dir = createTempDir("webdesk")
            val keystore = File(dir, "tls.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val p = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "web", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=SyncNest Web Desktop test", "-validity", "30", "-storetype", "PKCS12",
                "-keystore", keystore.path, "-storepass", "secret", "-keypass", "secret"
            ).redirectErrorStream(true).start()
            assertTrue(p.waitFor(60, TimeUnit.SECONDS))
            assertEquals(p.inputStream.readBytes().decodeToString(), 0, p.exitValue())
            val ks = KeyStore.getInstance("PKCS12").apply { keystore.inputStream().use { load(it, "secret".toCharArray()) } }
            pin = WebDesktop.sha256Of(ks.getCertificate("web") as X509Certificate)
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "secret".toCharArray()) }
            val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
            server = ctx.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress()) as SSLServerSocket
            Thread {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    Thread { fake(s) }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }

        private fun fake(s: Socket) = s.use {
            val head = WebDesktop.readHead(s.getInputStream()) ?: return
            heads += head
            val out = s.getOutputStream()
            if (!head.contains("Authorization: $goodAuth")) {
                out.write("HTTP/1.0 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\n\r\n".toByteArray())
                return
            }
            if (head.contains("Upgrade: websocket", ignoreCase = true)) {
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n".toByteArray())
                out.flush()
                val buf = ByteArray(1024)
                while (true) {
                    val n = s.getInputStream().read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); out.flush()
                }
                return
            }
            val body = "<html>noVNC</html>".toByteArray()
            out.write("HTTP/1.0 200 OK\r\nContent-Length: ${body.size}\r\nConnection: keep-alive\r\n\r\n".toByteArray())
            out.write(body)
        }

        @AfterClass @JvmStatic
        fun stop() {
            server.close()
            dir.deleteRecursively()
        }
    }

    private val port get() = server.localPort

    private fun proxy(password: String = PASSWORD, pin: String = Companion.pin) =
        WebDesktopProxy("127.0.0.1", port, pin, "desk", password)

    /** One raw HTTP exchange through the proxy, so headers such as Host can be set freely. */
    private fun raw(proxy: WebDesktopProxy, request: String): String = Socket("127.0.0.1", proxy.localPort).use {
        it.soTimeout = 10_000
        it.getOutputStream().write(request.toByteArray())
        it.getInputStream().readBytes().decodeToString()
    }

    private fun signIn(proxy: WebDesktopProxy): String {
        val c = URL(proxy.url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        assertEquals(303, c.responseCode)
        assertEquals(WebDesktop.START_PAGE, c.getHeaderField("Location"))
        return c.getHeaderField("Set-Cookie").substringBefore(';')
    }

    @Test fun signsInOnceThenForwardsWithTheLogin() = proxy().use { p ->
        val cookie = signIn(p)
        heads.clear()
        val r = raw(p, "GET /vnc.html HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: $cookie\r\nAuthorization: Basic bad\r\n\r\n")
        assertTrue(r, r.startsWith("HTTP/1.0 200"))
        assertTrue(r.contains("noVNC"))
        assertTrue(r.contains("Connection: close"))
        assertFalse(r.contains("keep-alive"))
        val sent = heads.single()
        assertTrue(sent, sent.contains("Authorization: $goodAuth"))
        assertTrue(sent.contains("Host: 127.0.0.1:$port"))
        assertFalse(sent.contains("Cookie"))
        assertFalse(sent.contains("Basic bad"))
    }

    @Test fun theSignInLinkWorksOnlyOnce() = proxy().use { p ->
        val url = p.url
        signIn(p)
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        assertEquals(403, c.responseCode)
        val again = URL(p.newUrl()).openConnection() as HttpURLConnection
        again.instanceFollowRedirects = false
        assertEquals(303, again.responseCode)
    }

    @Test fun refusesWithoutTheCookieOrForAnotherHost() = proxy().use { p ->
        val cookie = signIn(p)
        heads.clear()
        assertTrue(raw(p, "GET /vnc.html HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(raw(p, "GET /vnc.html HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: syncnest=guess\r\n\r\n").startsWith("HTTP/1.1 403"))
        // DNS rebinding: an attacker's name that points at 127.0.0.1.
        assertTrue(raw(p, "GET /vnc.html HTTP/1.1\r\nHost: evil.example:${p.localPort}\r\nCookie: $cookie\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(heads.isEmpty())
    }

    @Test fun webSocketIsPipedBothWaysAndOtherSitesAreRefused() = proxy().use { p ->
        val cookie = signIn(p)
        val evil = raw(p, "GET /websockify HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: $cookie\r\n" +
            "Upgrade: websocket\r\nConnection: Upgrade\r\nOrigin: https://evil.example\r\n\r\n")
        assertTrue(evil.startsWith("HTTP/1.1 403"))
        Socket("127.0.0.1", p.localPort).use { s ->
            s.soTimeout = 10_000
            s.getOutputStream().write(("GET /websockify HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: $cookie\r\n" +
                "Upgrade: websocket\r\nConnection: Upgrade\r\nOrigin: http://127.0.0.1:${p.localPort}\r\n\r\n").toByteArray())
            val head = WebDesktop.readHead(s.getInputStream())!!
            assertTrue(head, head.startsWith("HTTP/1.1 101"))
            s.getOutputStream().write("ping-frame".toByteArray())
            val buf = ByteArray(10)
            var got = 0
            while (got < 10) got += s.getInputStream().read(buf, got, 10 - got)
            assertEquals("ping-frame", buf.decodeToString())
        }
    }

    @Test fun wrongPasswordShowsAPageInsteadOfALoginBox() = proxy(password = "wrong").use { p ->
        val cookie = signIn(p)
        val r = raw(p, "GET /vnc.html HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: $cookie\r\n\r\n")
        assertTrue(r.startsWith("HTTP/1.1 403"))
        assertFalse(r.contains("WWW-Authenticate"))
        assertTrue(r.contains("Wrong Web Desktop password"))
    }

    @Test fun anotherCertificateIsRefused() = proxy(pin = "AA:" + pin.substring(3)).use { p ->
        val cookie = signIn(p)
        heads.clear()
        val r = raw(p, "GET /vnc.html HTTP/1.1\r\nHost: 127.0.0.1:${p.localPort}\r\nCookie: $cookie\r\n\r\n")
        assertTrue(r.startsWith("HTTP/1.1 502"))
        assertTrue(r.contains("certificate changed"))
        assertTrue(heads.isEmpty())
    }

    @Test fun checkLoginAndFingerprint() {
        assertEquals(pin, WebDesktop.fetchFingerprint("127.0.0.1", port))
        WebDesktop.checkLogin("127.0.0.1", port, pin.lowercase().replace(":", ""), "desk", PASSWORD)
        assertNotNull(runCatching { WebDesktop.checkLogin("127.0.0.1", port, pin, "desk", "nope") }
            .exceptionOrNull() as? WebDesktopLoginException)
        assertNotNull(runCatching { WebDesktop.checkLogin("127.0.0.1", port, "00" + pin.drop(2), "desk", PASSWORD) }
            .exceptionOrNull() as? WebDesktopCertificateException)
    }

    @Test fun readsTheServerSettings() {
        val conf = WebDesktop.parseConf("# SyncNest\nDESKTOP_USER=my\nDISPLAY_NUM=1\nPORT=6443\nLISTEN=0.0.0.0\n")
        assertEquals("my", conf["DESKTOP_USER"])
        assertEquals("6443", conf["PORT"])
        assertEquals("https://[fd7a::1]:6080", WebDesktopInfo("fd7a::1", 6080, "my", null).address)
    }
}
