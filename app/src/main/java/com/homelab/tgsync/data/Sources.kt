package com.homelab.tgsync.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.homelab.tgsync.core.SourceFile
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A file found on the tablet. Only ever opened for reading. */
class TabletFile(
    private val context: Context,
    val uri: Uri,
    override val name: String,
    override val size: Long,
    override val lastModified: Long,
    override val relativePath: String,
    private val organize: Organize,
    private val fromMediaStore: Boolean
) : SourceFile {

    private val readUri: Uri
        get() = if (fromMediaStore && Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(uri) else uri

    override fun open(offset: Long): InputStream {
        val descriptor = context.contentResolver.openFileDescriptor(readUri, "r")
            ?: throw IOException("Cannot open $name")
        val stream: FileInputStream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        stream.channel.position(offset)
        return stream
    }

    override fun refresh(): Pair<Long, Long>? = runCatching {
        val columns = if (fromMediaStore) {
            arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        } else {
            arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        }
        val scale = if (fromMediaStore) 1000 else 1
        context.contentResolver.query(uri, columns, null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) to it.getLong(1) * scale else null
        }
    }.getOrNull()

    private val target: String by lazy {
        when (organize) {
            Organize.KEEP -> relativePath
            Organize.DATE -> "${photoMonth()}/$name"
            Organize.ARTIST_ALBUM, Organize.GENRE_ARTIST_ALBUM -> "${musicFolders()}/$name"
        }
    }

    override fun targetPath(): String = target

    private fun photoMonth(): String {
        val taken = runCatching {
            open(0).use { ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) }
        }.getOrNull()
        // EXIF dates look like "2024:05:31 18:00:00".
        val match = taken?.let { Regex("""^(\d{4}):(\d{2}):""").find(it) }
        return if (match != null && match.groupValues[1] != "0000") {
            "${match.groupValues[1]}/${match.groupValues[2]}"
        } else {
            SimpleDateFormat("yyyy/MM", Locale.US).format(Date(lastModified))
        }
    }

    private fun musicFolders(): String {
        var artist: String? = null
        var album: String? = null
        var genre: String? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
        } catch (_: Exception) {
            // Unreadable tags: the file goes under "Unknown".
        } finally {
            retriever.release()
        }
        val folders = "${folderName(artist, "Unknown Artist")}/${folderName(album, "Unknown Album")}"
        return if (organize == Organize.GENRE_ARTIST_ALBUM) "${folderName(genre, "Unknown Genre")}/$folders" else folders
    }

    companion object {
        /** Makes a metadata value safe to use as one folder name. */
        fun folderName(value: String?, fallback: String): String =
            value.orEmpty().replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(80).trim().trim('.').trim()
                .ifEmpty { fallback }
    }
}

object Sources {
    /** Permissions needed to read every photo, including its location data. */
    val photoPermissions: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= 33 ->
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION)
            Build.VERSION.SDK_INT >= 29 ->
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun scan(context: Context, profile: Profile): List<TabletFile> {
        val folder = profile.folderUri ?: error("Choose a source folder for ${profile.name} first.")
        val files = if (folder == ALL_PHOTOS) scanMediaStore(context, profile) else scanFolder(context, profile, folder)
        return files.filter { profile.filter.accepts(it.name) }
    }

    private fun scanFolder(context: Context, profile: Profile, folderUri: String): List<TabletFile> {
        val tree = Uri.parse(folderUri)
        check(context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) {
            "Access to the ${profile.name} folder was lost. Choose the folder again."
        }
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE
        )
        val found = mutableListOf<TabletFile>()
        val waiting = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree) to ""))
        while (waiting.isNotEmpty()) {
            val (documentId, prefix) = waiting.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
            val cursor = context.contentResolver.query(children, columns, null, null, null)
                ?: error("The ${profile.name} folder could not be read.")
            cursor.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".") || '/' in name) continue
                    if (c.getString(4) == Document.MIME_TYPE_DIR) {
                        if (profile.recursive && prefix.count { it == '/' } < 20) {
                            waiting.add(c.getString(0) to "$prefix$name/")
                        }
                        continue
                    }
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    found += TabletFile(
                        context.applicationContext, uri, name, c.getLong(2), c.getLong(3),
                        prefix + name, profile.organize, fromMediaStore = false
                    )
                }
            }
        }
        return found
    }

    private fun scanMediaStore(context: Context, profile: Profile): List<TabletFile> {
        check(photoPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }) {
            "Allow access to all photos and their location data, so originals are uploaded unchanged."
        }
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION")
        val location = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            MediaStore.MediaColumns.DATA
        }
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, location
        )
        val root = Environment.getExternalStorageDirectory().path + "/"
        val cursor = context.contentResolver.query(collection, columns, null, null, null)
            ?: error("The photo library could not be read.")
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if ('/' in name) continue
                    val path = c.getString(4).orEmpty()
                    val directory = if (Build.VERSION.SDK_INT >= 29) path else {
                        path.substringBeforeLast('/', "").removePrefix(root.trimEnd('/')).trimStart('/')
                    }
                    val parts = directory.split('/').filter { it.isNotEmpty() }
                    if (parts.any { it.startsWith(".") }) continue
                    add(
                        TabletFile(
                            context.applicationContext, ContentUris.withAppendedId(collection, c.getLong(0)),
                            name, c.getLong(2), c.getLong(3) * 1000,
                            (parts + name).joinToString("/"), profile.organize, fromMediaStore = true
                        )
                    )
                }
            }
        }
    }

    /** A small preview, or null when one cannot be made. */
    fun thumbnail(context: Context, uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            context.contentResolver.loadThumbnail(uri, Size(240, 240), null)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 240 && bounds.outHeight / (sample * 2) >= 240) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    }.getOrNull()
}
