package uk.gov.hmcts.ide.common

import kotlin.math.max
import kotlin.math.roundToLong

fun formatDuration(ms: Long): String {
    val totalSeconds = max(0L, (ms / 1000.0).roundToLong())
    if (totalSeconds < 60) return "${totalSeconds}s"
    val totalMinutes = totalSeconds / 60
    if (totalMinutes < 60) return "${totalMinutes}m"
    val minutes = totalMinutes % 60
    val hours = totalMinutes / 60
    return if (minutes == 0L) "${hours}h" else "${hours}h ${minutes}m"
}

fun relativeTime(timestamp: Long, now: Long): String {
    val seconds = max(0L, ((now - timestamp) / 1000.0).roundToLong())
    if (seconds < 60) return "just now"
    val minutes = seconds / 60
    if (minutes < 60) return "${minutes}m ago"
    val hours = minutes / 60
    if (hours < 24) return "${hours}h ago"
    return "${hours / 24}d ago"
}
