package com.homelab.tgsync.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.homelab.tgsync.core.ServerConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM with a key that never leaves the Android Keystore. */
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

class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun text(key: String, default: String) = prefs.getString(key, default) ?: default
    private fun put(key: String, value: String) = prefs.edit { putString(key, value) }

    var host: String
        get() = text("host", "192.168.1.200")
        set(v) = put("host", v.trim())
    var port: Int
        get() = prefs.getInt("port", 22)
        set(v) = prefs.edit { putInt("port", v) }
    var username: String
        get() = text("username", "my")
        set(v) = put("username", v.trim())
    var remoteDir: String
        get() = text("remoteDir", "/srv/media/Movies/")
        set(v) = put("remoteDir", v.trim())
    var useKey: Boolean
        get() = prefs.getBoolean("useKey", false)
        set(v) = prefs.edit { putBoolean("useKey", v) }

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

    var folderUri: String?
        get() = prefs.getString("folderUri", null)
        set(v) = prefs.edit { putString("folderUri", v) }
    var autoSync: Boolean
        get() = prefs.getBoolean("autoSync", true)
        set(v) = prefs.edit { putBoolean("autoSync", v) }
    var intervalMinutes: Int
        get() = prefs.getInt("intervalMinutes", 360)
        set(v) = prefs.edit { putInt("intervalMinutes", v) }
    var allowMobile: Boolean
        get() = prefs.getBoolean("allowMobile", false)
        set(v) = prefs.edit { putBoolean("allowMobile", v) }
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(v) = prefs.edit { putBoolean("paused", v) }

    /** Trust is remembered per server address. */
    var trustedFingerprint: String?
        get() = prefs.getString("fingerprint_$host:$port", null)
        set(v) = prefs.edit { putString("fingerprint_$host:$port", v) }

    val hasCredentials: Boolean
        get() = prefs.contains(if (useKey) "privateKey" else "password")

    fun serverConfig() = ServerConfig(
        host = host,
        port = port,
        username = username,
        remoteDir = remoteDir,
        password = if (useKey) null else password,
        privateKey = if (useKey) privateKey else null,
        passphrase = if (useKey) passphrase else null,
        trustedFingerprint = trustedFingerprint
    )
}
