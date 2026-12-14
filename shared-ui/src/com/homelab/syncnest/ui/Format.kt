package com.homelab.syncnest.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale

object Fmt {
    fun bytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024 && unit < 4) {
            value /= 1024
            unit++
        }
        return String.format(Locale.getDefault(), if (value >= 100) "%.0f %s" else "%.1f %s", value,
            listOf("KB", "MB", "GB", "TB", "PB")[unit])
    }

    fun speed(bytesPerSecond: Double?): String = bytesPerSecond?.let { bytes(it.toLong()) + "/s" } ?: "—"

    fun number(value: Double, digits: Int = 0): String = String.format(Locale.getDefault(), "%.${digits}f", value)

    fun duration(seconds: Long?): String = when {
        seconds == null -> "—"
        seconds >= 86_400 -> "${seconds / 86_400} d ${seconds % 86_400 / 3600} h"
        seconds >= 3600 -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
        seconds >= 60 -> "${seconds / 60} min ${seconds % 60} s"
        else -> "$seconds s"
    }

    fun time(millis: Long): String =
        if (millis <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
}
