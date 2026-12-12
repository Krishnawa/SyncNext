package com.homelab.tgsync

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.homelab.tgsync.core.Endpoint
import com.homelab.tgsync.core.FileFilter
import com.homelab.tgsync.core.ModuleType
import com.homelab.tgsync.core.ServerConfig
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.data.ALL_PHOTOS
import com.homelab.tgsync.data.HistoryDatabase
import com.homelab.tgsync.data.Profiles
import com.homelab.tgsync.data.Sources
import com.homelab.tgsync.sync.Scheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(*Sources.photoPermissions, Manifest.permission.POST_NOTIFICATIONS)

    /** The SSH library and Ed25519 keys on Android itself, with fallback past a dead address. */
    @Test fun connectsFromAndroidWithPasswordAndKeyAndFallsBack() {
        SftpRemote.connect(TestServer.config()).use { assertNotNull(it.volume(TestServer.ROOT)) }
        val withKey = ServerConfig(
            listOf(Endpoint("Local", "10.255.255.1"), Endpoint("Tailscale", TestServer.HOST)),
            TestServer.PORT, TestServer.user, privateKey = TestServer.privateKey,
            trustedFingerprints = setOf(TestServer.fingerprint)
        )
        SftpRemote.connect(withKey).use { assertEquals("Tailscale", it.endpoint.label) }
    }

    /** MediaStore source, queue, background worker, foreground service, checksum and Room together. */
    @Test fun photosModuleSyncsThroughTheBackgroundWorker() {
        val name = "syncnest-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SyncNestTest")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        TestServer.configure(context)
        val profiles = Profiles.get(context)
        profiles.update(ModuleType.PHOTOS.name.lowercase()) {
            it.copy(folderUri = ALL_PHOTOS, remoteDir = "${TestServer.ROOT}/Photos/", autoSync = false, paused = false)
        }
        val profile = profiles.get("photos")!!
        assertTrue(Sources.scan(context, profile).any { it.relativePath == "Pictures/SyncNestTest/$name" })
        assertTrue(FileFilter(ModuleType.PHOTOS.extensions).accepts(name))

        Thread.sleep(65_000) // Files changed within the last minute are deliberately left alone.
        Scheduler.syncNow(context, profile.id)
        val dao = HistoryDatabase.get(context).dao()
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            val row = runBlocking { dao.recent(100).first() }.firstOrNull { it.name.endsWith(name) }
            if (row != null) {
                assertEquals(row.message, "UPLOADED", row.status)
                assertEquals(64, row.sha256.length)
                assertEquals(row.size, TestServer.size("${TestServer.ROOT}/Photos/Pictures/SyncNestTest/$name"))
                return
            }
            Thread.sleep(1_000)
        }
        fail("The background sync did not record $name")
    }
}
