package com.example.audiocd

import com.example.storage.FormatUtils

data class CueIndex(
    val number: Int,
    val mm: Int,
    val ss: Int,
    val ff: Int
) {
    val frameOffset: Long get() = FormatUtils.msfToFrames(mm, ss, ff)
    val startMs: Long get() = FormatUtils.framesToMs(frameOffset)
}

data class CueTrack(
    val number: Int,
    val mode: String,
    val fileName: String,
    val fileType: String,
    val title: String = "",
    val performer: String = "",
    val isrc: String = "",
    val flags: List<String> = emptyList(),
    val indexes: List<CueIndex> = emptyList(),
    val startFrame: Long = 0L,
    val endFrame: Long = -1L,
    val startMs: Long = 0L,
    val durationMs: Long = 0L
) {
    val isAudio: Boolean get() = mode.equals("AUDIO", ignoreCase = true)
    val sectorSize: Int
        get() = when {
            mode.contains("2352") || mode.equals("AUDIO", ignoreCase = true) -> 2352
            mode.contains("2336") -> 2336
            mode.contains("2048") -> 2048
            else -> 2352
        }
}

data class CueSheet(
    val title: String = "",
    val performer: String = "",
    val catalog: String = "",
    val files: List<String> = emptyList(),
    val tracks: List<CueTrack> = emptyList(),
    val warnings: List<String> = emptyList()
)

object CueSheetParser {
    private val FILE_REGEX = Regex("""^FILE\s+(?:"([^"]+)"|(\S+))\s+(\S+)""", RegexOption.IGNORE_CASE)
    private val TRACK_REGEX = Regex("""^TRACK\s+(\d+)\s+(\S+)""", RegexOption.IGNORE_CASE)
    private val INDEX_REGEX = Regex("""^INDEX\s+(\d+)\s+(\d+):(\d+):(\d+)""", RegexOption.IGNORE_CASE)
    private val QUOTED_OR_REST = Regex("""^(?:TITLE|PERFORMER|SONGWRITER)\s+(?:"([^"]*)"|(.*))$""", RegexOption.IGNORE_CASE)

    fun parse(content: String, referencedFileTotalBytes: Long? = null): CueSheet {
        var discTitle = ""
        var discPerformer = ""
        var catalog = ""
        var currentFile = ""
        var currentFileType = "BINARY"
        val files = linkedSetOf<String>()
        val warnings = mutableListOf<String>()

        data class MutableTrack(
            val number: Int,
            val mode: String,
            val fileName: String,
            val fileType: String,
            var title: String = "",
            var performer: String = "",
            var isrc: String = "",
            val flags: MutableList<String> = mutableListOf(),
            val indexes: MutableList<CueIndex> = mutableListOf()
        )

        val rawTracks = mutableListOf<MutableTrack>()
        var currentTrack: MutableTrack? = null

        content.lineSequence().forEachIndexed { lineIdx, rawLine ->
            val line = rawLine.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("REM ", ignoreCase = true)) return@forEachIndexed

            val upper = line.uppercase()
            when {
                upper.startsWith("FILE ") -> {
                    val m = FILE_REGEX.find(line)
                    if (m != null) {
                        currentFile = m.groupValues[1].ifEmpty { m.groupValues[2] }
                        currentFileType = m.groupValues[3]
                        files.add(currentFile)
                    } else {
                        warnings.add("Line ${lineIdx + 1}: malformed FILE directive.")
                    }
                }
                upper.startsWith("TRACK ") -> {
                    val m = TRACK_REGEX.find(line)
                    if (m != null) {
                        val number = m.groupValues[1].toIntOrNull() ?: 0
                        val mode = m.groupValues[2].uppercase()
                        if (currentFile.isEmpty()) {
                            warnings.add("Line ${lineIdx + 1}: TRACK $number appears before FILE directive.")
                        }
                        val track = MutableTrack(
                            number = number,
                            mode = mode,
                            fileName = currentFile,
                            fileType = currentFileType
                        )
                        rawTracks.add(track)
                        currentTrack = track
                    } else {
                        warnings.add("Line ${lineIdx + 1}: malformed TRACK directive.")
                    }
                }
                upper.startsWith("INDEX ") -> {
                    val m = INDEX_REGEX.find(line)
                    val track = currentTrack
                    if (m != null && track != null) {
                        val idxNum = m.groupValues[1].toIntOrNull() ?: 0
                        val mm = m.groupValues[2].toIntOrNull() ?: 0
                        val ss = m.groupValues[3].toIntOrNull() ?: 0
                        val ff = m.groupValues[4].toIntOrNull() ?: 0
                        if (ss >= 60 || ff >= 75) {
                            warnings.add("Line ${lineIdx + 1}: MSF value out of standard range ($mm:$ss:$ff).")
                        }
                        track.indexes.add(CueIndex(idxNum, mm, ss, ff))
                    } else {
                        warnings.add("Line ${lineIdx + 1}: malformed or orphaned INDEX directive.")
                    }
                }
                upper.startsWith("TITLE ") -> {
                    val value = extractValue(line)
                    val track = currentTrack
                    if (track != null) track.title = value else discTitle = value
                }
                upper.startsWith("PERFORMER ") -> {
                    val value = extractValue(line)
                    val track = currentTrack
                    if (track != null) track.performer = value else discPerformer = value
                }
                upper.startsWith("CATALOG ") -> {
                    catalog = line.substringAfter(' ').trim().trim('"')
                }
                upper.startsWith("ISRC ") -> {
                    currentTrack?.isrc = line.substringAfter(' ').trim().trim('"')
                }
                upper.startsWith("FLAGS ") -> {
                    currentTrack?.flags?.addAll(
                        line.substringAfter(' ').split(Regex("\\s+")).filter { it.isNotBlank() }
                    )
                }
            }
        }

