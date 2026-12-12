package com.homelab.tgsync

import android.content.Context
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import com.homelab.tgsync.core.Endpoint
import com.homelab.tgsync.core.ServerConfig
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.data.ConnectionMode
import com.homelab.tgsync.data.Settings

/** The throwaway SSH server on the CI machine; the emulator reaches it at 10.0.2.2. */
object TestServer {
    private val args = InstrumentationRegistry.getArguments()
    private fun arg(name: String) = requireNotNull(args.getString(name)) { "Missing test argument $name" }

    val user get() = arg("sftpUser")
    val password get() = arg("sftpPassword")
    val fingerprint get() = arg("sftpFingerprint")
    val privateKey get() = String(Base64.decode(arg("sftpKey"), Base64.DEFAULT))
    const val HOST = "10.0.2.2"
    const val PORT = 2222
    const val ROOT = "/srv/synctest"

    fun config(vararg endpoints: Endpoint = arrayOf(Endpoint("Local", HOST))) = ServerConfig(
        endpoints.toList(), PORT, user, password = password, trustedFingerprints = setOf(fingerprint)
    )

    /** Saves the server in the app's own settings, encrypted password included. */
    fun configure(context: Context) = Settings(context).also {
        it.host = HOST
        it.tailscaleHost = ""
        it.connectionMode = ConnectionMode.AUTO
        it.port = PORT
        it.username = user
        it.useKey = false
        it.password = password
        it.trust(fingerprint)
    }

    fun size(path: String): Long? = SftpRemote.connect(config()).use { it.size(path) }
}
