package com.example.vcd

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
import com.example.storage.RandomAccessSource
import com.example.storage.SafFileEntry
import com.example.storage.SafHelper

data class VcdInfoHeader(
    val signature: String,
    val version: String,
    val albumId: String,
    val volumeCount: Int,
    val volumeNumber: Int,
    val isSvcd: Boolean
)

object VcdInfoParser {
    fun parse(bytes: ByteArray): VcdInfoHeader? {
        if (bytes.size < 32) return null
        val sig = String(bytes, 0, 8, Charsets.US_ASCII).trim('\u0000', ' ')
        val isSvcd = sig == "SUPERVCD" || sig == "HQ-VCD"
        val isVcd = sig == "VIDEO_CD" || isSvcd
        if (!isVcd) return null

        val verMajor = bytes[8].toInt() and 0xFF
        val verMinor = bytes[9].toInt() and 0xFF
        val albumId = String(bytes, 10, 16, Charsets.ISO_8859_1).trim('\u0000', ' ')
        val volumeCount = ((bytes[26].toInt() and 0xFF) shl 8) or (bytes[27].toInt() and 0xFF)
        val volumeNumber = ((bytes[28].toInt() and 0xFF) shl 8) or (bytes[29].toInt() and 0xFF)

        return VcdInfoHeader(
            signature = sig,
            version = "$verMajor.$verMinor",
            albumId = albumId,
            volumeCount = volumeCount.coerceAtLeast(1),
            volumeNumber = volumeNumber.coerceAtLeast(1),
            isSvcd = isSvcd
        )
    }

    fun isRiffCdxa(header: ByteArray): Boolean {
        if (header.size < 12) return false
        return String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(header, 8, 4, Charsets.US_ASCII) == "CDXA"
    }

    fun findMpegPackStartOffset(header: ByteArray): Int {
        for (i in 0..(header.size - 4)) {
            if (header[i] == 0x00.toByte() &&
                header[i + 1] == 0x00.toByte() &&
                header[i + 2] == 0x01.toByte() &&
                header[i + 3] == 0xBA.toByte()
            ) {
                return i
            }
        }
        return -1
    }
}

class VcdSvcdHandler : DiscFormatHandler {
    override val formatId: String = "vcd_svcd"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean {
        val dirs = entries.filter { it.isDirectory }.map { it.name.uppercase() }.toSet()
        val hasVcd = "MPEGAV" in dirs || "VCD" in dirs
        val hasSvcd = "MPEG2" in dirs || "SVCD" in dirs
        return hasVcd || hasSvcd
    }

    override fun canHandleImageEntries(fileName: String, entries: List<DiscEntry>): Boolean {
        val dirs = entries.filter { it.isDirectory }.map { it.name.uppercase() }.toSet()
        return "MPEGAV" in dirs || "VCD" in dirs || "MPEG2" in dirs || "SVCD" in dirs
    }

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult {
        val dirs = entries.filter { it.isDirectory }.map { it.name.uppercase() }.toSet()
        val isSvcd = "MPEG2" in dirs || "SVCD" in dirs

        val infoEntry = entries.firstOrNull {
            !it.isDirectory && (it.name.equals("INFO.SVD", true) || it.name.equals("INFO.VCD", true))
        }
        val infoHeader = infoEntry?.let { entry ->
            runCatching {
                val bytes = SafHelper.readBytesPrefix(context, entry.uri, 256)
                VcdInfoParser.parse(bytes)
            }.getOrNull()
        }

        val resolvedSvcd = infoHeader?.isSvcd ?: isSvcd
        val discType = if (resolvedSvcd) DiscType.SVCD else DiscType.VCD
        val mediaFolder = if (resolvedSvcd) "MPEG2" else "MPEGAV"

        val mediaFiles = entries.filter {
            !it.isDirectory && (
                it.relativePath.uppercase().contains("/$mediaFolder/") ||
                    it.relativePath.uppercase().startsWith("$mediaFolder/") ||
                    FormatUtils.fileExtension(it.name) in setOf("dat", "mpg", "mpeg")
                )
        }.sortedBy { it.name.lowercase() }

        val limitations = mutableListOf<String>()
        if (!resolvedSvcd) {
            limitations.add("VCD 2.0 PBC interactive control menus (LOT.VCD/PSD.VCD) are not executed in this build; video tracks open directly.")
        } else {
            limitations.add("SVCD playback requires an MPEG-2 decoder on this device. Devices without hardware/software MPEG-2 support will show a decoder error.")
        }

        val tracks = mediaFiles.mapIndexed { idx, file ->
            val ext = FormatUtils.fileExtension(file.name)
            val prefix = runCatching { SafHelper.readBytesPrefix(context, file.uri, 4096) }.getOrNull()
            val isCdxa = prefix != null && VcdInfoParser.isRiffCdxa(prefix)
            val hasMpegPack = prefix != null && VcdInfoParser.findMpegPackStartOffset(prefix) >= 0

            val codecLabel = if (resolvedSvcd) "MPEG-2 Video (SVCD)" else "MPEG-1 Video (VCD)"
            val note = buildString {
                if (isCdxa) append("RIFF/CDXA Mode 2 container detected (automatic header strip enabled)")
                else if (hasMpegPack) append("MPEG-PS pack header verified")
                else append("Direct ${ext.uppercase()} stream")
            }

            DiscTrack(
                number = idx + 1,
                title = file.name.substringBeforeLast('.'),
                album = infoHeader?.albumId?.ifBlank { rootName } ?: rootName,
                sizeBytes = file.sizeBytes,
                isAudio = false,
                sourceSpec = PlayableSourceSpec(
                    uri = file.uri,
                    title = file.name,
                    mimeType = "video/mpeg",
                    streamMode = if (isCdxa) PlaybackStreamMode.CDXA_DAT_STRIP else PlaybackStreamMode.STANDARD_URI
                ),
                streams = listOf(
                    DiscStreamInfo(0, StreamKind.VIDEO, codecLabel, details = note),
                    DiscStreamInfo(1, StreamKind.AUDIO, "MPEG-1 Layer II (MP2)", details = if (resolvedSvcd) "Variable bitrate" else "224 kbps 44.1 kHz")
                ),
                metadataNote = note
            )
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
                isPlayableMedia = !it.isDirectory && (ext in FormatUtils.VIDEO_EXTENSIONS || ext in FormatUtils.AUDIO_EXTENSIONS),
                isAudio = !it.isDirectory && ext in FormatUtils.AUDIO_EXTENSIONS,
                mimeType = it.mimeType ?: Iso9660Parser.guessMimeType(ext)
            )
        }

