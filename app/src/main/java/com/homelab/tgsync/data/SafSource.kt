package com.homelab.tgsync.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.homelab.tgsync.core.SourceFile
import com.homelab.tgsync.core.VideoFilter
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

private class SafFile(
    private val context: Context,
    private val uri: Uri,
    override val name: String,
    override val size: Long,
    override val lastModified: Long
) : SourceFile {

    override fun open(offset: Long): InputStream {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open $name")
        val stream: FileInputStream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        stream.channel.position(offset)
        return stream
    }

    override fun refresh(): Pair<Long, Long>? = runCatching {
        context.contentResolver.query(
            uri, arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null
        )?.use { if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else null }
    }.getOrNull()
}

/** Videos directly inside the folder the user picked. Read access only. */
fun scanFolder(context: Context, folderUri: String): List<SourceFile> {
    val tree = Uri.parse(folderUri)
    check(context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) {
        "Access to the source folder was lost. Choose the folder again in Settings."
    }
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val columns = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE
    )
    val cursor = context.contentResolver.query(children, columns, null, null, null)
        ?: error("The source folder could not be read.")
    return cursor.use { c ->
        buildList {
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (c.getString(4) == Document.MIME_TYPE_DIR || !VideoFilter.isVideo(name)) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                add(SafFile(context.applicationContext, uri, name, c.getLong(2), c.getLong(3)))
            }
        }
    }
}
