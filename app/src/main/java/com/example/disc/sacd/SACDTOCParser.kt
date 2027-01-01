package com.example.disc.sacd

import com.example.iso.Iso9660Parser
import com.example.storage.RandomAccessSource

data class SacdMasterToc(
    val signature: String,
    val majorVersion: Int,
    val minorVersion: Int,
    val albumCatalogNumber: String,
    val albumTitle: String,
    val albumArtist: String,
    val area2chToc1Lsn: Long,
    val area2chToc2Lsn: Long,
    val areaMcToc1Lsn: Long,
    val areaMcToc2Lsn: Long,
    val discSetSize: Int,
    val discSequenceNumber: Int
)

enum class SacdAreaType(val label: String) {
    STEREO("Stereo"),
    MULTICHANNEL("Multichannel")
}

data class SacdTrackEntry(
    val number: Int,
    val title: String,
    val startLsn: Long,
    val lengthSectors: Long,
    val startMs: Long,
    val durationMs: Long
)

data class SacdAreaToc(
    val areaType: SacdAreaType,
    val sampleFrequencyHz: Long,
    val frameFormat: Int, // 0 = DSD_3_in_14, 2 = DST, 3 = DSD_3_in_16
    val channels: Int,
    val speakerConfig: String,
    val trackCount: Int,
    val totalPlayTimeMs: Long,
    val tracks: List<SacdTrackEntry>
) {
    val isDstCompressed: Boolean get() = frameFormat == 2
    val dsdRateLabel: String
        get() = when {
            sampleFrequencyHz >= 11_000_000L -> "DSD256"
            sampleFrequencyHz >= 5_500_000L -> "DSD128"
            else -> "DSD64"
        }
}

/**
 * Real binary Scarlet Book SACD Master TOC ("SACDMTOC") and Area TOC ("TWOCHTOC"/"MULCHTOC") parser.
 */
object SACDTOCParser {
    fun parseMasterToc(source: RandomAccessSource, layout: SacdLayoutDetection): SacdMasterToc? {
        val pos = SACDDetector.MASTER_TOC_LSN * layout.sectorSize.toLong() + layout.dataOffset.toLong()
        val toc = source.readExact(pos, 2048)
        if (toc.size < 128) return null
        val sig = String(toc, 0, 8, Charsets.US_ASCII)
        if (sig != SACDDetector.MASTER_TOC_MAGIC) return null

        val major = toc[8].toInt() and 0xFF
        val minor = toc[9].toInt() and 0xFF
        val catalog = String(toc, 16, 16, Charsets.ISO_8859_1).trim('\u0000', ' ')
        val discSetSize = readU16BE(toc, 42).coerceAtLeast(1)
        val discSeqNum = readU16BE(toc, 44).coerceAtLeast(1)

        val area2chToc1 = Iso9660Parser.readU32BE(toc, 64)
        val area2chToc2 = Iso9660Parser.readU32BE(toc, 68)
        val areaMcToc1 = Iso9660Parser.readU32BE(toc, 72)
        val areaMcToc2 = Iso9660Parser.readU32BE(toc, 76)

        // Optional album text stored in Master_Text sector (LSN 511)
        var albumTitle = ""
        var albumArtist = ""
        val textPos = (SACDDetector.MASTER_TOC_LSN + 1L) * layout.sectorSize.toLong() + layout.dataOffset.toLong()
        if (textPos + 128L <= source.size) {
            val textSec = source.readExact(textPos, 2048)
            if (textSec.size >= 64 && String(textSec, 0, 8, Charsets.US_ASCII) == "SACDText") {
                val titleOff = readU16BE(textSec, 16)
                val artistOff = readU16BE(textSec, 18)
                if (titleOff in 32 until textSec.size) albumTitle = readNullTerm(textSec, titleOff)
                if (artistOff in 32 until textSec.size) albumArtist = readNullTerm(textSec, artistOff)
            }
        }

        return SacdMasterToc(
            signature = sig,
            majorVersion = major,
            minorVersion = minor,
            albumCatalogNumber = catalog,
            albumTitle = albumTitle,
            albumArtist = albumArtist,
            area2chToc1Lsn = area2chToc1,
            area2chToc2Lsn = area2chToc2,
            areaMcToc1Lsn = areaMcToc1,
            areaMcToc2Lsn = areaMcToc2,
            discSetSize = discSetSize,
            discSequenceNumber = discSeqNum
        )
    }

