package com.example.dvd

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
import com.example.iso.Iso9660Parser
import com.example.storage.FormatUtils
import com.example.storage.RandomAccessSource
import com.example.storage.SafFileEntry
import com.example.storage.SafHelper

class DvdHandler : DiscFormatHandler {
    override val formatId: String = "dvd_video"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean {
        return entries.any {
            it.name.equals("VIDEO_TS", ignoreCase = true) ||
                it.name.equals("VIDEO_TS.IFO", ignoreCase = true) ||
                (it.name.uppercase().startsWith("VTS_") && it.name.uppercase().endsWith(".IFO")) ||
                (it.name.uppercase().startsWith("VTS_") && it.name.uppercase().endsWith(".VOB"))
        }
    }

    override fun canHandleImageEntries(fileName: String, entries: List<DiscEntry>): Boolean {
        return entries.any {
            it.name.equals("VIDEO_TS", ignoreCase = true) ||
                it.name.equals("VIDEO_TS.IFO", ignoreCase = true) ||
                it.relativePath.uppercase().contains("VIDEO_TS/")
        }
    }

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult {
        val vmgFile = entries.firstOrNull { !it.isDirectory && it.name.equals("VIDEO_TS.IFO", true) }
        val vmgInfo = vmgFile?.let {
            runCatching { DvdIfoParser.parseVmg(SafHelper.readBytesPrefix(context, it.uri, 4096)) }.getOrNull()
        }

        val vtsIfoFiles = entries.filter {
            !it.isDirectory && it.name.uppercase().matches(Regex("VTS_\\d{2}_0\\.IFO"))
        }.sortedBy { it.name.uppercase() }

        val vtsParsedMap = linkedMapOf<String, DvdVtsInfo>()
        for (ifo in vtsIfoFiles) {
            val prefix = ifo.name.uppercase().take(6) // VTS_01
            val bytes = runCatching { SafHelper.readBytesPrefix(context, ifo.uri, 256 * 1024) }.getOrNull()
            val parsed = bytes?.let { DvdIfoParser.parseVts(it) }
            if (parsed != null) {
                vtsParsedMap[prefix] = parsed
            }
        }

        val vobFiles = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "vob" &&
                !it.name.equals("VIDEO_TS.VOB", true) &&
                !it.name.uppercase().endsWith("_0.VOB")
        }.sortedBy { it.name.uppercase() }

        var isCssProtected = false
        val tracks = mutableListOf<DiscTrack>()
        val allStreams = mutableListOf<DiscStreamInfo>()

        vobFiles.forEachIndexed { idx, vob ->
            val vtsKey = vob.name.uppercase().take(6)
            val vtsInfo = vtsParsedMap[vtsKey]
            val prefix = runCatching { SafHelper.readBytesPrefix(context, vob.uri, 2048 * 32) }.getOrNull()
            if (prefix != null && DvdIfoParser.detectCssScrambling(prefix)) {
                isCssProtected = true
            }

            val streams = buildList {
                vtsInfo?.videoStream?.let { add(it) }
                vtsInfo?.audioStreams?.let { addAll(it) }
                vtsInfo?.subtitleStreams?.let { addAll(it) }
            }
            if (allStreams.isEmpty()) allStreams.addAll(streams)

            val pgc = vtsInfo?.pgcs?.firstOrNull()
            val titleLabel = if (vtsInfo != null) {
                "Title Set ${vtsKey.removePrefix("VTS_")} • ${vob.name}"
            } else vob.name

            tracks.add(
                DiscTrack(
                    number = idx + 1,
                    title = titleLabel,
                    album = rootName,
                    durationMs = pgc?.durationMs ?: 0L,
                    sizeBytes = vob.sizeBytes,
                    sourceSpec = PlayableSourceSpec(
                        uri = vob.uri,
                        title = titleLabel,
                        mimeType = "video/mpeg"
                    ),
                    chapters = if (pgc != null) DvdIfoParser.buildSyntheticChapters(pgc) else emptyList(),
                    streams = streams,
                    metadataNote = buildString {
                        if (vtsInfo != null) append("${vtsInfo.videoStream?.details ?: "MPEG-2"} • ")
                        append(FormatUtils.formatFileSize(vob.sizeBytes))
                    }
                )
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
                isPlayableMedia = !it.isDirectory && ext == "vob",
                mimeType = if (ext == "vob") "video/mpeg" else it.mimeType ?: Iso9660Parser.guessMimeType(ext)
            )
        }

        val limitations = buildList {
            add("Interactive DVD VM menu navigation (libdvdnav/libdvdread) is not integrated in this pure-Android Media3 build. Titles and VOB streams are browsed directly using parsed IFO metadata.")
            add("DVD MPEG-2 video and AC-3/DTS audio require compatible decoders on the device.")
            if (isCssProtected) {
                add("CSS encryption detected (PES scrambling control bits set). Copy-protected discs cannot be played — DRM circumvention is not implemented.")
            }
        }

