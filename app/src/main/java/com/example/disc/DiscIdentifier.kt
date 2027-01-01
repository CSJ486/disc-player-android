package com.example.disc

import android.content.Context
import android.net.Uri
import com.example.audiocd.AudioCdHandler
import com.example.audiocd.CueSheetParser
import com.example.audiocd.WavHeaderParser
import com.example.bluray.BlurayHandler
import com.example.dvd.DvdHandler
import com.example.iso.CcdParser
import com.example.iso.Iso9660Parser
import com.example.storage.FormatUtils
import com.example.storage.SafHelper
import com.example.storage.SafRandomAccessSource
import com.example.vcd.VcdInfoParser
import com.example.vcd.VcdSvcdHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

class DiscIdentifier(
    private val handlers: List<DiscFormatHandler> = listOf(
        BlurayHandler(),
        com.example.disc.dvdaudio.DVDAManager(),
        DvdHandler(),
        VcdSvcdHandler(),
        com.example.disc.sacd.SacdFolderHandler(),
        AudioCdHandler()
    )
) {
    suspend fun loadFolder(context: Context, treeUri: Uri): DiscLoadState = withContext(Dispatchers.IO) {
        try {
            val (rootName, entries) = SafHelper.scanTree(context, treeUri)
            if (entries.isEmpty()) {
                return@withContext DiscLoadState.Error(
                    title = "Empty Folder",
                    message = "The selected folder is empty or cannot be listed. Check SAF folder permissions."
                )
            }

            // Dispatch to the first matching specialized handler (Blu-ray, DVD, VCD/SVCD, Audio CD).
            for (handler in handlers) {
                if (handler.canHandleDirectory(entries)) {
                    val parsed = handler.parseDirectory(context, treeUri, rootName, entries)
                    if (parsed != null) {
                        return@withContext DiscLoadState.Loaded(parsed)
                    }
                }
            }

            // Fallback: Data Disc / general multimedia folder.
            val discEntries = entries.map {
                val ext = FormatUtils.fileExtension(it.name)
                val isVid = !it.isDirectory && ext in FormatUtils.VIDEO_EXTENSIONS
                val isAud = !it.isDirectory && ext in FormatUtils.AUDIO_EXTENSIONS
                DiscEntry(
                    name = it.name,
                    relativePath = it.relativePath,
                    isDirectory = it.isDirectory,
                    sizeBytes = it.sizeBytes,
                    lastModifiedMs = it.lastModified,
                    uri = it.uri,
                    isPlayableMedia = isVid || isAud,
                    isAudio = isAud,
                    mimeType = it.mimeType ?: Iso9660Parser.guessMimeType(ext)
                )
            }

            val playable = discEntries.filter { it.isPlayableMedia && it.uri != null }
            val tracks = playable.mapIndexed { idx, entry ->
                DiscTrack(
                    number = idx + 1,
                    title = entry.name.substringBeforeLast('.'),
                    album = rootName,
                    sizeBytes = entry.sizeBytes,
                    isAudio = entry.isAudio,
                    sourceSpec = PlayableSourceSpec(
                        uri = entry.uri!!,
                        title = entry.name,
                        mimeType = entry.mimeType,
                        isAudioOnly = entry.isAudio
                    )
                )
            }

            DiscLoadState.Loaded(
                DiscParseResult(
                    discName = rootName,
                    discType = DiscType.DATA_DISC,
                    imageFormat = DiscImageFormat.DIRECTORY,
                    filesystem = FilesystemType.ANDROID_SAF_FOLDER,
                    sourceUri = treeUri,
                    isTreeUri = true,
                    totalSizeBytes = entries.sumOf { it.sizeBytes },
                    tracks = tracks,
                    entries = discEntries,
                    metadataPairs = listOf(
                        "Files" to entries.count { !it.isDirectory }.toString(),
                        "Folders" to entries.count { it.isDirectory }.toString(),
                        "Playable Media" to tracks.size.toString()
                    )
                )
            )
        } catch (e: SecurityException) {
            DiscLoadState.Error("Permission Denied", "Unable to access the selected folder: ${e.message ?: "Read permission missing."}")
        } catch (e: IOException) {
            DiscLoadState.Error("Folder Read Error", e.message ?: "Could not read directory contents.")
        } catch (e: OutOfMemoryError) {
            DiscLoadState.Error("Insufficient Memory", "The selected folder contains too many entries to load into memory.")
        } catch (e: Exception) {
            DiscLoadState.Error("Unexpected Error", e.message ?: "Failed to inspect folder.")
        }
    }

    suspend fun loadDocument(context: Context, uri: Uri, forceMediaFile: Boolean = false): DiscLoadState = withContext(Dispatchers.IO) {
        try {
            val fileName = SafHelper.queryDisplayName(context, uri)
            val ext = FormatUtils.fileExtension(fileName)

            if (!forceMediaFile) {
                when (ext) {
                    "cue" -> return@withContext parseCueDocument(context, uri, fileName)
                    "ccd" -> return@withContext parseCcdDocument(context, uri, fileName)
                    "iso", "bin", "img", "nrg" -> return@withContext parseDiscImage(context, uri, fileName, ext)
                    "dsf", "dff" -> {
                        SafRandomAccessSource.open(context, uri, fileName).use { src ->
                            com.example.disc.sacd.SACDManager.parseStandaloneDsdFile(uri, src, fileName)?.let {
                                return@withContext DiscLoadState.Loaded(it)
                            }
                        }
                    }
                    "aob" -> {
                        val prefix = runCatching { SafHelper.readBytesPrefix(context, uri, 64 * 1024) }.getOrNull()
                        val codec = prefix?.let { com.example.disc.dvdaudio.DVDADetector.detectStreamCodecFromMagic(it) }
                            ?: com.example.disc.dvdaudio.DvdAudioCodec.UNKNOWN
                        val isMlp = codec == com.example.disc.dvdaudio.DvdAudioCodec.MLP
                        val size = SafHelper.queryFileSize(context, uri)
                        return@withContext DiscLoadState.Loaded(
                            DiscParseResult(
                                discName = fileName,
                                discType = DiscType.DVD_AUDIO,
                                imageFormat = DiscImageFormat.SINGLE_FILE,
                                filesystem = FilesystemType.DVD_AUDIO_UDF,
                                sourceUri = uri,
                                isTreeUri = false,
                                totalSizeBytes = size,
                                tracks = listOf(
                                    DiscTrack(
                                        number = 1,
                                        title = fileName.substringBeforeLast('.'),
                                        sizeBytes = size.coerceAtLeast(0L),
                                        isAudio = true,
                                        sourceSpec = PlayableSourceSpec(
                                            uri = uri,
                                            title = fileName,
                                            mimeType = "audio/wav",
                                            streamMode = if (!isMlp) PlaybackStreamMode.AOB_LPCM_WAV else PlaybackStreamMode.STANDARD_URI,
                                            isAudioOnly = true,
                                            audioTelemetry = com.example.disc.AudioSourceTelemetry(codec.displayName, "Up to 192 kHz", "Stereo/MC", "16–24 bit", isCompressed = isMlp)
                                        ),
                                        metadataNote = if (isMlp) "MLP stream requires FFmpeg native decoder (-PenableNativeBuild=true)" else "Uncompressed LPCM AOB stream"
                                    )
                                ),
                                limitations = if (isMlp) listOf("MLP decoding requires FFmpeg native library (-PenableNativeBuild=true).") else emptyList()
                            )
                        )
                    }
                    "ifo" -> return@withContext DiscLoadState.Error(
                        title = "DVD Metadata File (.IFO)",
                        message = "To browse titles and play this DVD-Video or DVD-Audio disc, use 'Open Disc Folder' and select the VIDEO_TS or AUDIO_TS directory containing $fileName."
                    )
                    "mpls", "clpi" -> return@withContext DiscLoadState.Error(
                        title = "Blu-ray Metadata File (.$ext)",
                        message = "To parse playlists and play streams, use 'Open Disc Folder' and select the BDMV directory containing $fileName."
                    )
                }
            }

            // Treat as standalone multimedia file (audio or video).
            val fileSize = SafHelper.queryFileSize(context, uri)
            val isAudio = ext in FormatUtils.AUDIO_EXTENSIONS
            val mime = context.contentResolver.getType(uri) ?: Iso9660Parser.guessMimeType(ext)
            var streamMode = PlaybackStreamMode.STANDARD_URI
            var metadataNote = ""
            val streams = mutableListOf<DiscStreamInfo>()

            if (ext == "dat") {
                val prefix = runCatching { SafHelper.readBytesPrefix(context, uri, 4096) }.getOrNull()
                if (prefix != null && VcdInfoParser.isRiffCdxa(prefix)) {
                    streamMode = PlaybackStreamMode.CDXA_DAT_STRIP
                    metadataNote = "RIFF/CDXA Mode 2 VCD container detected — automatic header strip enabled."
                }
            } else if (ext == "m2ts" || ext == "mts") {
                streamMode = PlaybackStreamMode.M2TS_192_STRIP
                metadataNote = "Blu-ray BDAV 192-byte packet strip enabled when applicable."
            } else if (ext == "wav") {
                runCatching {
                    SafRandomAccessSource.open(context, uri, fileName).use { src ->
                        WavHeaderParser.parse(src)?.let { wav ->
                            metadataNote = wav.summary
                            streams.add(
                                DiscStreamInfo(0, StreamKind.AUDIO, if (wav.isPcm) "PCM WAV" else "WAV (Fmt ${wav.audioFormat})", details = wav.summary)
                            )
                        }
                    }
                }
            }

            val track = DiscTrack(
                number = 1,
                title = fileName.substringBeforeLast('.'),
                sizeBytes = fileSize.coerceAtLeast(0L),
                isAudio = isAudio,
                sourceSpec = PlayableSourceSpec(
                    uri = uri,
                    title = fileName,
                    mimeType = mime ?: if (isAudio) "audio/*" else "video/*",
                    streamMode = streamMode,
                    isAudioOnly = isAudio
                ),
                streams = streams,
                metadataNote = metadataNote
            )

            DiscLoadState.Loaded(
                DiscParseResult(
                    discName = fileName,
                    discType = DiscType.MEDIA_FILE,
                    imageFormat = DiscImageFormat.SINGLE_FILE,
                    filesystem = FilesystemType.DIRECT_FILE,
                    sourceUri = uri,
                    isTreeUri = false,
                    totalSizeBytes = fileSize,
                    tracks = listOf(track),
                    streams = streams,
                    entries = listOf(
                        DiscEntry(
                            name = fileName,
                            relativePath = fileName,
                            isDirectory = false,
                            sizeBytes = fileSize.coerceAtLeast(0L),
                            uri = uri,
                            isPlayableMedia = true,
                            isAudio = isAudio,
                            mimeType = mime
                        )
                    ),
                    metadataPairs = buildList {
                        add("Extension" to ext.uppercase().ifBlank { "FILE" })
                        if (fileSize > 0) add("Size" to FormatUtils.formatFileSize(fileSize))
                        if (metadataNote.isNotBlank()) add("Container" to metadataNote)
                    }
                )
            )
        } catch (e: SecurityException) {
            DiscLoadState.Error("Storage Permission Failed", "Unable to read document URI: ${e.message ?: "Access revoked."}")
        } catch (e: IOException) {
            DiscLoadState.Error("File Read Error", e.message ?: "Unable to read the selected file.")
        } catch (e: Exception) {
            DiscLoadState.Error("Load Error", e.message ?: "Unsupported or damaged file.")
        }
    }

    private fun parseCueDocument(context: Context, uri: Uri, fileName: String): DiscLoadState {
        val text = SafHelper.readTextFile(context, uri)
        val sheet = CueSheetParser.parse(text)
        if (sheet.tracks.isEmpty()) {
            return DiscLoadState.Error(
                title = "Invalid CUE Sheet",
                message = "No valid TRACK entries were found in '$fileName'. Ensure it follows the CDRWIN CUE specification."
            )
        }
        val firstFileRef = sheet.files.firstOrNull()
        val siblingUri = firstFileRef?.let { SafHelper.findSiblingFile(context, uri, it) }

        val limitations = mutableListOf<String>()
        limitations.addAll(sheet.warnings)
        if (siblingUri == null) {
            limitations.add(
                "Android SAF single-file access cannot automatically open sibling file '${firstFileRef ?: "unknown"}'. " +
                    "Use 'Open Disc Folder' on the directory containing both the .cue and .bin/.wav/.flac files to play tracks."
            )
        }

        val tracks = sheet.tracks.map { ct ->
            val ext = FormatUtils.fileExtension(ct.fileName)
            val isRawBin = ext == "bin" && ct.isAudio
            val offset = ct.startFrame * ct.sectorSize.toLong()
            val len = if (ct.endFrame > ct.startFrame) (ct.endFrame - ct.startFrame) * ct.sectorSize.toLong() else -1L
            DiscTrack(
                number = ct.number,
                title = ct.title,
                performer = ct.performer,
                album = sheet.title.ifBlank { fileName.substringBeforeLast('.') },
                durationMs = ct.durationMs,
                sizeBytes = if (len > 0) len else 0L,
                isAudio = ct.isAudio,
                sourceSpec = PlayableSourceSpec(
                    uri = siblingUri ?: uri,
                    title = ct.title,
                    mimeType = if (isRawBin) "audio/wav" else Iso9660Parser.guessMimeType(ext),
                    streamMode = if (isRawBin) PlaybackStreamMode.CDDA_BIN_RANGE else PlaybackStreamMode.STANDARD_URI,
                    byteOffset = if (isRawBin) offset else 0L,
                    byteLength = if (isRawBin) len else -1L,
                    isAudioOnly = ct.isAudio
                ),
                metadataNote = if (siblingUri == null) "Missing sibling track file (${ct.fileName})" else "Offset ${FormatUtils.formatDuration(ct.startMs)}"
            )
        }

        return DiscLoadState.Loaded(
            DiscParseResult(
                discName = sheet.title.ifBlank { fileName.substringBeforeLast('.') },
                discType = DiscType.AUDIO_CD,
                imageFormat = DiscImageFormat.CUE_SHEET,
                filesystem = FilesystemType.RED_BOOK_CDDA,
                sourceUri = uri,
                isTreeUri = false,
                publisherId = sheet.performer,
                sectorSize = 2352,
                tracks = tracks,
                limitations = limitations,
                metadataPairs = buildList {
                    add("Tracks" to tracks.size.toString())
                    add("Referenced Files" to sheet.files.joinToString(", "))
                    if (sheet.catalog.isNotBlank()) add("Catalog" to sheet.catalog)
                }
            )
        )
    }

    private fun parseCcdDocument(context: Context, uri: Uri, fileName: String): DiscLoadState {
        val text = SafHelper.readTextFile(context, uri)
        val ccd = CcdParser.parse(text)
            ?: return DiscLoadState.Error(
                title = "Invalid CloneCD (.ccd) File",
                message = "'$fileName' is missing valid [CloneCD] Version metadata."
            )

        return DiscLoadState.Loaded(
            DiscParseResult(
                discName = fileName.substringBeforeLast('.'),
                discType = DiscType.UNKNOWN,
                imageFormat = DiscImageFormat.CCD,
                filesystem = FilesystemType.UNRECOGNIZED,
                sourceUri = uri,
                isTreeUri = false,
                limitations = listOf(
                    "CloneCD descriptor metadata parsed successfully, but direct sector playback from companion .img/.sub files requires selecting the containing folder via 'Open Disc Folder' or opening the .img file directly."
                ),
                metadataPairs = listOf(
                    "CloneCD Version" to ccd.version.toString(),
                    "Sessions" to ccd.sessionCount.toString(),
                    "Entries" to ccd.trackCount.toString()
                )
            )
        )
    }

    private suspend fun parseDiscImage(
        context: Context,
        uri: Uri,
        fileName: String,
        ext: String
    ): DiscLoadState {
        SafRandomAccessSource.open(context, uri, fileName).use { source ->
            if (source.size <= 0L) {
                return DiscLoadState.Error("Empty Image", "The selected file '$fileName' is 0 bytes or unreadable.")
            }

            // Detect Nero NRG footer accurately.
            if (ext == "nrg") {
                val nrg = Iso9660Parser.detectNrgFooter(source)
                return if (nrg.isNrg) {
                    DiscLoadState.Error(
                        title = "Nero NRG Container (${nrg.version})",
                        message = "Valid Nero image footer detected (index offset 0x${nrg.footerOffset.toString(16).uppercase()}). " +
                            "Full NRG chunk table extraction is not yet verified in this build; convert to standard .iso or .bin/.cue for playback."
                    )
                } else {
                    DiscLoadState.Error(
                        title = "Malformed or Unsupported NRG",
                        message = "'$fileName' does not contain a valid NER5 or NERO image footer."
                    )
                }
            }

            val imgFormat = when (ext) {
                "bin" -> DiscImageFormat.BIN_CUE
                "img" -> DiscImageFormat.IMG
                else -> DiscImageFormat.ISO
            }

            // Check Scarlet Book Super Audio CD (2048-byte & 2064-byte raw sectors) first.
            com.example.disc.sacd.SACDManager.parseSacdIso(uri, source, fileName, imgFormat)?.let {
                return DiscLoadState.Loaded(it)
            }

            val iso = Iso9660Parser.parse(source)
            if (iso != null) {
                for (handler in handlers) {
                    if (handler.canHandleImageEntries(fileName, iso.entries)) {
                        val parsed = handler.parseImage(
                            context = context,
                            uri = uri,
                            source = source,
                            fileName = fileName,
                            imageFormat = imgFormat,
                            filesystem = iso.filesystem,
                            volumeId = iso.volumeId,
                            systemId = iso.systemId,
                            publisherId = iso.publisherId,
                            sectorSize = iso.geometry.sectorSize,
                            dataOffset = iso.geometry.dataOffset,
                            entries = iso.entries
                        )
                        if (parsed != null) return DiscLoadState.Loaded(parsed)
                    }
                }

                // Data Disc ISO
                val playable = iso.entries.filter { it.isPlayableMedia }
                val tracks = playable.mapIndexed { idx, entry ->
                    DiscTrack(
                        number = idx + 1,
                        title = entry.name,
                        album = iso.volumeId.ifBlank { fileName.substringBeforeLast('.') },
                        sizeBytes = entry.sizeBytes,
                        isAudio = entry.isAudio,
                        sourceSpec = PlayableSourceSpec(
                            uri = uri,
                            title = entry.name,
                            mimeType = entry.mimeType,
                            streamMode = PlaybackStreamMode.ISO_SUBFILE,
                            sectorSize = iso.geometry.sectorSize,
                            sectorDataOffset = iso.geometry.dataOffset,
                            startLba = entry.startLba,
                            fileLength = entry.sizeBytes,
                            isAudioOnly = entry.isAudio
                        ),
                        metadataNote = "LBA ${entry.startLba} • ${FormatUtils.formatFileSize(entry.sizeBytes)}"
                    )
                }

                return DiscLoadState.Loaded(
                    DiscParseResult(
                        discName = iso.volumeId.ifBlank { fileName.substringBeforeLast('.') },
                        discType = DiscType.DATA_DISC,
                        imageFormat = imgFormat,
                        filesystem = iso.filesystem,
                        sourceUri = uri,
                        isTreeUri = false,
                        totalSizeBytes = source.size,
                        volumeId = iso.volumeId,
                        systemId = iso.systemId,
                        publisherId = iso.publisherId,
                        sectorSize = iso.geometry.sectorSize,
                        tracks = tracks,
                        entries = iso.entries,
                        limitations = iso.warnings,
                        metadataPairs = buildList {
                            add("Geometry" to iso.geometry.modeLabel)
                            add("Filesystem" to iso.filesystem.displayName)
                            if (iso.volumeId.isNotBlank()) add("Volume Label" to iso.volumeId)
                            if (iso.systemId.isNotBlank()) add("System ID" to iso.systemId)
                            if (iso.publisherId.isNotBlank()) add("Publisher" to iso.publisherId)
                            add("Logical Blocks" to iso.volumeSpaceSizeBlocks.toString())
                            add("Entries" to iso.entries.size.toString())
                        }
                    )
                )
            }

            // Check if pure UDF without ISO 9660 bridge
            if (Iso9660Parser.detectRawUdfOnly(source)) {
                return DiscLoadState.Error(
                    title = "Pure UDF Image Detected",
                    message = "'$fileName' contains a UDF Anchor Volume Descriptor Pointer (sector 256) without an ISO 9660 bridge. " +
                        "Full UDF-only file table parsing (e.g., commercial Blu-ray 2.50 ISOs) is not yet implemented; extract the BDMV or VIDEO_TS folder and open it with 'Open Disc Folder'."
                )
            }

            // Check if raw CD-DA Audio BIN (multiple of 2352 bytes)
            if (ext == "bin" && source.size % 2352L == 0L && source.size >= 2352L * 150L) {
                val durationMs = FormatUtils.framesToMs(source.size / 2352L)
                return DiscLoadState.Loaded(
                    DiscParseResult(
                        discName = fileName.substringBeforeLast('.'),
                        discType = DiscType.AUDIO_CD,
                        imageFormat = DiscImageFormat.BIN_CUE,
                        filesystem = FilesystemType.RED_BOOK_CDDA,
                        sourceUri = uri,
                        isTreeUri = false,
                        totalSizeBytes = source.size,
                        sectorSize = 2352,
                        tracks = listOf(
                            DiscTrack(
                                number = 1,
                                title = "${fileName.substringBeforeLast('.')} (Raw CD-DA)",
                                durationMs = durationMs,
                                sizeBytes = source.size,
                                isAudio = true,
                                sourceSpec = PlayableSourceSpec(
                                    uri = uri,
                                    title = fileName,
                                    mimeType = "audio/wav",
                                    streamMode = PlaybackStreamMode.CDDA_BIN_RANGE,
                                    byteOffset = 0L,
                                    byteLength = source.size,
                                    isAudioOnly = true
                                ),
                                streams = listOf(
                                    DiscStreamInfo(0, StreamKind.AUDIO, "PCM 16-bit 44.1 kHz Stereo", details = "Assumed Red Book CD-DA")
                                ),
                                metadataNote = "No .cue sheet supplied — playing entire raw BIN as a single CD-DA track."
                            )
                        ),
                        limitations = listOf(
                            "No companion .cue file was opened, so individual track boundaries are unavailable. Put the .bin and .cue in a folder and use 'Open Disc Folder' for full track listing."
                        ),
                        metadataPairs = listOf(
                            "Sectors" to (source.size / 2352L).toString(),
                            "Duration" to FormatUtils.formatDuration(durationMs),
                            "Sector Size" to "2352 bytes"
                        )
                    )
                )
            }

            return DiscLoadState.Error(
                title = "Unrecognized Disc Image",
                message = "Could not locate an ISO 9660 volume descriptor, UDF anchor, or valid raw CD-DA sector alignment in '$fileName'. The file may be corrupted or use an unsupported format."
            )
        }
    }
}
