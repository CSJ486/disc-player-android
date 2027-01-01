package com.example.disc.dvdaudio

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
import com.example.iso.Iso9660Parser
import com.example.nativebridge.NativeLibraryRegistry
import com.example.storage.FormatUtils
import com.example.storage.RandomAccessSource
import com.example.storage.SafFileEntry
import com.example.storage.SafHelper

class DVDAManager : DiscFormatHandler {
    override val formatId: String = "dvd_audio"

    override fun canHandleDirectory(entries: List<SafFileEntry>): Boolean =
        DVDADetector.isDvdAudioDirectory(entries)

    override fun canHandleImageEntries(fileName: String, entries: List<DiscEntry>): Boolean =
        DVDADetector.isDvdAudioImage(entries)

    override suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult {
        val isHybrid = DVDADetector.isHybridWithDvdVideo(entries)
        val amgiFile = entries.firstOrNull { !it.isDirectory && it.name.equals("AUDIO_TS.IFO", true) }
        val amgi = amgiFile?.let {
            runCatching { DVDATitleParser.parseAmgi(SafHelper.readBytesPrefix(context, it.uri, 4096)) }.getOrNull()
        }

        val samgFile = entries.firstOrNull { !it.isDirectory && it.name.equals("AUDIO_PP.IFO", true) }
        val samgTracks = samgFile?.let {
            runCatching { DVDATitleParser.parseSamg(SafHelper.readBytesPrefix(context, it.uri, 16 * 1024)) }.getOrDefault(emptyList())
        } ?: emptyList()

        val atsIfos = entries.filter {
            !it.isDirectory && it.name.uppercase().matches(Regex("ATS_\\d{2}_0\\.IFO"))
        }.sortedBy { it.name.uppercase() }

        val atsMap = linkedMapOf<String, DvdaAtsInfo>()
        for (ifo in atsIfos) {
            val key = ifo.name.uppercase().take(6) // ATS_01
            val bytes = runCatching { SafHelper.readBytesPrefix(context, ifo.uri, 32 * 1024) }.getOrNull()
            bytes?.let { DVDATitleParser.parseAtsi(it) }?.let { atsMap[key] = it }
        }

        val aobFiles = entries.filter {
            !it.isDirectory && FormatUtils.fileExtension(it.name) == "aob"
        }.sortedBy { it.name.uppercase() }

        val groups = linkedSetOf<String>()
        var hasMlpStream = false
        val tracks = aobFiles.mapIndexed { idx, aob ->
            val groupKey = aob.name.uppercase().take(6)
            val groupNum = groupKey.removePrefix("ATS_").toIntOrNull() ?: (idx + 1)
            val groupLabel = "Group $groupNum"
            groups.add(groupLabel)

            val ats = atsMap[groupKey]
            val prefix = runCatching { SafHelper.readBytesPrefix(context, aob.uri, 64 * 1024) }.getOrNull()
            val detectedCodec = prefix?.let { DVDADetector.detectStreamCodecFromMagic(it) } ?: ats?.codec ?: DvdAudioCodec.LPCM
            val isMlp = detectedCodec == DvdAudioCodec.MLP || detectedCodec == DvdAudioCodec.PPCM
            if (isMlp) hasMlpStream = true

            val sampleRate = ats?.sampleRateHz ?: 96000
            val bitDepth = ats?.bitDepth ?: 24
            val channels = ats?.channels ?: 2
            val chanLabel = if (channels == 6) "5.1 Surround" else if (channels == 2) "Stereo" else "${channels}ch"
            val durationMs = samgTracks.getOrNull(idx)?.durationMs ?: 0L

            val telemetry = AudioSourceTelemetry(
                sourceFormat = detectedCodec.displayName,
                sourceRateLabel = "${sampleRate} Hz",
                sourceChannels = chanLabel,
                bitDepthLabel = "$bitDepth-bit",
                areaOrGroup = groupLabel,
                isCompressed = isMlp
            )

            DiscTrack(
                number = idx + 1,
                title = "${groupLabel} • ${aob.name.substringBeforeLast('.')}",
                album = rootName,
                durationMs = durationMs,
                sizeBytes = aob.sizeBytes,
                isAudio = true,
                groupOrArea = groupLabel,
                sourceSpec = PlayableSourceSpec(
                    uri = aob.uri,
                    title = aob.name,
                    mimeType = "audio/wav",
                    streamMode = if (!isMlp) PlaybackStreamMode.AOB_LPCM_WAV else PlaybackStreamMode.STANDARD_URI,
                    isAudioOnly = true,
                    audioTelemetry = telemetry
                ),
                streams = listOf(
                    DiscStreamInfo(
                        index = 0,
                        kind = StreamKind.AUDIO,
                        codec = detectedCodec.displayName,
                        details = "$sampleRate Hz • $bitDepth-bit • $chanLabel"
                    )
                ),
                metadataNote = "$sampleRate Hz • $bitDepth-bit • $chanLabel" +
                    if (isMlp) " • MLP requires FFmpeg native decoder" else " • LPCM direct stream"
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
                isPlayableMedia = !it.isDirectory && (ext == "aob" || ext == "mlp" || ext == "vob"),
                isAudio = !it.isDirectory && (ext == "aob" || ext == "mlp"),
                mimeType = it.mimeType ?: Iso9660Parser.guessMimeType(ext)
            )
        }

        val limitations = buildList {
            if (isHybrid) add("Hybrid DVD-Audio / DVD-Video disc detected (both AUDIO_TS and VIDEO_TS present).")
            if (hasMlpStream && !NativeLibraryRegistry.isNativeBridgeLoaded) {
                add("MLP/PPCM compressed tracks detected. Native FFmpeg 9.1 MLP decoding requires compiling with -PenableNativeBuild=true on an NDK host; uncompressed LPCM .AOB tracks play directly.")
            }
            add("CPPM copy-protection circumvention is not implemented.")
        }

        return DiscParseResult(
            discName = rootName,
            discType = DiscType.DVD_AUDIO,
            imageFormat = DiscImageFormat.DIRECTORY,
            filesystem = FilesystemType.DVD_AUDIO_UDF,
            sourceUri = treeUri,
            isTreeUri = true,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            tracks = tracks,
            availableGroupsOrAreas = groups.toList(),
            entries = discEntries,
            streams = tracks.firstOrNull()?.streams ?: emptyList(),
            limitations = limitations,
            metadataPairs = buildList {
                if (amgi != null) {
                    add("AMGI Spec" to "${amgi.signature} v${amgi.specVersion}")
                    add("Audio Title Sets" to amgi.numAudioTitleSets.toString())
                    if (amgi.numVideoTitleSets > 0) add("Hybrid Video Sets" to amgi.numVideoTitleSets.toString())
                }
                add("SAMG Entries" to samgTracks.size.toString())
                add("Groups" to groups.size.toString())
            }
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
        val aobEntries = entries.filter { !it.isDirectory && FormatUtils.fileExtension(it.name) == "aob" }
            .sortedBy { it.name.uppercase() }
        val groups = linkedSetOf<String>()
        val tracks = aobEntries.mapIndexed { idx, entry ->
            val groupLabel = "Group ${entry.name.uppercase().take(6).removePrefix("ATS_").toIntOrNull() ?: 1}"
            groups.add(groupLabel)
            DiscTrack(
                number = idx + 1,
                title = entry.name,
                album = volumeId.ifBlank { fileName.substringBeforeLast('.') },
                sizeBytes = entry.sizeBytes,
                isAudio = true,
                groupOrArea = groupLabel,
                sourceSpec = PlayableSourceSpec(
                    uri = uri,
                    title = entry.name,
                    mimeType = "audio/wav",
                    streamMode = PlaybackStreamMode.ISO_SUBFILE,
                    sectorSize = sectorSize,
                    sectorDataOffset = dataOffset,
                    startLba = entry.startLba,
                    fileLength = entry.sizeBytes,
                    isAudioOnly = true,
                    audioTelemetry = AudioSourceTelemetry("DVD-Audio AOB", "Up to 192 kHz", "Stereo/MC", "16–24 bit", groupLabel)
                ),
                metadataNote = "LBA ${entry.startLba} • ${FormatUtils.formatFileSize(entry.sizeBytes)}"
            )
        }
        return DiscParseResult(
            discName = volumeId.ifBlank { fileName.substringBeforeLast('.') },
            discType = DiscType.DVD_AUDIO,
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
            availableGroupsOrAreas = groups.toList(),
            entries = entries,
            limitations = listOf(
                "MLP-compressed AOB decoding requires FFmpeg native library (-PenableNativeBuild=true). CPPM encrypted discs are unsupported."
            ),
            metadataPairs = listOf("Format" to "DVD-Audio ISO", "AOB Files" to aobEntries.size.toString())
        )
    }
}