    fun parseAreaToc(source: RandomAccessSource, layout: SacdLayoutDetection, areaLsn: Long): SacdAreaToc? {
        if (areaLsn <= 0L) return null
        val pos = areaLsn * layout.sectorSize.toLong() + layout.dataOffset.toLong()
        if (pos + 2048L > source.size) return null
        val toc = source.readExact(pos, 2048)
        if (toc.size < 128) return null

        val sig = String(toc, 0, 8, Charsets.US_ASCII)
        val areaType = when (sig) {
            SACDDetector.TWO_CH_TOC_MAGIC -> SacdAreaType.STEREO
            SACDDetector.MUL_CH_TOC_MAGIC -> SacdAreaType.MULTICHANNEL
            else -> return null
        }

        val sampleFreq = Iso9660Parser.readU32BE(toc, 24).takeIf { it > 0 } ?: 2_822_400L
        val frameFormat = toc[28].toInt() and 0x0F
        val channels = (toc[32].toInt() and 0xFF).coerceIn(1, 6).let {
            if (it == 0) if (areaType == SacdAreaType.STEREO) 2 else 6 else it
        }
        val speakerCfg = when {
            areaType == SacdAreaType.STEREO -> "2.0 Stereo"
            channels >= 6 -> "5.1 Surround"
            channels == 5 -> "5.0 Surround"
            channels == 4 -> "4.0 Quad"
            else -> "${channels}.0"
        }

        val totalMins = toc[36].toInt() and 0xFF
        val totalSecs = toc[37].toInt() and 0xFF
        val totalFrames = toc[38].toInt() and 0xFF
        val totalMs = ((totalMins * 60L) + totalSecs) * 1000L + (totalFrames * 1000L / 75L)

        val trackCount = (toc[41].toInt() and 0xFF).coerceIn(0, 255)
        val tracks = mutableListOf<SacdTrackEntry>()

        // Track start/length list resides in Area_TOC sector 1 (SACDTRL1) if present.
        val trlPos = (areaLsn + 1L) * layout.sectorSize.toLong() + layout.dataOffset.toLong()
        val trlSec = if (trlPos + 2048L <= source.size) source.readExact(trlPos, 2048) else ByteArray(0)
        val hasTrl1 = trlSec.size >= 16 && String(trlSec, 0, 8, Charsets.US_ASCII) == "SACDTRL1"

        for (i in 0 until trackCount) {
            val startLsn = if (hasTrl1 && 8 + (i * 4) + 4 <= trlSec.size) {
                Iso9660Parser.readU32BE(trlSec, 8 + i * 4)
            } else 0L
            val lenSectors = if (hasTrl1 && 1028 + (i * 4) + 4 <= trlSec.size) {
                Iso9660Parser.readU32BE(trlSec, 1028 + i * 4)
            } else 0L
            val avgDur = if (trackCount > 0 && totalMs > 0) totalMs / trackCount else 0L
            tracks.add(
                SacdTrackEntry(
                    number = i + 1,
                    title = "${areaType.label} Track ${(i + 1).toString().padStart(2, '0')}",
                    startLsn = startLsn,
                    lengthSectors = lenSectors,
                    startMs = avgDur * i,
                    durationMs = avgDur
                )
            )
        }

        return SacdAreaToc(
            areaType = areaType,
            sampleFrequencyHz = sampleFreq,
            frameFormat = frameFormat,
            channels = channels,
            speakerConfig = speakerCfg,
            trackCount = trackCount,
            totalPlayTimeMs = totalMs,
            tracks = tracks
        )
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readNullTerm(bytes: ByteArray, start: Int): String {
        var end = start
        while (end < bytes.size && bytes[end] != 0.toByte() && end - start < 200) end++
        return String(bytes, start, end - start, Charsets.ISO_8859_1).trim()
    }
}
