package com.example.disc

import android.net.Uri

enum class DiscType(val displayName: String, val shortLabel: String) {
    VCD("Video CD (VCD)", "VCD"),
    SVCD("Super Video CD (SVCD)", "SVCD"),
    DVD_VIDEO("DVD-Video", "DVD"),
    DVD_AUDIO("DVD-Audio", "DVD-A"),
    BLU_RAY("Blu-ray Disc", "BDMV"),
    AUDIO_CD("Audio CD", "CD-DA"),
    SACD("Super Audio CD", "SACD"),
    DATA_DISC("Data Disc", "DATA"),
    MEDIA_FILE("Multimedia File", "MEDIA"),
    UNKNOWN("Unknown Format", "UNK")
}

enum class DiscImageFormat(val displayName: String) {
    ISO("ISO Image (.iso)"),
    BIN_CUE("BIN/CUE Image (.bin/.cue)"),
    CUE_SHEET("CUE Sheet (.cue)"),
    IMG("Raw Disc Image (.img)"),
    NRG("Nero Image (.nrg)"),
    CCD("CloneCD Descriptor (.ccd)"),
    DIRECTORY("Disc Directory"),
    SINGLE_FILE("Local Media File")
}

enum class FilesystemType(val displayName: String) {
    ISO_9660("ISO 9660"),
    JOLIET("ISO 9660 + Joliet"),
    UDF("UDF"),
    ISO_UDF_HYBRID("Hybrid ISO 9660 / UDF"),
    RED_BOOK_CDDA("Red Book CD-DA"),
    SCARLET_BOOK_SACD("Scarlet Book SACD"),
    DVD_AUDIO_UDF("DVD-Audio (AUDIO_TS)"),
    DSD_STREAM("DSD Audio Stream (DSF/DFF)"),
    ANDROID_SAF_FOLDER("Android SAF Directory"),
    DIRECT_FILE("Direct Media Stream"),
    UNRECOGNIZED("Unrecognized")
}

enum class PlaybackStreamMode {
    STANDARD_URI,
    ISO_SUBFILE,
    CDDA_BIN_RANGE,
    CDXA_DAT_STRIP,
    M2TS_192_STRIP,
    AOB_LPCM_WAV,
    DSD_TO_PCM_WAV
}

data class AudioSourceTelemetry(
    val sourceFormat: String,
    val sourceRateLabel: String,
    val sourceChannels: String,
    val bitDepthLabel: String = "",
    val areaOrGroup: String = "",
    val isCompressed: Boolean = false
)

data class PlayableSourceSpec(
    val uri: Uri,
    val title: String,
    val mimeType: String? = null,
    val streamMode: PlaybackStreamMode = PlaybackStreamMode.STANDARD_URI,
    val byteOffset: Long = 0L,
    val byteLength: Long = -1L,
    val sectorSize: Int = 2048,
    val sectorDataOffset: Int = 0,
    val startLba: Long = 0L,
    val fileLength: Long = -1L,
    val initialSeekMs: Long = 0L,
    val isAudioOnly: Boolean = false,
    val audioTelemetry: AudioSourceTelemetry? = null
)

data class DiscEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long = 0L,
    val uri: Uri? = null,
    val startLba: Long = 0L,
    val isPlayableMedia: Boolean = false,
    val isAudio: Boolean = false,
    val mimeType: String? = null
)

data class DiscChapter(
    val number: Int,
    val title: String,
    val startMs: Long,
    val durationMs: Long = 0L
)

data class DiscStreamInfo(
    val index: Int,
    val kind: StreamKind,
    val codec: String,
    val language: String = "und",
    val details: String = "",
    val pid: Int? = null
)

enum class StreamKind { VIDEO, AUDIO, SUBTITLE }

data class DiscTrack(
    val number: Int,
    val title: String,
    val performer: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val isAudio: Boolean = false,
    val sourceSpec: PlayableSourceSpec,
    val chapters: List<DiscChapter> = emptyList(),
    val streams: List<DiscStreamInfo> = emptyList(),
    val metadataNote: String = "",
    val groupOrArea: String = ""
)

data class DiscParseResult(
    val discName: String,
    val discType: DiscType,
    val imageFormat: DiscImageFormat,
    val filesystem: FilesystemType,
    val sourceUri: Uri,
    val isTreeUri: Boolean,
    val totalSizeBytes: Long = -1L,
    val volumeId: String = "",
    val systemId: String = "",
    val publisherId: String = "",
    val sectorSize: Int = 2048,
    val tracks: List<DiscTrack> = emptyList(),
    val availableGroupsOrAreas: List<String> = emptyList(),
    val entries: List<DiscEntry> = emptyList(),
    val streams: List<DiscStreamInfo> = emptyList(),
    val limitations: List<String> = emptyList(),
    val metadataPairs: List<Pair<String, String>> = emptyList(),
    val isDrmProtected: Boolean = false,
    val protectionMessage: String? = null
)

sealed class DiscLoadState {
    data object Idle : DiscLoadState()
    data class Loading(val label: String) : DiscLoadState()
    data class Loaded(val disc: DiscParseResult) : DiscLoadState()
    data class Error(val title: String, val message: String, val recoverable: Boolean = true) : DiscLoadState()
}

enum class DiscSortOption(val label: String) {
    NAME("Name"),
    TYPE("Type"),
    SIZE("Size"),
    DATE("Date")
}
