package com.homelab.tgsync.core

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The SyncNest Web Desktop installed on the server (server/web-desktop/syncnest-desktop.sh). */
data class WebDesktopInfo(
    /** The server address that answered over SSH; the desktop is on the same machine. */
    val host: String,
    val port: Int,
    /** The account the desktop runs as, which is also its login name. */
    val user: String,
    /** SHA-256 of the desktop's HTTPS certificate, read over SSH. Null if this account cannot read it. */
    val certSha256: String?
) {
    val address: String get() = "https://${hostForUrl(host)}:$port"
}

/** The Web Desktop answered, but not with the certificate that was pinned. */
class WebDesktopCertificateException(val actual: String) :
    IOException("The Web Desktop's certificate changed. If you reinstalled it, check the new one and trust it again.")

/** Sign-in to the Web Desktop was refused. */
class WebDesktopLoginException : IOException(
    "Wrong Web Desktop password. On the server, \"sudo syncnest-desktop password\" makes a new one."
)

private fun hostForUrl(host: String) = if (':' in host && !host.startsWith("[")) "[$host]" else host

object WebDesktop {
    const val CONF = "/etc/syncnest-desktop/desktop.conf"
    const val CERT = "/etc/syncnest-desktop/tls/cert.pem"

    /** The noVNC page with the same options as the server's own start page. */
    const val START_PAGE =
        "/vnc.html?autoconnect=1&resize=remote&reconnect=1&reconnect_delay=2000&path=websockify"

    /** Reads the desktop's settings over SSH. Null when the Web Desktop is not installed. */
    fun probe(remote: SftpRemote): WebDesktopInfo? {
        if (!remote.exists(CONF)) return null
        val conf = parseConf(remote.openRead(CONF).use { it.readBytes().toString(Charsets.UTF_8) })
        val port = conf["PORT"]?.toIntOrNull() ?: 6080
        val user = conf["DESKTOP_USER"].orEmpty()
        val pin = runCatching {
            remote.openRead(CERT).use { certificateSha256(it.readBytes()) }
        }.getOrNull()
        return WebDesktopInfo(remote.endpoint.host, port, user, pin)
    }

    internal fun parseConf(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { line ->
            val (k, v) = line.split('=', limit = 2)
            k.trim() to v.trim().removeSurrounding("\"").removeSurrounding("'")
        }

    /** SHA-256 of a certificate in PEM or DER form, as colon-separated upper-case hex. */
    fun certificateSha256(bytes: ByteArray): String {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
        return sha256Of(cert)
    }

    fun sha256Of(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    internal fun sameFingerprint(a: String, b: String) =
        a.replace(":", "").equals(b.replace(":", ""), ignoreCase = true)

    /** Connects without trusting anything and returns the certificate's fingerprint, for the user to check. */
    fun fetchFingerprint(host: String, port: Int, timeoutMs: Int = 10_000): String {
        var seen: String? = null
        try {
            openTls(host, port, timeoutMs) { seen = it; true }.close()
        } catch (e: IOException) {
            if (seen == null) throw e
        }
        return seen ?: throw IOException("The Web Desktop did not send a certificate.")
    }

    /**
     * Opens a TLS connection that only accepts a certificate for which [accept] returns true.
     * The certificate is pinned, so the host name is not checked against it.
     */
    internal fun openTls(host: String, port: Int, timeoutMs: Int, accept: (String) -> Boolean): SSLSocket {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                throw CertificateException("not a server")
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
                val actual = sha256Of(leaf)
                if (!accept(actual)) throw CertificateException("pin mismatch").apply {
                    initCause(WebDesktopCertificateException(actual))
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.soTimeout = timeoutMs
            val tls = context.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.startHandshake()
            return tls
        } catch (e: Exception) {
            runCatching { raw.close() }
            val pin = generateSequence(e as Throwable) { it.cause }.filterIsInstance<WebDesktopCertificateException>().firstOrNull()
            throw pin ?: e
        }
    }

    /**
     * Checks the password with one request. Throws [WebDesktopLoginException] when it is refused,
     * [WebDesktopCertificateException] when the certificate is not the pinned one.
     */
    fun checkLogin(host: String, port: Int, pin: String, user: String, password: String, timeoutMs: Int = 10_000) {
        openTls(host, port, timeoutMs) { sameFingerprint(it, pin) }.use { s ->
            val auth = Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
            s.outputStream.write(
                ("HEAD /vnc.html HTTP/1.1\r\nHost: ${hostForUrl(host)}:$port\r\nAuthorization: Basic $auth\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
            )
            s.outputStream.flush()
            val status = readHead(s.inputStream)?.lineSequence()?.firstOrNull()?.split(' ')?.getOrNull(1)
            when (status) {
                "401", "403" -> throw WebDesktopLoginException()
                null -> throw IOException("The Web Desktop did not answer.")
            }
        }
    }

    /** Reads an HTTP head up to the blank line. Null if the stream ends first. */
    internal fun readHead(input: InputStream, limit: Int = 64 * 1024): String? {
        val out = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) return out.toString(Charsets.ISO_8859_1.name())
            if (out.size() > limit) throw IOException("HTTP header too large")
        }
    }
}

/**
 * Lets a browser on this device use the Web Desktop without a certificate warning or a login box:
 * listens on 127.0.0.1 only, checks the server's pinned certificate, and adds the login to each
 * request. Only the page opened from [url] gets in: it receives a random cookie, every other request
 * needs it, and requests for another host name or from another site are refused.
 */
class WebDesktopProxy(
    private val host: String,
    private val port: Int,
    private val pin: String,
    user: String,
    password: String,
    private val timeoutMs: Int = 15_000,
    /** Diagnostics: one line per request, never the login or the cookie. */
    private val log: (String) -> Unit = {}
) : Closeable {
    private val random = SecureRandom()
    private fun token() = ByteArray(24).also { random.nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private val auth = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
    private val cookie = token()
    @Volatile private var entryKey: String? = token()
    // Explicitly IPv4: on Android getLoopbackAddress() is ::1, and the page is opened at 127.0.0.1.
    private val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val closed = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "web-desktop-proxy").apply { isDaemon = true } }

