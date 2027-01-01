package com.example.audiocd

import android.content.Context
import android.net.Uri
import com.example.disc.DiscEntry
import com.example.disc.DiscFormatHandler
import com.example.disc.DiscImageFormat
import com.example.disc.DiscParseResult
import com.example.disc.DiscStreamInfo
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import com.example.disc.FilesystemType
import com.example.disc.PlayableSourceSpec
import com.example.disc.PlaybackStreamMode
import com.example.disc.StreamKind
import com.example.iso.Iso9660Parser
import com.example.storage.FormatUtils
import com.example.storage.SafFileEntry
import com.example.storage.SafHelper

class AudioCdHandler : DiscFormatHandler {
    override val formatId: String = "audio_cd"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean {
        val files = entries.filter { !it.isDirectory }
        if (files.isEmpty()) return false
        val hasCue = files.any { FormatUtils.fileExtension(it.name) == "cue" }
        val audioCount = files.count { FormatUtils.fileExtension(it.name) in FormatUtils.AUDIO_EXTENSIONS }
        val videoCount = files.count { FormatUtils.fileExtension(it.name) in FormatUtils.VIDEO_EXTENSIONS }
        return (hasCue && audioCount > 0) || (audioCount > 0 && videoCount == 0 && audioCount == files.size)
    }

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult? {
        val cueEntry = entries.firstOrNull { !it.isDirectory && FormatUtils.fileExtension(it.name) == "cue" }
        val audioEntries = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) in FormatUtils.AUDIO_EXTENSIONS
        }.sortedBy { it.name.lowercase() }

        val limitations = mutableListOf<String>()
        val tracks = mutableListOf<DiscTrack>()
        var discTitle = rootName
        var discPerformer = ""

        if (cueEntry != null) {
            val cueText = runCatching { SafHelper.readTextFile(context, cueEntry.uri) }.getOrNull()
            if (cueText != null) {
                val cueSheet = CueSheetParser.parse(cueText)
                if (cueSheet.title.isNotBlank()) discTitle = cueSheet.title
                discPerformer = cueSheet.performer
                limitations.addAll(cueSheet.warnings)

                val fileLookup = entries.filter { !it.isDirectory }.associateBy { it.name.lowercase() }
                for (ct in cueSheet.tracks) {
                    val matched = fileLookup[ct.fileName.lowercase()]
                        ?: fileLookup[ct.fileName.substringAfterLast('/').substringAfterLast('\\').lowercase()]
                    if (matched == null) {
                        limitations.add("Missing referenced file for track ${ct.number}: ${ct.fileName}")
                        continue
                    }
                    val ext = FormatUtils.fileExtension(matched.name)
                    val isRawBin = ext == "bin" && ct.isAudio
                    val offset = ct.startFrame * ct.sectorSize.toLong()
                    val length = if (ct.endFrame > ct.startFrame) {
                        (ct.endFrame - ct.startFrame) * ct.sectorSize.toLong()
                    } else -1L
                    tracks.add(
                        DiscTrack(
                            number = ct.number,
                            title = ct.title,
                            performer = ct.performer,
                            album = discTitle,
                            durationMs = ct.durationMs,
                            sizeBytes = if (length > 0) length else matched.sizeBytes,
                            isAudio = true,
                            sourceSpec = PlayableSourceSpec(
                                uri = matched.uri,
                                title = ct.title,
                                mimeType = if (isRawBin) "audio/wav" else Iso9660Parser.guessMimeType(ext),
                                streamMode = if (isRawBin) PlaybackStreamMode.CDDA_BIN_RANGE else PlaybackStreamMode.STANDARD_URI,
                                byteOffset = if (isRawBin) offset else 0L,
                                byteLength = if (isRawBin) length else -1L,
                                initialSeekMs = if (!isRawBin) ct.startMs else 0L,
                                isAudioOnly = true
                            ),
                            streams = listOf(
                                DiscStreamInfo(
                                    index = 0,
                                    kind = StreamKind.AUDIO,
                                    codec = if (isRawBin) "PCM 16-bit 44.1 kHz (CD-DA)" else ext.uppercase(),
                                    details = ct.mode
                                )
                            )
                        )
                    )
                }
            }
        }

        if (tracks.isEmpty()) {
            audioEntries.forEachIndexed { idx, file ->
                val ext = FormatUtils.fileExtension(file.name)
                tracks.add(
                    DiscTrack(
                        number = idx + 1,
                        title = file.name.substringBeforeLast('.'),
                        album = discTitle,
                        sizeBytes = file.sizeBytes,
                        isAudio = true,
                        sourceSpec = PlayableSourceSpec(
                            uri = file.uri,
                            title = file.name.substringBeforeLast('.'),
                            mimeType = Iso9660Parser.guessMimeType(ext),
                            isAudioOnly = true
                        ),
                        streams = listOf(
                            DiscStreamInfo(0, StreamKind.AUDIO, ext.uppercase(), details = FormatUtils.formatFileSize(file.sizeBytes))
                        )
                    )
                )
            }
        }

        val discEntries = entries.map {
            val ext = FormatUtils.fileExtension(it.name)
            DiscEntry(
                name = it.name,
                relativePath = it.relativePath,
                isDirectory = it.isDirectory,
                sizeBytes = it.sizeBytes,
                lastModifiedMs = it.lastModified,
                uri = it.uri,
                isPlayableMedia = !it.isDirectory && ext in FormatUtils.AUDIO_EXTENSIONS,
                isAudio = !it.isDirectory && ext in FormatUtils.AUDIO_EXTENSIONS,
                mimeType = it.mimeType ?: Iso9660Parser.guessMimeType(ext)
            )
        }

        limitations.add("Physical USB optical drive SCSI CD-DA commands are not available on unprivileged Android devices.")

        return DiscParseResult(
            discName = discTitle,
            discType = DiscType.AUDIO_CD,
            imageFormat = if (cueEntry != null) DiscImageFormat.CUE_SHEET else DiscImageFormat.DIRECTORY,
            filesystem = if (cueEntry != null) FilesystemType.RED_BOOK_CDDA else FilesystemType.ANDROID_SAF_FOLDER,
            sourceUri = treeUri,
            isTreeUri = true,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            publisherId = discPerformer,
            sectorSize = 2352,
            tracks = tracks,
            entries = discEntries,
            streams = tracks.firstOrNull()?.streams ?: emptyList(),
            limitations = limitations,
            metadataPairs = buildList {
                add("Tracks" to tracks.size.toString())
                if (discPerformer.isNotBlank()) add("Performer" to discPerformer)
                if (cueEntry != null) add("CUE Sheet" to cueEntry.name)
            }
        )
    }
}
