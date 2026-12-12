package com.homelab.tgsync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.homelab.tgsync.core.HistoryRecord
import com.homelab.tgsync.core.Status
import com.homelab.tgsync.data.HistoryDatabase
import com.homelab.tgsync.data.ModuleHistory
import com.homelab.tgsync.data.Organize
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.data.TabletFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DataTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun versionOneHistoryMigratesToRoom() {
        val name = "migration-test.db"
        context.deleteDatabase(name)
        context.getDatabasePath(name).parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            db.execSQL(
                "CREATE TABLE history (destination TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, " +
                    "status TEXT NOT NULL, message TEXT NOT NULL, time INTEGER NOT NULL, " +
                    "PRIMARY KEY (destination, name, size))"
            )
            db.execSQL("INSERT INTO history VALUES ('my@h:22:/srv/media/Movies','a.mkv',5,'UPLOADED','Uploaded',1)")
            db.version = 1
        }
        val database = HistoryDatabase.open(context, name)
        try {
            val dao = database.dao()
            val row = dao.find("my@h:22:/srv/media/Movies", "a.mkv", 5)
            assertNotNull(row)
            assertEquals("movies", row!!.moduleId)
            assertEquals(0L, row.mtime)
            val history = ModuleHistory(dao, "music")
            history.add(HistoryRecord("d", "s.flac", 9, 7, "abc", Status.UPLOADED, "Uploaded"))
            assertTrue(history.hasContent("d", "abc"))
            assertEquals(7L, history.find("d", "s.flac", 9)!!.modified)
            assertNull(history.find("d", "s.flac", 10))
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun passwordIsEncryptedByTheKeystore() {
        val settings = Settings(context)
        settings.passphrase = "correct horse"
        assertEquals("correct horse", Settings(context).passphrase)
        val stored = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("passphrase", "")!!
        assertFalse(stored.contains("correct"))
        settings.passphrase = ""
    }

    private fun tabletFile(file: File, organize: Organize) = TabletFile(
        context, Uri.fromFile(file), file.name, file.length(), 1_700_000_000_000, file.name, organize, false
    )

    @Test fun photosAreFiledByExifDateWithoutChangingThem() {
        val file = File(context.cacheDir, "shot.jpg")
        file.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2021:03:04 05:06:07")
            saveAttributes()
        }
        val before = file.readBytes()
        assertEquals("2021/03/shot.jpg", tabletFile(file, Organize.DATE).targetPath())
        assertTrue(before.contentEquals(file.readBytes()))
        assertEquals("shot.jpg", tabletFile(file, Organize.KEEP).targetPath())
    }

    @Test fun untaggedMusicAndUnsafeTagsStayInsideTheFolder() {
        val file = File(context.cacheDir, "song.mp3").apply { writeBytes(ByteArray(100)) }
        assertEquals("Unknown Artist/Unknown Album/song.mp3", tabletFile(file, Organize.ARTIST_ALBUM).targetPath())
        assertEquals("AC_DC", TabletFile.folderName("AC/DC", "x"))
        assertEquals("x", TabletFile.folderName("..", "x"))
        assertFalse(TabletFile.folderName("../../etc", "x").contains('/'))
    }
}
