package com.homelab.tgsync.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.homelab.tgsync.core.Endpoint
import com.homelab.tgsync.core.ServerConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM with a key that never leaves the Android Keystore. Same key alias as version 1. */
private object Vault {
    private const val ALIAS = "tgsync-credentials"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String? = runCatching {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()
}

enum class ConnectionMode(val label: String) { AUTO("Automatic"), LOCAL("Local only"), TAILSCALE("Tailscale only") }

/** Server and app settings. Keys written by version 1 keep their names so an update keeps them. */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun text(key: String, default: String) = prefs.getString(key, default) ?: default
    private fun put(key: String, value: String) = prefs.edit { putString(key, value) }
    private fun flag(key: String, default: Boolean) = prefs.getBoolean(key, default)
    private fun setFlag(key: String, value: Boolean) = prefs.edit { putBoolean(key, value) }

    /** Colour theme id from the shared theme list, or "system". */
    var theme: String
        get() = text("theme", "system")
        set(v) = put("theme", v)
    /** Folder the file manager opens first. */
    var filesStart: String
        get() = text("filesStart", "/srv/media")
        set(v) = put("filesStart", v.trim().ifEmpty { "/" })

    var serverName: String
        get() = text("serverName", "homelab")
        set(v) = put("serverName", v.trim())
    /** The local network address. Also identifies the server in the upload history. */
    var host: String
        get() = text("host", "192.168.1.200")
        set(v) = put("host", v.trim())
    var tailscaleHost: String
        get() = text("tailscaleHost", "100.119.122.92")
        set(v) = put("tailscaleHost", v.trim())
    var magicDnsHost: String
        get() = text("magicDnsHost", "")
        set(v) = put("magicDnsHost", v.trim())
    var connectionMode: ConnectionMode
        get() = ConnectionMode.entries.firstOrNull { it.name == text("connectionMode", "") } ?: ConnectionMode.AUTO
        set(v) = put("connectionMode", v.name)
    var port: Int
        get() = prefs.getInt("port", 22)
        set(v) = prefs.edit { putInt("port", v) }
    var username: String
        get() = text("username", "my")
        set(v) = put("username", v.trim())
    var useKey: Boolean
        get() = flag("useKey", false)
        set(v) = setFlag("useKey", v)

    private fun secret(key: String) = prefs.getString(key, null)?.let { Vault.decrypt(it) }.orEmpty()
    private fun setSecret(key: String, value: String) = prefs.edit {
        if (value.isEmpty()) remove(key) else putString(key, Vault.encrypt(value))
    }

    var password: String
        get() = secret("password")
        set(v) = setSecret("password", v)
    var privateKey: String
        get() = secret("privateKey")
        set(v) = setSecret("privateKey", v)
    var passphrase: String
        get() = secret("passphrase")
        set(v) = setSecret("passphrase", v)

    /** Removes what the retired server Web Desktop (version 2.3) saved: its password and certificate. */
    fun forgetWebDesktop() {
        if (prefs.contains("webDesktopPassword") || prefs.contains("webDesktopPin")) {
            prefs.edit { remove("webDesktopPassword"); remove("webDesktopPin") }
        }
    }

    /** Text size in the terminal. */
    var terminalFontSize: Float
        get() = prefs.getFloat("terminalFontSize", 13f)
        set(v) = prefs.edit { putFloat("terminalFontSize", v) }

    var notifyCompleted: Boolean
        get() = flag("notifyCompleted", true)
        set(v) = setFlag("notifyCompleted", v)
    var notifyFailed: Boolean
        get() = flag("notifyFailed", true)
        set(v) = setFlag("notifyFailed", v)

    /** Record a health reading every 15 minutes while the app is closed, for the history graphs. */
    var healthBackground: Boolean
        get() = flag("healthBackground", true)
        set(v) = setFlag("healthBackground", v)
    /** Seconds between readings while the health screen is open. */
    var healthInterval: Int
        get() = prefs.getInt("healthInterval", 5)
        set(v) = prefs.edit { putInt("healthInterval", v) }

    /** True once a login is saved and the server's key has been accepted. */
    val isConfigured: Boolean
        get() = hasCredentials && trustedFingerprints.isNotEmpty()

    /** Server keys the user accepted, including the one trusted in version 1. */
    val trustedFingerprints: Set<String>
        get() = prefs.getStringSet("trusted", emptySet()).orEmpty() +
            listOfNotNull(prefs.getString("fingerprint_$host:$port", null))

    fun trust(fingerprint: String) = prefs.edit { putStringSet("trusted", trustedFingerprints + fingerprint) }

    val hasCredentials: Boolean
        get() = prefs.contains(if (useKey) "privateKey" else "password")

    val endpoints: List<Endpoint>
        get() {
            val local = Endpoint("Local", host)
            val remote = listOf(Endpoint("Tailscale", tailscaleHost), Endpoint("MagicDNS", magicDnsHost))
            return when (connectionMode) {
                ConnectionMode.AUTO -> listOf(local) + remote
                ConnectionMode.LOCAL -> listOf(local)
                ConnectionMode.TAILSCALE -> remote
            }.filter { it.host.isNotBlank() }
        }

    fun serverConfig() = ServerConfig(
        endpoints = endpoints,
        port = port,
        username = username,
        password = if (useKey) null else password,
        privateKey = if (useKey) privateKey else null,
        passphrase = if (useKey) passphrase else null,
        trustedFingerprints = trustedFingerprints
    )

    /** History key for a server folder, in the same form version 1 used. */
    fun destinationKey(remoteDir: String) = "$username@$host:$port:${remoteDir.trimEnd('/')}"

    /** Version 1 kept a single set of sync options here; [Profiles] moves them into Movies. */
    val legacy: Legacy
        get() = Legacy(
            folderUri = prefs.getString("folderUri", null),
            remoteDir = prefs.getString("remoteDir", null),
            autoSync = flag("autoSync", true),
            intervalMinutes = prefs.getInt("intervalMinutes", 360),
            allowMobile = flag("allowMobile", false),
            paused = flag("paused", false)
        )

    data class Legacy(
        val folderUri: String?,
        val remoteDir: String?,
        val autoSync: Boolean,
        val intervalMinutes: Int,
        val allowMobile: Boolean,
        val paused: Boolean
    )

    companion object {
        /** True for addresses that are only reachable privately (LAN, Tailscale) and for host names. */
        fun isPrivateAddress(host: String): Boolean {
            val parts = host.trim().split('.').map { it.toIntOrNull() }
            if (parts.size != 4 || parts.any { it == null || it !in 0..255 }) return true
            val (a, b) = parts.map { it!! }
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
                (a == 100 && b in 64..127) || (a == 169 && b == 254)
        }
    }
}
