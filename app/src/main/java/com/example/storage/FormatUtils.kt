package com.example.storage

import java.util.Locale

object FormatUtils {
    fun formatFileSize(bytes: Long): String {
        if (bytes < 0) return "Unknown"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "00:00"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun msfToFrames(mm: Int, ss: Int, ff: Int): Long {
        return ((mm.toLong() * 60L) + ss.toLong()) * 75L + ff.toLong()
    }

    fun framesToMs(frames: Long): Long {
        return (frames * 1000L) / 75L
    }

    fun bcdToInt(byte: Byte): Int {
        val v = byte.toInt() and 0xFF
        return ((v shr 4) * 10) + (v and 0x0F)
    }

    fun formatHexOffset(offset: Long): String =
        "0x" + offset.toString(16).uppercase(Locale.US)

    fun fileExtension(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.US)

    val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "avi", "mov", "webm", "mpg", "mpeg",
        "vob", "dat", "m2ts", "mts", "ts", "flv", "wmv", "3gp", "asf"
    )

    val AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "wav", "ogg", "oga", "opus", "m4a", "aac",
        "ac3", "eac3", "dts", "wma", "aiff", "aif", "pcm",
        "aob", "mlp", "dsf", "dff"
    )

    val DISC_IMAGE_EXTENSIONS = setOf(
        "iso", "bin", "cue", "img", "nrg", "ccd"
    )
}
