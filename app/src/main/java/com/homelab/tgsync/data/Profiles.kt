package com.homelab.tgsync.data

import android.content.Context
import androidx.core.content.edit
import com.homelab.tgsync.core.FileFilter
import com.homelab.tgsync.core.ModuleType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Optional folder layout on the server, built from file metadata. Source files are not touched. */
enum class Organize(val label: String) {
    KEEP("Keep folders"),
    ARTIST_ALBUM("Artist / Album"),
    GENRE_ARTIST_ALBUM("Genre / Artist / Album"),
    DATE("Year / Month");

    companion object {
        fun choicesFor(type: ModuleType) = when (type) {
            ModuleType.MUSIC -> listOf(KEEP, ARTIST_ALBUM, GENRE_ARTIST_ALBUM)
            ModuleType.PHOTOS -> listOf(KEEP, DATE)
            else -> emptyList()
        }
    }
}

/** Stored in [Profile.folderUri] to mean "every image Android knows about". */
const val ALL_PHOTOS = "mediastore:images"

data class Profile(
    val id: String,
    val type: ModuleType,
    val name: String,
    val remoteDir: String,
    val folderUri: String? = null,
    val enabled: Boolean = true,
    /** Custom folders only. Blank means every file. */
    val extensions: String = "",
    val recursive: Boolean = type.recursive,
    val organize: Organize = Organize.KEEP,
    val verify: Boolean = true,
    val skipDuplicates: Boolean = false,
    val autoSync: Boolean = true,
    val intervalMinutes: Int = 360,
    val allowMobile: Boolean = false,
    val paused: Boolean = false
) {
    val custom: Boolean get() = type == ModuleType.CUSTOM

    val filter: FileFilter
        get() = when {
            !custom -> FileFilter(type.extensions)
            extensions.isBlank() -> FileFilter(null)
            else -> FileFilter.parse(extensions)
        }

    val ready: Boolean get() = enabled && folderUri != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type.name).put("name", name).put("remoteDir", remoteDir)
        .put("folderUri", folderUri ?: JSONObject.NULL).put("enabled", enabled).put("extensions", extensions)
        .put("recursive", recursive).put("organize", organize.name).put("verify", verify)
        .put("skipDuplicates", skipDuplicates).put("autoSync", autoSync)
        .put("intervalMinutes", intervalMinutes).put("allowMobile", allowMobile).put("paused", paused)

    companion object {
        fun fromJson(o: JSONObject): Profile {
            val type = ModuleType.valueOf(o.getString("type"))
            return Profile(
                id = o.getString("id"),
                type = type,
                name = o.getString("name"),
                remoteDir = o.getString("remoteDir"),
                folderUri = if (o.isNull("folderUri")) null else o.getString("folderUri"),
                enabled = o.optBoolean("enabled", true),
                extensions = o.optString("extensions", ""),
                recursive = o.optBoolean("recursive", type.recursive),
                organize = Organize.entries.firstOrNull { it.name == o.optString("organize") } ?: Organize.KEEP,
                verify = o.optBoolean("verify", true),
                skipDuplicates = o.optBoolean("skipDuplicates", false),
                autoSync = o.optBoolean("autoSync", true),
                intervalMinutes = o.optInt("intervalMinutes", 360),
                allowMobile = o.optBoolean("allowMobile", false),
                paused = o.optBoolean("paused", false)
            )
        }
    }
}

class Profiles private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load(Settings(context)))
    val all = state.asStateFlow()

    private fun load(settings: Settings): List<Profile> {
        prefs.getString("profiles", null)?.let { stored ->
            val array = JSONArray(stored)
            return (0 until array.length()).map { Profile.fromJson(array.getJSONObject(it)) }
        }
        return defaults(settings.legacy).also { save(it) }
    }

    /** The built-in modules. Movies takes over everything configured in version 1. */
    private fun defaults(old: Settings.Legacy): List<Profile> =
        listOf(ModuleType.MOVIES, ModuleType.MUSIC, ModuleType.PHOTOS, ModuleType.DOCUMENTS).map { type ->
            val profile = Profile(type.name.lowercase(), type, type.label, type.defaultRemoteDir)
            if (type != ModuleType.MOVIES) profile else profile.copy(
                folderUri = old.folderUri,
                remoteDir = old.remoteDir ?: type.defaultRemoteDir,
                autoSync = old.autoSync,
                intervalMinutes = old.intervalMinutes,
                allowMobile = old.allowMobile,
                paused = old.paused
            )
        }

    private fun save(list: List<Profile>) {
        prefs.edit { putString("profiles", JSONArray(list.map { it.toJson() }).toString()) }
    }

    fun get(id: String): Profile? = state.value.firstOrNull { it.id == id }

    @Synchronized
    fun update(id: String, change: (Profile) -> Profile) {
        val list = state.value.map { if (it.id == id) change(it) else it }
        save(list)
        state.value = list
    }

    @Synchronized
    fun addCustom(name: String): Profile {
        val profile = Profile(
            "custom-${UUID.randomUUID()}", ModuleType.CUSTOM, name.trim(),
            ModuleType.CUSTOM.defaultRemoteDir + name.trim().replace('/', '_') + "/"
        )
        val list = state.value + profile
        save(list)
        state.value = list
        return profile
    }

    /** Removes the profile only. Files on the tablet and server stay. */
    @Synchronized
    fun remove(id: String) {
        val list = state.value.filterNot { it.id == id && it.custom }
        save(list)
        state.value = list
    }

    companion object {
        @Volatile private var instance: Profiles? = null
        fun get(context: Context): Profiles = instance ?: synchronized(this) {
            instance ?: Profiles(context.applicationContext).also { instance = it }
        }
    }
}
