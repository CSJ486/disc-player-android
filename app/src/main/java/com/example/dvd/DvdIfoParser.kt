package com.example.dvd

import com.example.disc.DiscChapter
import com.example.disc.DiscStreamInfo
import com.example.disc.StreamKind
import com.example.iso.Iso9660Parser
import com.example.storage.FormatUtils

data class DvdVmgInfo(
    val signature: String,
    val specVersion: String,
    val titleSetCount: Int,
    val regionMask: Int
)

data class DvdPgcInfo(
    val pgcNumber: Int,
    val chapterCount: Int,
    val durationMs: Long
)

data class DvdVtsInfo(
    val signature: String,
    val specVersion: String,
    val videoStream: DiscStreamInfo?,
    val audioStreams: List<DiscStreamInfo>,
    val subtitleStreams: List<DiscStreamInfo>,
    val pgcs: List<DvdPgcInfo>,
    val aspectRatio: String
)

/**
 * Real binary parser for DVD-Video VIDEO_TS.IFO (VMG) and VTS_XX_0.IFO (VTS) files.
 * Reference: DVD-Video specification public layout.
 */
object DvdIfoParser {
    private const val VMG_MAGIC = "DVDVIDEO-VMG"
    private const val VTS_MAGIC = "DVDVIDEO-VTS"

    fun parseVmg(bytes: ByteArray): DvdVmgInfo? {
        if (bytes.size < 0x40) return null
        val sig = String(bytes, 0, 12, Charsets.US_ASCII)
        if (sig != VMG_MAGIC) return null
        val verByte = bytes[0x21].toInt() and 0xFF
        val specVersion = "${(verByte shr 4)}.${verByte and 0x0F}"
        val titleSetCount = readU16BE(bytes, 0x3E)
        val regionMask = bytes[0x23].toInt() and 0xFF
        return DvdVmgInfo(sig, specVersion, titleSetCount, regionMask)
    }

    fun parseVts(bytes: ByteArray): DvdVtsInfo? {
        if (bytes.size < 0x300) return null
        val sig = String(bytes, 0, 12, Charsets.US_ASCII)
        if (sig != VTS_MAGIC) return null

        val verByte = bytes[0x21].toInt() and 0xFF
        val specVersion = "${(verByte shr 4)}.${verByte and 0x0F}"

        // Video attributes at 0x200 (2 bytes)
        val vidAttr = readU16BE(bytes, 0x200)
        val codingMode = if (((vidAttr shr 14) and 0x03) == 0) "MPEG-1" else "MPEG-2"
        val tvStandard = if (((vidAttr shr 12) and 0x03) == 0) "NTSC" else "PAL"
        val aspectBits = (vidAttr shr 10) and 0x03
        val aspectRatio = when (aspectBits) {
            0 -> "4:3"
            3 -> "16:9"
            else -> "Unknown"
        }
        val resBits = (vidAttr shr 3) and 0x03
        val resolution = when (tvStandard) {
            "NTSC" -> when (resBits) {
                0 -> "720x480"
                1 -> "704x480"
                2 -> "352x480"
                else -> "352x240"
            }
            else -> when (resBits) {
                0 -> "720x576"
                1 -> "704x576"
                2 -> "352x576"
                else -> "352x288"
            }
        }
        val videoStream = DiscStreamInfo(
            index = 0,
            kind = StreamKind.VIDEO,
            codec = codingMode,
            details = "$tvStandard • $resolution • $aspectRatio"
        )

        // Audio streams count at 0x202, attributes start at 0x204 (8 bytes each, max 8)
        val audioCount = readU16BE(bytes, 0x202).coerceIn(0, 8)
        val audioStreams = mutableListOf<DiscStreamInfo>()
        for (i in 0 until audioCount) {
            val base = 0x204 + (i * 8)
            if (base + 8 > bytes.size) break
            val b0 = bytes[base].toInt() and 0xFF
            val b1 = bytes[base + 1].toInt() and 0xFF
            val audioCodec = when ((b0 shr 5) and 0x07) {
                0 -> "AC-3"
                2 -> "MPEG-1 Audio"
                3 -> "MPEG-2 Ext"
                4 -> "LPCM"
                6 -> "DTS"
                else -> "Audio"
            }
            val channels = (b1 and 0x07) + 1
            val lang = readLangCode(bytes, base + 2)
            audioStreams.add(
                DiscStreamInfo(
                    index = i,
                    kind = StreamKind.AUDIO,
                    codec = audioCodec,
                    language = lang,
                    details = "${channels}ch"
                )
            )
        }

        // Subpicture (subtitle) streams count at 0x254, attributes start at 0x256 (6 bytes each, max 32)
        val subCount = readU16BE(bytes, 0x254).coerceIn(0, 32)
        val subStreams = mutableListOf<DiscStreamInfo>()
        for (i in 0 until subCount) {
            val base = 0x256 + (i * 6)
            if (base + 6 > bytes.size) break
            val lang = readLangCode(bytes, base + 2)
            subStreams.add(
                DiscStreamInfo(
                    index = i,
                    kind = StreamKind.SUBTITLE,
                    codec = "DVD Subpicture (VobSub)",
                    language = lang
                )
            )
        }

        // Program Chain Information Table pointer (in 2048-byte sectors) at 0xCC
        val pgcs = mutableListOf<DvdPgcInfo>()
        val pgcitSector = Iso9660Parser.readU32BE(bytes, 0xCC)
        val pgcitOffset = pgcitSector * 2048L
        if (pgcitSector > 0 && pgcitOffset + 8L <= bytes.size) {
            val tableStart = pgcitOffset.toInt()
            val numPgcs = readU16BE(bytes, tableStart)
            for (p in 0 until numPgcs.coerceAtMost(99)) {
                val entryOffset = tableStart + 8 + (p * 8)
                if (entryOffset + 8 > bytes.size) break
                val pgcRel = Iso9660Parser.readU32BE(bytes, entryOffset + 4).toInt()
                val pgcStart = tableStart + pgcRel
                if (pgcStart + 8 <= bytes.size) {
                    val numPrograms = bytes[pgcStart + 2].toInt() and 0xFF
                    val durationMs = parseBcdPlaybackTimeMs(bytes, pgcStart + 4)
                    if (durationMs > 0 || numPrograms > 0) {
                        pgcs.add(DvdPgcInfo(p + 1, numPrograms.coerceAtLeast(1), durationMs))
                    }
                }
            }
        }

        return DvdVtsInfo(
            signature = sig,
            specVersion = specVersion,
            videoStream = videoStream,
            audioStreams = audioStreams,
            subtitleStreams = subStreams,
            pgcs = pgcs,
            aspectRatio = aspectRatio
        )
    }

