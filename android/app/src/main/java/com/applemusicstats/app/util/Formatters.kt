package com.applemusicstats.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Formatters {
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
    private val fullDateFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

    fun formatTotalDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "0 分钟"
        val totalMinutes = durationMs / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0 && minutes > 0 -> "${hours}小时 ${minutes}分"
            hours > 0 -> "${hours}小时"
            totalMinutes > 0 -> "${totalMinutes}分钟"
            else -> "${durationMs / 1000L}秒"
        }
    }

    fun formatCompactDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "0m"
        val totalMinutes = durationMs / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0 -> "${hours}h ${minutes}m"
            totalMinutes > 0 -> "${totalMinutes}m"
            else -> "<1m"
        }
    }

    fun formatTrackLength(durationMs: Long): String {
        if (durationMs <= 0L) return "--:--"
        val totalSeconds = durationMs / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    fun formatClockTime(epochMs: Long): String {
        if (epochMs <= 0L) return "--:--"
        val zdt = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        return zdt.format(timeFormatter)
    }

    fun formatShortDateTime(epochMs: Long?): String {
        if (epochMs == null || epochMs <= 0L) return "尚未同步"
        val zdt = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        return zdt.format(dateTimeFormatter)
    }

    fun formatDateGroupHeader(epochMs: Long): String {
        val zone = ZoneId.systemDefault()
        val itemDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
        val today = LocalDate.now(zone)
        return when (itemDate) {
            today -> "今天"
            today.minusDays(1) -> "昨天"
            else -> itemDate.format(fullDateFormatter)
        }
    }

    fun maskTokenPreview(token: String): String {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length <= 12) {
            return "${trimmed.take(2)}***${trimmed.takeLast(2)}"
        }
        return "${trimmed.take(6)}...${trimmed.takeLast(4)}"
    }

    fun formatTimezoneLabel(offset: Double): String {
        val intPart = offset.toInt()
        val isWhole = offset == intPart.toDouble()
        val sign = if (offset >= 0) "+" else ""
        return if (isWhole) "UTC$sign$intPart" else "UTC$sign$offset"
    }
}
