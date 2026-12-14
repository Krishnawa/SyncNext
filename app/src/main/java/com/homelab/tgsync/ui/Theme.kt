package com.homelab.tgsync.ui

import com.homelab.tgsync.R
import com.homelab.tgsync.core.ModuleType

fun moduleIcon(type: ModuleType): Int = when (type) {
    ModuleType.MOVIES -> R.drawable.ic_movie
    ModuleType.MUSIC -> R.drawable.ic_music
    ModuleType.PHOTOS -> R.drawable.ic_photo
    ModuleType.DOCUMENTS -> R.drawable.ic_document
    ModuleType.CUSTOM, ModuleType.BACKUP -> R.drawable.ic_folder
}