    /**
     * Parses DVD-Video BCD playback time (HH:MM:SS:FF) into milliseconds.
     */
    fun parseBcdPlaybackTimeMs(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0L
        val hours = FormatUtils.bcdToInt(bytes[offset])
        val minutes = FormatUtils.bcdToInt(bytes[offset + 1])
        val seconds = FormatUtils.bcdToInt(bytes[offset + 2])
        val frameByte = bytes[offset + 3].toInt() and 0xFF
        val fps = if ((frameByte and 0xC0) == 0xC0) 30 else 25
        val frames = FormatUtils.bcdToInt((frameByte and 0x3F).toByte())
        val totalSeconds = (hours * 3600L) + (minutes * 60L) + seconds
        return (totalSeconds * 1000L) + ((frames * 1000L) / fps)
    }

    /**
     * Inspects MPEG-2 Program Stream pack headers in a VOB sample for CSS scrambling bits.
     * Byte 20 (0x14) of a 2048-byte DVD pack holds PES_scrambling_control in bits 4..5 (0x30).
     * Never attempts to circumvent scrambling.
     */
    fun detectCssScrambling(vobPrefix: ByteArray): Boolean {
        var offset = 0
        var inspectedPacks = 0
        var scrambledPacks = 0
        while (offset + 24 <= vobPrefix.size && inspectedPacks < 32) {
            if (vobPrefix[offset] == 0x00.toByte() &&
                vobPrefix[offset + 1] == 0x00.toByte() &&
                vobPrefix[offset + 2] == 0x01.toByte() &&
                vobPrefix[offset + 3] == 0xBA.toByte()
            ) {
                inspectedPacks++
                // DVD CSS sets PES scrambling bits in byte 20 (offset + 0x14) of the 2048-byte sector
                val scrambleBits = vobPrefix[offset + 0x14].toInt() and 0x30
                if (scrambleBits != 0) {
                    scrambledPacks++
                }
                offset += 2048
            } else {
                offset++
            }
        }
        return scrambledPacks > 0
    }

    fun buildSyntheticChapters(pgc: DvdPgcInfo): List<DiscChapter> {
        if (pgc.chapterCount <= 1) return emptyList()
        val avg = if (pgc.durationMs > 0) pgc.durationMs / pgc.chapterCount else 0L
        return (1..pgc.chapterCount).map { ch ->
            DiscChapter(
                number = ch,
                title = "Chapter $ch",
                startMs = avg * (ch - 1),
                durationMs = avg
            )
        }
    }

    private fun readLangCode(bytes: ByteArray, offset: Int): String {
        val c0 = bytes[offset].toInt() and 0xFF
        val c1 = bytes[offset + 1].toInt() and 0xFF
        return if (c0 in 0x61..0x7A && c1 in 0x61..0x7A) {
            String(byteArrayOf(c0.toByte(), c1.toByte()), Charsets.US_ASCII)
        } else "und"
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