    val localPort: Int = server.localPort
    private val origin = "http://127.0.0.1:$localPort"

    /** Open this once; it signs the browser in and shows the desktop. */
    val url: String get() = "$origin/syncnest-open?k=$entryKey"

    /** A fresh sign-in link, for opening the desktop in another browser window. */
    fun newUrl(): String {
        entryKey = token()
        return url
    }

    @Volatile var lastError: String? = null
        private set

    init {
        pool.execute {
            while (!closed.get()) {
                val client = try { server.accept() } catch (e: IOException) { break }
                pool.execute { serve(client) }
            }
        }
    }

    val isOpen: Boolean get() = !closed.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        pool.shutdownNow()
    }

    private fun serve(client: Socket) {
        client.use {
            try {
                client.soTimeout = 0
                val input = client.getInputStream()
                val output = client.getOutputStream()
                val head = WebDesktop.readHead(input) ?: return
                val lines = head.trimEnd().split("\r\n")
                val requestLine = lines.first()
                val parts = requestLine.split(' ')
                if (parts.size < 3) return reply(output, 400, "Bad request")
                val target = parts[1]
                log("${parts[0]} ${target.substringBefore('?')}")
                val headers = lines.drop(1).mapNotNull { line ->
                    val i = line.indexOf(':')
                    if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
                }
                fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second

                val hostHeader = header("Host").orEmpty()
                if (hostHeader != "127.0.0.1:$localPort" && hostHeader != "localhost:$localPort") {
                    return reply(output, 403, "Open the Web Desktop from SyncNest.")
                }
                val cookies = headers.filter { it.first.equals("Cookie", true) }
                    .flatMap { it.second.split(';') }.map { it.trim() }
                val signedIn = cookies.any { it.startsWith("syncnest=") && constantEquals(it.removePrefix("syncnest="), cookie) }
                if (target.startsWith("/syncnest-open")) {
                    val key = target.substringAfter("k=", "").substringBefore('&')
                    val expected = entryKey
                    val keyOk = expected != null && constantEquals(key, expected)
                    // A page reload (for example after the screen rotates) comes back with the cookie.
                    if (!keyOk && !signedIn) {
                        return reply(output, 403, "This link was already used. Open the Web Desktop from SyncNest again.")
                    }
                    if (keyOk) entryKey = null
                    output.write(
                        ("HTTP/1.1 303 See Other\r\nLocation: ${WebDesktop.START_PAGE}\r\n" +
                            "Set-Cookie: syncnest=$cookie; Path=/; HttpOnly; SameSite=Strict\r\n" +
                            "Cache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .toByteArray(Charsets.ISO_8859_1)
                    )
                    output.flush()
                    return
                }
                if (!signedIn) return reply(output, 403, "Open the Web Desktop from SyncNest.")
                val upgrade = header("Upgrade")?.equals("websocket", true) == true
                val from = header("Origin")
                if (from != null && from != origin && from != "http://localhost:$localPort") {
                    return reply(output, 403, "Refused a request from another site.")
                }

                val upstream = try {
                    WebDesktop.openTls(host, port, timeoutMs) { WebDesktop.sameFingerprint(it, pin) }
                } catch (e: WebDesktopCertificateException) {
                    lastError = e.message
                    return reply(output, 502, e.message!!)
                } catch (e: IOException) {
                    lastError = describeError(e)
                    log("upstream failed: $lastError")
                    return reply(output, 502, "Could not reach the Web Desktop: ${describeError(e)}")
                }
                upstream.use {
                    upstream.soTimeout = 0
                    val skip = setOf("host", "authorization", "cookie", "connection", "keep-alive", "origin",
                        "proxy-connection", "proxy-authorization", "referer")
                    val out = StringBuilder()
                    out.append(requestLine).append("\r\n")
                    out.append("Host: ").append(hostForUrl(host)).append(':').append(port).append("\r\n")
                    out.append("Authorization: ").append(auth).append("\r\n")
                    if (from != null) out.append("Origin: https://").append(hostForUrl(host)).append(':').append(port).append("\r\n")
                    out.append("Connection: ").append(if (upgrade) "Upgrade" else "close").append("\r\n")
                    for ((k, v) in headers) if (k.lowercase() !in skip) out.append(k).append(": ").append(v).append("\r\n")
                    out.append("\r\n")
                    val up = upstream.outputStream
                    up.write(out.toString().toByteArray(Charsets.ISO_8859_1))
                    up.flush()

                    val upIn = upstream.inputStream
                    val responseHead = WebDesktop.readHead(upIn) ?: return
                    val status = responseHead.substringBefore("\r\n").split(' ').getOrNull(1)
                    log("${target.substringBefore('?')} -> $status")
                    if (status == "401") {
                        lastError = WebDesktopLoginException().message
                        return reply(output, 403, lastError!!)
                    }
                    // Each request gets its own connection to the server, so tell the browser not to reuse this one.
                    val forwarded = if (upgrade) responseHead else {
                        val kept = responseHead.trimEnd().split("\r\n").filterNot {
                            val name = it.substringBefore(':').trim().lowercase()
                            name == "connection" || name == "keep-alive"
                        }
                        (kept + "Connection: close").joinToString("\r\n") + "\r\n\r\n"
                    }
                    output.write(forwarded.toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                    // Browser to server in the background, server to browser here, until either side ends.
                    val toServer = pool.submit { pipe(input, up); runCatching { upstream.shutdownOutput() } }
                    pipe(upIn, output)
                    toServer.cancel(true)
                }
            } catch (e: IOException) {
                // The browser or the server went away; nothing to report.
            }
        }
    }

    private fun pipe(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                to.write(buffer, 0, n)
                to.flush()
            }
        } catch (e: SocketException) {
        } catch (e: IOException) {
        }
    }

    private fun reply(output: OutputStream, code: Int, text: String) {
        val reason = when (code) { 400 -> "Bad Request"; 403 -> "Forbidden"; else -> "Bad Gateway" }
        val safe = text.replace("&", "&amp;").replace("<", "&lt;")
        val body = ("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" " +
            "content=\"width=device-width\"><title>SyncNest Web Desktop</title></head>" +
            "<body style=\"font-family:sans-serif;background:#1e1e2e;color:#cdd6f4;padding:2em\">" +
            "<h2>SyncNest Web Desktop</h2><p>$safe</p></body></html>").toByteArray(Charsets.UTF_8)
        output.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        )
        output.write(body)
        output.flush()
    }

    private fun constantEquals(a: String, b: String) =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
