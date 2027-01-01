package com.example.disc.sacd

import android.content.Context
import android.net.Uri
import com.example.disc.AudioSourceTelemetry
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
import com.example.nativebridge.NativeLibraryRegistry
import com.example.storage.FormatUtils
import com.example.storage.RandomAccessSource
import com.example.storage.SafFileEntry

object SACDManager {
    fun parseSacdIso(
        uri: Uri,
        source: RandomAccessSource,
        fileName: String,
        imageFormat: DiscImageFormat,
        explicitSectorSize: Int? = null
    ): DiscParseResult? {
        val layout = SACDDetector.detectSacdImage(source, explicitSectorSize) ?: return null
        val master = SACDTOCParser.parseMasterToc(source, layout) ?: return null

        val stereoArea = SACDTOCParser.parseAreaToc(source, layout, master.area2chToc1Lsn)
            ?: SACDTOCParser.parseAreaToc(source, layout, master.area2chToc2Lsn)
        val mcArea = SACDTOCParser.parseAreaToc(source, layout, master.areaMcToc1Lsn)
            ?: SACDTOCParser.parseAreaToc(source, layout, master.areaMcToc2Lsn)

        val areas = listOfNotNull(stereoArea, mcArea)
        val areaLabels = areas.map { it.areaType.label }
        val discName = master.albumTitle.ifBlank { fileName.substringBeforeLast('.') }
        val tracks = mutableListOf<DiscTrack>()
        val limitations = mutableListOf<String>()
        var globalIdx = 1

        for (area in areas) {
            if (area.isDstCompressed && !NativeLibraryRegistry.isNativeBridgeLoaded) {
                limitations.add("${area.areaType.label} area uses DST compression. DST decoding requires FFmpeg 9.1 native library (-PenableNativeBuild=true).")
            }
            for (tr in area.tracks) {
                val telemetry = AudioSourceTelemetry(
                    sourceFormat = if (area.isDstCompressed) "DST (Compressed DSD)" else "DSD",
                    sourceRateLabel = area.dsdRateLabel,
                    sourceChannels = area.speakerConfig,
                    bitDepthLabel = "1-bit",
                    areaOrGroup = area.areaType.label,
                    isCompressed = area.isDstCompressed
                )
                tracks.add(
                    DiscTrack(
                        number = globalIdx++,
                        title = tr.title,
                        performer = master.albumArtist,
                        album = discName,
                        durationMs = tr.durationMs,
                        sizeBytes = tr.lengthSectors * layout.sectorSize.toLong(),
                        isAudio = true,
                        groupOrArea = area.areaType.label,
                        sourceSpec = PlayableSourceSpec(
                            uri = uri,
                            title = tr.title,
                            mimeType = "audio/wav",
                            streamMode = PlaybackStreamMode.STANDARD_URI,
                            sectorSize = layout.sectorSize,
                            sectorDataOffset = layout.dataOffset,
                            startLba = tr.startLsn,
                            isAudioOnly = true,
                            audioTelemetry = telemetry
                        ),
                        streams = listOf(
                            DiscStreamInfo(
                                index = 0,
                                kind = StreamKind.AUDIO,
                                codec = telemetry.sourceFormat,
                                details = "${area.dsdRateLabel} • ${area.speakerConfig} • ${area.areaType.label}"
                            )
                        ),
                        metadataNote = "${area.dsdRateLabel} • ${area.speakerConfig}" +
                            if (area.isDstCompressed) " • DST requires native decoder" else ""
                    )
                )
            }
        }

        limitations.add("Native FFmpeg SACD demuxer handles full packet extraction when built with -PenableNativeBuild=true. DoP USB exclusive output is unverified on stock Android.")

        return DiscParseResult(
            discName = discName,
            discType = DiscType.SACD,
            imageFormat = imageFormat,
            filesystem = FilesystemType.SCARLET_BOOK_SACD,
            sourceUri = uri,
            isTreeUri = false,
            totalSizeBytes = source.size,
            volumeId = master.albumCatalogNumber,
            publisherId = master.albumArtist,
            sectorSize = layout.sectorSize,
            tracks = tracks,
            availableGroupsOrAreas = areaLabels,
            streams = tracks.firstOrNull()?.streams ?: emptyList(),
            limitations = limitations,
            metadataPairs = buildList {
                add("Layout" to layout.modeLabel)
                add("SACD Version" to "${master.majorVersion}.${master.minorVersion}")
                if (master.albumCatalogNumber.isNotBlank()) add("Catalog" to master.albumCatalogNumber)
                if (master.albumArtist.isNotBlank()) add("Artist" to master.albumArtist)
                add("Audio Areas" to areaLabels.joinToString(", ").ifBlank { "None" })
            }
        )
    }

