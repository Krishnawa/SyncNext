package com.homelab.tgsync.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.homelab.syncnest.ui.DownloadTarget
import com.homelab.syncnest.ui.FileManagerScreen
import com.homelab.syncnest.ui.UploadItem
import com.homelab.tgsync.core.RemoteEntry
import java.io.OutputStream

/** One picked file: its display name and size, read from Android's document provider. */
private fun describe(context: Context, uri: Uri): UploadItem {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            c.getString(0)?.let { name = it }
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    return UploadItem(name, size) {
        requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open $name" }
    }
}

/** Creates files in a folder the user picked. Android renames instead of replacing an existing file. */
private class TreeTarget(private val context: Context, private val tree: Uri) : DownloadTarget {
    override fun create(name: String): OutputStream? {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val doc = DocumentsContract.createDocument(context.contentResolver, parent, mime, name) ?: return null
        return context.contentResolver.openOutputStream(doc, "w")
    }
}

@Composable
fun FilesScreen(model: MainViewModel, modifier: Modifier, showMessage: (String) -> Unit) {
    val context = LocalContext.current
    val state = model.files
    if (!model.settings.hasCredentials || model.settings.trustedFingerprints.isEmpty()) {
        Card(modifier.padding(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Set up and test the server connection in Settings to browse its files.")
            }
        }
        return
    }
    var pending by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) state.upload(uris.map { describe(context, it) })
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null && pending.isNotEmpty()) state.download(pending, TreeTarget(context, tree))
        pending = emptyList()
    }

    FileManagerScreen(
        state,
        onUpload = { pickFiles.launch(arrayOf("*/*")) },
        onDownload = { entries ->
            pending = entries
            pickFolder.launch(null)
        },
        modifier = modifier,
        showMessage = { text ->
            state.message = null
            showMessage(text)
        }
    )
}