        val discName = infoHeader?.albumId?.takeIf { it.isNotBlank() } ?: rootName
        val metadata = buildList {
            add("Structure" to (if (resolvedSvcd) "SVCD (MPEG2/SVCD)" else "VCD (MPEGAV/VCD)"))
            if (infoHeader != null) {
                add("Signature" to "${infoHeader.signature} v${infoHeader.version}")
                add("Volume" to "${infoHeader.volumeNumber} of ${infoHeader.volumeCount}")
            }
            add("Recognized Dirs" to dirs.intersect(setOf("CDI", "EXT", "MPEGAV", "MPEG2", "SEGMENT", "VCD", "SVCD")).sorted().joinToString(", "))
        }

        return DiscParseResult(
            discName = discName,
            discType = discType,
            imageFormat = DiscImageFormat.DIRECTORY,
            filesystem = FilesystemType.ANDROID_SAF_FOLDER,
            sourceUri = treeUri,
            isTreeUri = true,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            tracks = tracks,
            entries = discEntries,
            streams = tracks.firstOrNull()?.streams ?: emptyList(),
            limitations = limitations,
            metadataPairs = metadata
        )
    }

    override suspend fun parseImage(
        context: Context,
        uri: Uri,
        source: RandomAccessSource,
        fileName: String,
        imageFormat: DiscImageFormat,
        filesystem: FilesystemType,
        volumeId: String,
        systemId: String,
        publisherId: String,
        sectorSize: Int,
        dataOffset: Int,
        entries: List<DiscEntry>
    ): DiscParseResult {
        val dirs = entries.filter { it.isDirectory }.map { it.name.uppercase() }.toSet()
        val isSvcd = "MPEG2" in dirs || "SVCD" in dirs
        val discType = if (isSvcd) DiscType.SVCD else DiscType.VCD
        val mediaFolder = if (isSvcd) "MPEG2" else "MPEGAV"

        val mediaFiles = entries.filter {
            !it.isDirectory && (
                it.relativePath.uppercase().contains("$mediaFolder/") ||
                    FormatUtils.fileExtension(it.name) in setOf("dat", "mpg", "mpeg")
                )
        }.sortedBy { it.name.lowercase() }

        val tracks = mediaFiles.mapIndexed { idx, entry ->
            val rawPos = entry.startLba * sectorSize.toLong() + dataOffset.toLong()
            val probe = source.readExact(rawPos, 4096)
            val isCdxa = VcdInfoParser.isRiffCdxa(probe)
            val streamMode = if (isCdxa) PlaybackStreamMode.CDXA_DAT_STRIP else PlaybackStreamMode.ISO_SUBFILE

            DiscTrack(
                number = idx + 1,
                title = entry.name,
                album = volumeId.ifBlank { fileName.substringBeforeLast('.') },
                sizeBytes = entry.sizeBytes,
                sourceSpec = PlayableSourceSpec(
                    uri = uri,
                    title = entry.name,
                    mimeType = "video/mpeg",
                    streamMode = streamMode,
                    sectorSize = sectorSize,
                    sectorDataOffset = dataOffset,
                    startLba = entry.startLba,
                    fileLength = entry.sizeBytes
                ),
                streams = listOf(
                    DiscStreamInfo(0, StreamKind.VIDEO, if (isSvcd) "MPEG-2 Video" else "MPEG-1 Video", details = "LBA ${entry.startLba}")
                ),
                metadataNote = if (isCdxa) "CDXA Mode 2 stream inside disc image" else "Direct ISO sector stream"
            )
        }

        val limitations = listOf(
            if (isSvcd) "SVCD playback requires device MPEG-2 decoding support. PBC menus are not executed."
            else "VCD 2.0 PBC menus are not executed. Tracks are streamed directly from the image."
        )

        return DiscParseResult(
            discName = volumeId.ifBlank { fileName.substringBeforeLast('.') },
            discType = discType,
            imageFormat = imageFormat,
            filesystem = filesystem,
            sourceUri = uri,
            isTreeUri = false,
            totalSizeBytes = source.size,
            volumeId = volumeId,
            systemId = systemId,
            publisherId = publisherId,
            sectorSize = sectorSize,
            tracks = tracks,
            entries = entries,
            streams = tracks.firstOrNull()?.streams ?: emptyList(),
            limitations = limitations,
            metadataPairs = listOf(
                "Format" to discType.displayName,
                "Sector Size" to "$sectorSize bytes",
                "Tracks" to tracks.size.toString()
            )
        )
    }
}
