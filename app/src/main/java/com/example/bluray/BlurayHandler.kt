package com.example.bluray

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

class BlurayHandler : DiscFormatHandler {
    override val formatId: String = "bluray"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean {
        val names = entries.map { it.name.uppercase() }.toSet()
        return "BDMV" in names || ("STREAM" in names && "PLAYLIST" in names) ||
            entries.any { FormatUtils.fileExtension(it.name) == "mpls" }
    }

    override fun canHandleImageEntries(fileName: String, entries: List<DiscEntry>): Boolean {
        return entries.any {
            it.name.equals("BDMV", true) ||
                it.relativePath.uppercase().contains("BDMV/") ||
                FormatUtils.fileExtension(it.name) == "mpls"
        }
    }

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult {
        val hasAacs = entries.any { it.name.equals("AACS", true) }
        val streamLookup = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "m2ts"
        }.associateBy { it.name.uppercase() }

        val mplsFiles = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "mpls" &&
                !it.relativePath.uppercase().contains("BACKUP/")
        }.sortedBy { it.name.uppercase() }

        val clpiCount = entries.count {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "clpi" &&
                !it.relativePath.uppercase().contains("BACKUP/")
        }

        val tracks = mutableListOf<DiscTrack>()
        val allStreams = mutableListOf<DiscStreamInfo>()

        for ((idx, mplsFile) in mplsFiles.withIndex()) {
            val bytes = runCatching { SafHelper.readBytesPrefix(context, mplsFile.uri, 512 * 1024) }.getOrNull()
            val playlist = bytes?.let { BlurayBinaryParser.parseMpls(it) } ?: continue
            val firstClip = playlist.playItems.firstOrNull() ?: continue
            val matchedStream = streamLookup[firstClip.clipName.uppercase()] ?: continue

            if (allStreams.isEmpty()) allStreams.addAll(firstClip.streams)
            tracks.add(
                DiscTrack(
                    number = idx + 1,
                    title = "Playlist ${mplsFile.name.substringBeforeLast('.')} (${firstClip.clipName})",
                    album = rootName,
                    durationMs = playlist.totalDurationMs,
                    sizeBytes = matchedStream.sizeBytes,
                    sourceSpec = PlayableSourceSpec(
                        uri = matchedStream.uri,
                        title = firstClip.clipName,
                        mimeType = "video/mp2t",
                        streamMode = PlaybackStreamMode.M2TS_192_STRIP
                    ),
                    chapters = playlist.chapters,
                    streams = firstClip.streams,
                    metadataNote = "${playlist.signature} • ${playlist.playItems.size} clip(s) • ${playlist.chapters.size} chapter(s)"
                )
            )
        }

        // Also include direct M2TS streams if no playlists matched.
        if (tracks.isEmpty()) {
            streamLookup.values.sortedBy { it.name.uppercase() }.forEachIndexed { idx, file ->
                tracks.add(
                    DiscTrack(
                        number = idx + 1,
                        title = file.name,
                        album = rootName,
                        sizeBytes = file.sizeBytes,
                        sourceSpec = PlayableSourceSpec(
                            uri = file.uri,
                            title = file.name,
                            mimeType = "video/mp2t",
                            streamMode = PlaybackStreamMode.M2TS_192_STRIP
                        ),
                        metadataNote = "BDAV 192-byte M2TS stream (4-byte timestamp strip active)"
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
                isPlayableMedia = !it.isDirectory && ext in setOf("m2ts", "mts", "ts"),
                mimeType = it.mimeType ?: Iso9660Parser.guessMimeType(ext)
            )
        }

        val limitations = buildList {
            add("BD-J (Blu-ray Java) interactive menus are not integrated in this build. Playlists and M2TS streams open directly.")
            if (hasAacs) {
                add("AACS directory detected. Encrypted commercial Blu-ray content cannot be played — DRM circumvention is not implemented.")
            }
        }

        val metadata = buildList {
            add("Playlists (MPLS)" to mplsFiles.size.toString())
            add("Clip Info (CLPI)" to clpiCount.toString())
            add("Streams (M2TS)" to streamLookup.size.toString())
            add("Protection" to if (hasAacs) "AACS Detected (Check Encryption)" else "No AACS Directory")
        }

        return DiscParseResult(
            discName = rootName,
            discType = DiscType.BLU_RAY,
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
            isDrmProtected = hasAacs,
            protectionMessage = if (hasAacs) {
                "This Blu-ray folder contains an AACS directory. Encrypted commercial Blu-ray streams cannot be decoded without authorized decryption."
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
        val hasAacs = entries.any { it.name.equals("AACS", true) }
        val streamLookup = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "m2ts"
        }.associateBy { it.name.uppercase() }

        val mplsFiles = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "mpls" &&
                !it.relativePath.uppercase().contains("BACKUP/")
        }

        val tracks = mutableListOf<DiscTrack>()
        for ((idx, mpls) in mplsFiles.withIndex()) {
            val len = mpls.sizeBytes.coerceAtMost(512L * 1024L).toInt()
            val bytes = source.readExact(mpls.startLba * sectorSize.toLong() + dataOffset.toLong(), len)
            val parsed = BlurayBinaryParser.parseMpls(bytes) ?: continue
            val firstClip = parsed.playItems.firstOrNull() ?: continue
            val matched = streamLookup[firstClip.clipName.uppercase()] ?: continue
            tracks.add(
                DiscTrack(
                    number = idx + 1,
                    title = "Playlist ${mpls.name.substringBeforeLast('.')} (${firstClip.clipName})",
                    album = volumeId.ifBlank { fileName.substringBeforeLast('.') },
                    durationMs = parsed.totalDurationMs,
                    sizeBytes = matched.sizeBytes,
                    sourceSpec = PlayableSourceSpec(
                        uri = uri,
                        title = firstClip.clipName,
                        mimeType = "video/mp2t",
                        streamMode = PlaybackStreamMode.ISO_SUBFILE,
                        sectorSize = sectorSize,
                        sectorDataOffset = dataOffset,
                        startLba = matched.startLba,
                        fileLength = matched.sizeBytes
                    ),
                    chapters = parsed.chapters,
                    streams = firstClip.streams,
                    metadataNote = "${parsed.signature} • ${parsed.chapters.size} chapter(s)"
                )
            )
        }

        return DiscParseResult(
            discName = volumeId.ifBlank { fileName.substringBeforeLast('.') },
            discType = DiscType.BLU_RAY,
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
            limitations = buildList {
                add("BD-J Java menus are not integrated. M2TS clips are read directly from parsed playlists.")
                if (hasAacs) add("AACS directory detected. Copy-protected content cannot be played.")
            },
            metadataPairs = listOf(
                "Playlists" to mplsFiles.size.toString(),
                "Streams" to streamLookup.size.toString(),
                "Sector Size" to "$sectorSize bytes"
            ),
            isDrmProtected = hasAacs,
            protectionMessage = if (hasAacs) "AACS directory detected in Blu-ray image." else null
        )
    }
}
