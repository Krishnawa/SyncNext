package com.homelab.syncnest.desktop

import com.github.javakeyring.Keyring
import com.homelab.tgsync.core.HistoryRecord
import com.homelab.tgsync.core.HistoryStore
import com.homelab.tgsync.core.ModuleType
import com.homelab.tgsync.core.Prior
import com.homelab.tgsync.core.Status
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import java.util.UUID

data class SyncFolder(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: ModuleType,
    val localPath: String,
    val remoteDir: String,
    /** Comma separated; empty means every file. */
    val extensions: String,
    val recursive: Boolean,
    val enabled: Boolean = true,
    val verifyChecksum: Boolean = true
)

data class Config(
    val serverName: String = "Home server",
    val host: String = "",
    val tailscaleHost: String = "",
    val port: Int = 22,
    val username: String = "",
    val useKey: Boolean = false,
    val keyPath: String = "",
    val trusted: Set<String> = emptySet(),
    val theme: String = "system",
    val folders: List<SyncFolder> = emptyList(),
    /** 0 means off. Runs while the app is open or in the tray. */
    val autoSyncMinutes: Int = 0,
    val syncOnStart: Boolean = false,
    val healthSeconds: Int = 5,
    val filesStart: String = "/srv/media"
)

/** Where SyncNest keeps its settings on this computer. */
object Paths {
    val dir: File by lazy {
        val windows = System.getProperty("os.name").lowercase().contains("win")
        val base = when {
            windows -> System.getenv("APPDATA")?.let { File(it, "SyncNest") }
            else -> (System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let { File(it) }
                ?: File(System.getProperty("user.home"), ".config")).let { File(it, "syncnest") }
        } ?: File(System.getProperty("user.home"), ".syncnest")
        base.apply { mkdirs() }
    }
}

private fun privateFile(file: File) {
    runCatching {
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
    }
}

class Store {
    private val configFile = File(Paths.dir, "config.json")

    fun load(): Config {
        if (!configFile.exists()) return Config()
        return runCatching {
            val o = JSONObject(configFile.readText())
            Config(
                serverName = o.optString("serverName", "Home server"),
                host = o.optString("host"),
                tailscaleHost = o.optString("tailscaleHost"),
                port = o.optInt("port", 22),
                username = o.optString("username"),
                useKey = o.optBoolean("useKey"),
                keyPath = o.optString("keyPath"),
                trusted = o.optJSONArray("trusted")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet(),
                theme = o.optString("theme", "system"),
                folders = o.optJSONArray("folders")?.let { a ->
                    (0 until a.length()).map { i ->
                        val f = a.getJSONObject(i)
                        SyncFolder(
                            f.getString("id"), f.getString("name"),
                            runCatching { ModuleType.valueOf(f.getString("type")) }.getOrDefault(ModuleType.CUSTOM),
                            f.getString("localPath"), f.getString("remoteDir"), f.optString("extensions"),
                            f.optBoolean("recursive", true), f.optBoolean("enabled", true), f.optBoolean("verifyChecksum", true)
                        )
                    }
                } ?: emptyList(),
                autoSyncMinutes = o.optInt("autoSyncMinutes", 0),
                syncOnStart = o.optBoolean("syncOnStart", false),
                healthSeconds = o.optInt("healthSeconds", 5),
                filesStart = o.optString("filesStart", "/srv/media")
            )
        }.getOrDefault(Config())
    }

