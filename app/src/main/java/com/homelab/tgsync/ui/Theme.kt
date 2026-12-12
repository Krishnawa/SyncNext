package com.homelab.tgsync.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.homelab.tgsync.R
import com.homelab.tgsync.core.ModuleType

private val light = lightColorScheme(
    primary = Color(0xFF1F4FD8), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF), onPrimaryContainer = Color(0xFF001552),
    secondary = Color(0xFF00696E), secondaryContainer = Color(0xFFCCE8EA), onSecondaryContainer = Color(0xFF002021),
    background = Color(0xFFF7F8FC), surface = Color(0xFFF7F8FC),
    surfaceContainer = Color(0xFFEDEFF7), surfaceContainerHighest = Color(0xFFFFFFFF)
)

private val dark = darkColorScheme(
    primary = Color(0xFFB6C4FF), onPrimary = Color(0xFF00257E),
    primaryContainer = Color(0xFF0037B0), onPrimaryContainer = Color(0xFFDCE4FF),
    secondary = Color(0xFF80D4DA), secondaryContainer = Color(0xFF004F53), onSecondaryContainer = Color(0xFFCCE8EA),
    background = Color(0xFF11131A), surface = Color(0xFF11131A),
    surfaceContainer = Color(0xFF1D1F27), surfaceContainerHighest = Color(0xFF262932)
)

@Composable
fun SyncNestTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

fun moduleIcon(type: ModuleType): Int = when (type) {
    ModuleType.MOVIES -> R.drawable.ic_movie
    ModuleType.MUSIC -> R.drawable.ic_music
    ModuleType.PHOTOS -> R.drawable.ic_photo
    ModuleType.DOCUMENTS -> R.drawable.ic_document
    ModuleType.CUSTOM, ModuleType.BACKUP -> R.drawable.ic_folder
}
