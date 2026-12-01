package com.ticwatch.recorder.util

import java.util.Locale

/** Pure formatting helpers for durations and file sizes. */
object Formatters {

    /** 65000 -> "01:05"; 3661000 -> "1:01:01". Hours shown only when non-zero. */
    fun elapsed(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    /** Fixed-width variant always showing hours: 3661000 -> "1:01:01", 65000 -> "0:01:05". */
    fun elapsedWithHours(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    }

    /** 500 -> "500 B"; 2048 -> "2.0 KB"; 1572864 -> "1.5 MB"; 1073741824 -> "1.00 GB". */
    fun size(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}
