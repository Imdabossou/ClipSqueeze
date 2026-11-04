package uk.jimtec.clipsqueeze.ui

import java.util.Locale

fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
    bytes >= 10_000_000 -> String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6)
    bytes >= 1_000_000 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1e6)
    else -> String.format(Locale.getDefault(), "%.0f KB", bytes / 1e3)
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
    else String.format(Locale.getDefault(), "%d:%02d", m, s)
}

fun percentSmaller(before: Long, after: Long): Int =
    if (before <= 0) 0 else ((1 - after.toDouble() / before) * 100).toInt().coerceAtLeast(0)