    fun parseStandaloneDsdFile(
        uri: Uri,
        source: RandomAccessSource,
        fileName: String
    ): DiscParseResult? {
        val header = DSDDecoder.parseDsfHeader(source)
            ?: DSDDecoder.parseDsdiffHeader(source)
            ?: return null

        val outRate = DSDDecoder.outputPcmSampleRate(header.sampleRateHz)
        val telemetry = AudioSourceTelemetry(
            sourceFormat = if (header.isDstCompressed) "DST (${header.containerFormat})" else "DSD (${header.containerFormat})",
            sourceRateLabel = header.dsdRateLabel,
            sourceChannels = header.channelLabel,
            bitDepthLabel = "1-bit",
            areaOrGroup = if (header.channels > 2) "Multichannel" else "Stereo",
            isCompressed = header.isDstCompressed
        )

        val limitations = buildList {
            if (header.isDstCompressed) {
                add("This DSDIFF (.dff) file uses DST compression. DST frame decoding requires the native FFmpeg/DST decoder (-PenableNativeBuild=true).")
            } else if (header.containerFormat == "DSF") {
                add("Uncompressed DSF stream decoded in real time to ${outRate} Hz 16-bit PCM using the FIR low-pass decimator.")
            } else {
                add("DSDIFF uncompressed stream detected; DSF plays directly via real-time PCM conversion.")
            }
        }

        val track = DiscTrack(
            number = 1,
            title = fileName.substringBeforeLast('.'),
            durationMs = header.durationMs,
            sizeBytes = source.size,
            isAudio = true,
            groupOrArea = telemetry.areaOrGroup,
            sourceSpec = PlayableSourceSpec(
                uri = uri,
                title = fileName,
                mimeType = "audio/wav",
                streamMode = if (!header.isDstCompressed && header.containerFormat == "DSF") {
                    PlaybackStreamMode.DSD_TO_PCM_WAV
                } else PlaybackStreamMode.STANDARD_URI,
                isAudioOnly = true,
                audioTelemetry = telemetry
            ),
            streams = listOf(
                DiscStreamInfo(
                    index = 0,
                    kind = StreamKind.AUDIO,
                    codec = telemetry.sourceFormat,
                    details = "${header.dsdRateLabel} (${header.sampleRateHz} Hz) • ${header.channelLabel}"
                )
            ),
            metadataNote = "${header.dsdRateLabel} • ${header.channelLabel} • ${FormatUtils.formatFileSize(source.size)}"
        )

        return DiscParseResult(
            discName = fileName.substringBeforeLast('.'),
            discType = DiscType.SACD,
            imageFormat = DiscImageFormat.SINGLE_FILE,
            filesystem = FilesystemType.DSD_STREAM,
            sourceUri = uri,
            isTreeUri = false,
            totalSizeBytes = source.size,
            tracks = listOf(track),
            availableGroupsOrAreas = listOf(telemetry.areaOrGroup),
            streams = track.streams,
            limitations = limitations,
            metadataPairs = listOf(
                "Container" to header.containerFormat,
                "DSD Rate" to "${header.dsdRateLabel} (${header.sampleRateHz} Hz)",
                "Channels" to header.channelLabel,
                "Compression" to if (header.isDstCompressed) "DST" else "Uncompressed DSD"
            )
        )
    }
}

class SacdFolderHandler : DiscFormatHandler {
    override val formatId: String = "sacd_dsd"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean {
        val files = entries.filter { !it.isDirectory }
        if (files.isEmpty()) return false
        val dsdCount = files.count { FormatUtils.fileExtension(it.name) in setOf("dsf", "dff") }
        return dsdCount > 0
    }

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult? {
        val dsdFiles = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) in setOf("dsf", "dff")
        }.sortedBy { it.name.lowercase() }
        if (dsdFiles.isEmpty()) return null

        val tracks = dsdFiles.mapIndexed { idx, file ->
            val ext = FormatUtils.fileExtension(file.name)
            DiscTrack(
                number = idx + 1,
                title = file.name.substringBeforeLast('.'),
                album = rootName,
                sizeBytes = file.sizeBytes,
                isAudio = true,
                groupOrArea = "Stereo",
                sourceSpec = PlayableSourceSpec(
                    uri = file.uri,
                    title = file.name,
                    mimeType = "audio/wav",
                    streamMode = if (ext == "dsf") PlaybackStreamMode.DSD_TO_PCM_WAV else PlaybackStreamMode.STANDARD_URI,
                    isAudioOnly = true,
                    audioTelemetry = AudioSourceTelemetry("DSD (${ext.uppercase()})", "DSD64+", "Auto", "1-bit", "Stereo")
                )
            )
        }
        return DiscParseResult(
            discName = rootName,
            discType = DiscType.SACD,
            imageFormat = DiscImageFormat.DIRECTORY,
            filesystem = FilesystemType.DSD_STREAM,
            sourceUri = treeUri,
            isTreeUri = true,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            tracks = tracks,
            availableGroupsOrAreas = listOf("Stereo"),
            entries = entries.map {
                val ext = FormatUtils.fileExtension(it.name)
                DiscEntry(it.name, it.relativePath, it.isDirectory, it.sizeBytes, it.lastModified, it.uri, isPlayableMedia = ext in setOf("dsf", "dff"), isAudio = ext in setOf("dsf", "dff"))
            }
        )
    }
}