        val metadata = buildList {
            if (vmgInfo != null) {
                add("VMG Spec" to "${vmgInfo.signature} v${vmgInfo.specVersion}")
                add("Title Sets" to vmgInfo.titleSetCount.toString())
            }
            add("VOB Titles" to tracks.size.toString())
            add("Protection" to if (isCssProtected) "CSS Detected (Unplayable)" else "Unencrypted / Readable")
        }

        return DiscParseResult(
            discName = rootName,
            discType = DiscType.DVD_VIDEO,
            imageFormat = DiscImageFormat.DIRECTORY,
            filesystem = FilesystemType.ANDROID_SAF_FOLDER,
            sourceUri = treeUri,
            isTreeUri = true,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            tracks = tracks,
            entries = discEntries,
            streams = allStreams,
            limitations = limitations,
            metadataPairs = metadata,
            isDrmProtected = isCssProtected,
            protectionMessage = if (isCssProtected) {
                "This DVD-Video disc appears to be CSS copy-protected. Playback of encrypted sectors is not supported."
            } else null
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
        val vmgEntry = entries.firstOrNull { !it.isDirectory && it.name.equals("VIDEO_TS.IFO", true) }
        val vmgInfo = vmgEntry?.let {
            val bytes = source.readExact(it.startLba * sectorSize.toLong() + dataOffset.toLong(), 4096)
            DvdIfoParser.parseVmg(bytes)
        }

        val vtsIfos = entries.filter {
            !it.isDirectory && it.name.uppercase().matches(Regex("VTS_\\d{2}_0\\.IFO"))
        }
        val vtsMap = linkedMapOf<String, DvdVtsInfo>()
        for (ifo in vtsIfos) {
            val key = ifo.name.uppercase().take(6)
            val readLen = ifo.sizeBytes.coerceAtMost(256L * 1024L).toInt()
            val bytes = source.readExact(ifo.startLba * sectorSize.toLong() + dataOffset.toLong(), readLen)
            DvdIfoParser.parseVts(bytes)?.let { vtsMap[key] = it }
        }

        val vobEntries = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "vob" &&
                !it.name.equals("VIDEO_TS.VOB", true) &&
                !it.name.uppercase().endsWith("_0.VOB")
        }.sortedBy { it.name.uppercase() }

        var isCssProtected = false
        val tracks = vobEntries.mapIndexed { idx, entry ->
            val vtsKey = entry.name.uppercase().take(6)
            val vts = vtsMap[vtsKey]
            val probe = source.readExact(entry.startLba * sectorSize.toLong() + dataOffset.toLong(), 2048 * 16)
            if (DvdIfoParser.detectCssScrambling(probe)) isCssProtected = true
            val pgc = vts?.pgcs?.firstOrNull()

            DiscTrack(
                number = idx + 1,
                title = entry.name,
                album = volumeId.ifBlank { fileName.substringBeforeLast('.') },
                durationMs = pgc?.durationMs ?: 0L,
                sizeBytes = entry.sizeBytes,
                sourceSpec = PlayableSourceSpec(
                    uri = uri,
                    title = entry.name,
                    mimeType = "video/mpeg",
                    streamMode = PlaybackStreamMode.ISO_SUBFILE,
                    sectorSize = sectorSize,
                    sectorDataOffset = dataOffset,
                    startLba = entry.startLba,
                    fileLength = entry.sizeBytes
                ),
                chapters = if (pgc != null) DvdIfoParser.buildSyntheticChapters(pgc) else emptyList(),
                streams = buildList {
                    vts?.videoStream?.let { add(it) }
                    vts?.audioStreams?.let { addAll(it) }
                    vts?.subtitleStreams?.let { addAll(it) }
                },
                metadataNote = vts?.videoStream?.details ?: "LBA ${entry.startLba}"
            )
        }

        val limitations = buildList {
            add("Interactive DVD VM menu navigation (libdvdnav/libdvdread) is not integrated. Direct title/VOB streaming from the ISO image is active.")
            if (isCssProtected) {
                add("CSS encryption detected in VOB sectors. Circumvention is not supported.")
            }
        }

        return DiscParseResult(
            discName = volumeId.ifBlank { fileName.substringBeforeLast('.') },
            discType = DiscType.DVD_VIDEO,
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
            metadataPairs = buildList {
                if (vmgInfo != null) {
                    add("VMG Spec" to "${vmgInfo.signature} v${vmgInfo.specVersion}")
                    add("Title Sets" to vmgInfo.titleSetCount.toString())
                }
                add("Sector Size" to "$sectorSize bytes")
                add("Protection" to if (isCssProtected) "CSS Detected" else "Unencrypted")
            },
            isDrmProtected = isCssProtected,
            protectionMessage = if (isCssProtected) {
                "CSS copy protection detected inside this DVD image. Protected playback is unsupported."
            } else null
        )
    }
}