    fun save(c: Config) {
        val o = JSONObject()
            .put("serverName", c.serverName).put("host", c.host).put("tailscaleHost", c.tailscaleHost)
            .put("port", c.port).put("username", c.username).put("useKey", c.useKey).put("keyPath", c.keyPath)
            .put("trusted", JSONArray(c.trusted.toList())).put("theme", c.theme)
            .put("autoSyncMinutes", c.autoSyncMinutes).put("syncOnStart", c.syncOnStart)
            .put("healthSeconds", c.healthSeconds).put("filesStart", c.filesStart)
            .put("folders", JSONArray(c.folders.map { f ->
                JSONObject().put("id", f.id).put("name", f.name).put("type", f.type.name).put("localPath", f.localPath)
                    .put("remoteDir", f.remoteDir).put("extensions", f.extensions).put("recursive", f.recursive)
                    .put("enabled", f.enabled).put("verifyChecksum", f.verifyChecksum)
            }))
        val temp = File(Paths.dir, "config.json.tmp")
        temp.writeText(o.toString(2))
        privateFile(temp)
        Files.move(temp.toPath(), configFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

/**
 * Passwords go to the operating system's keyring (Windows Credential Manager, or the Secret
 * Service on Linux: GNOME Keyring / KWallet). Without one, they go to a file only this user can read.
 */
object Secrets {
    private const val SERVICE = "SyncNest"
    private val file = File(Paths.dir, "secrets.properties")

    private val keyring: Keyring? by lazy { runCatching { Keyring.create() }.getOrNull() }

    /** Where secrets actually live, for the settings screen. */
    var where by mutableStateOf("not saved yet")
        private set

    fun get(name: String): String? {
        keyring?.let { k ->
            runCatching { k.getPassword(SERVICE, name) }.getOrNull()?.let {
                where = "the system keyring"
                return it
            }
        }
        if (!file.exists()) return null
        return Properties().apply { file.inputStream().use { load(it) } }.getProperty(name)?.also {
            where = "a private file in ${Paths.dir}"
        }
    }

    fun set(name: String, value: String?) {
        val k = keyring
        if (k != null) {
            val ok = runCatching {
                if (value.isNullOrEmpty()) runCatching { k.deletePassword(SERVICE, name) } else k.setPassword(SERVICE, name, value)
            }.isSuccess
            if (ok) {
                where = "the system keyring"
                removeFromFile(name)
                return
            }
        }
        val props = Properties()
        if (file.exists()) file.inputStream().use { props.load(it) }
        if (value.isNullOrEmpty()) props.remove(name) else props.setProperty(name, value)
        file.outputStream().use { props.store(it, "SyncNest secrets. Readable only by your user account.") }
        privateFile(file)
        where = "a private file in ${Paths.dir}"
    }

    private fun removeFromFile(name: String) {
        if (!file.exists()) return
        val props = Properties().apply { file.inputStream().use { load(it) } }
        if (props.remove(name) != null) file.outputStream().use { props.store(it, null) }
    }
}

/** Upload history, kept as one JSON object per line. */
class FileHistory : HistoryStore {
    private val file = File(Paths.dir, "history.jsonl")
    private val records = LinkedHashMap<String, HistoryRecord>()
    private val log = ArrayList<Pair<Long, HistoryRecord>>()
    var onChange: () -> Unit = {}

    init {
        if (file.exists()) {
            file.forEachLine { line ->
                runCatching {
                    val o = JSONObject(line)
                    val r = HistoryRecord(
                        o.getString("d"), o.getString("p"), o.getLong("s"), o.getLong("m"), o.optString("h"),
                        Status.valueOf(o.getString("st")), o.optString("msg")
                    )
                    records[key(r.destination, r.path, r.size)] = r
                    log += o.optLong("t") to r
                }
            }
        }
    }

    private fun key(d: String, p: String, s: Long) = "$d|$p|$s"

    @Synchronized
    override fun find(destination: String, path: String, size: Long): Prior? =
        records[key(destination, path, size)]?.takeIf { it.status.done }?.let { Prior(it.modified, it.sha256) }

    @Synchronized
    override fun hasContent(destination: String, sha256: String): Boolean =
        sha256.isNotEmpty() && records.values.any { it.destination == destination && it.sha256 == sha256 && it.status.done }

    @Synchronized
    override fun add(record: HistoryRecord) {
        val now = System.currentTimeMillis()
        val existing = records[key(record.destination, record.path, record.size)]
        // A failure never hides an earlier success.
        if (existing == null || !existing.status.done || record.status.done) {
            records[key(record.destination, record.path, record.size)] = record
        }
        log += now to record
        file.appendText(
            JSONObject().put("t", now).put("d", record.destination).put("p", record.path).put("s", record.size)
                .put("m", record.modified).put("h", record.sha256).put("st", record.status.name)
                .put("msg", record.message).toString() + "\n"
        )
        onChange()
    }

    @Synchronized
    fun recent(limit: Int = 500): List<Pair<Long, HistoryRecord>> = log.takeLast(limit).reversed()

    @Synchronized
    fun clear() {
        records.clear()
        log.clear()
        file.delete()
        onChange()
    }
}