        // Compute start/end frames and durations across tracks sharing the same file.
        val resolvedTracks = rawTracks.mapIndexed { i, t ->
            val index01 = t.indexes.firstOrNull { it.number == 1 } ?: t.indexes.firstOrNull()
            val startFrame = index01?.frameOffset ?: 0L
            val nextTrack = rawTracks.getOrNull(i + 1)
            val endFrame = when {
                nextTrack != null && nextTrack.fileName.equals(t.fileName, ignoreCase = true) -> {
                    val nextIdx = nextTrack.indexes.firstOrNull { it.number == 0 }
                        ?: nextTrack.indexes.firstOrNull { it.number == 1 }
                        ?: nextTrack.indexes.firstOrNull()
                    nextIdx?.frameOffset ?: -1L
                }
                referencedFileTotalBytes != null && referencedFileTotalBytes > 0 && files.size == 1 -> {
                    val secSize = if (t.mode.contains("2048")) 2048L else if (t.mode.contains("2336")) 2336L else 2352L
                    referencedFileTotalBytes / secSize
                }
                else -> -1L
            }

            val startMs = FormatUtils.framesToMs(startFrame)
            val durationMs = if (endFrame > startFrame) FormatUtils.framesToMs(endFrame - startFrame) else 0L

            CueTrack(
                number = t.number,
                mode = t.mode,
                fileName = t.fileName,
                fileType = t.fileType,
                title = t.title.ifBlank { "Track ${t.number.toString().padStart(2, '0')}" },
                performer = t.performer.ifBlank { discPerformer },
                isrc = t.isrc,
                flags = t.flags.toList(),
                indexes = t.indexes.toList(),
                startFrame = startFrame,
                endFrame = endFrame,
                startMs = startMs,
                durationMs = durationMs
            )
        }

        return CueSheet(
            title = discTitle,
            performer = discPerformer,
            catalog = catalog,
            files = files.toList(),
            tracks = resolvedTracks,
            warnings = warnings
        )
    }

    private fun extractValue(line: String): String {
        val m = QUOTED_OR_REST.find(line) ?: return ""
        return m.groupValues[1].ifEmpty { m.groupValues[2].trim() }
    }
}
