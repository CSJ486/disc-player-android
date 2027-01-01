package com.example.disc.dvdaudio

import com.example.iso.Iso9660Parser

data class DvdaAmgiInfo(
    val signature: String,
    val specVersion: String,
    val numAudioTitleSets: Int,
    val numVideoTitleSets: Int,
    val hasSamg: Boolean
)

data class DvdaSamgTrack(
    val groupNumber: Int,
    val trackNumber: Int,
    val startSector: Long,
    val endSector: Long,
    val durationMs: Long
)

data class DvdaAtsInfo(
    val signature: String,
    val specVersion: String,
    val sampleRateHz: Int,
    val bitDepth: Int,
    val channels: Int,
    val codec: DvdAudioCodec,
    val trackCount: Int
)

/**
 * Real binary parsers for DVD-Audio IFO tables:
 * - AUDIO_TS.IFO (AMGI: "DVDAUDIO-AMG")
 * - AUDIO_PP.IFO (SAMG: "DVDAUDIO-SAM" / Simple Audio Manager)
 * - ATS_XX_0.IFO (ATSI: "DVDAUDIO-ATS")
 */
object DVDATitleParser {
    private val VALID_SAMPLE_RATES = intArrayOf(48000, 96000, 192000, 0, 0, 0, 0, 0, 44100, 88200, 176400)

    fun parseAmgi(bytes: ByteArray): DvdaAmgiInfo? {
        if (bytes.size < 0x40) return null
        val sig = String(bytes, 0, 12, Charsets.US_ASCII)
        if (sig != DVDADetector.AMGI_MAGIC) return null
        val ver = bytes[0x21].toInt() and 0xFF
        val versionStr = "${ver shr 4}.${ver and 0x0F}"
        val numAts = readU16BE(bytes, 0x3E)
        val numVts = if (bytes.size >= 0x42) readU16BE(bytes, 0x40) else 0
        val samgPresent = bytes.size >= 0xCC && Iso9660Parser.readU32BE(bytes, 0xC8) > 0
        return DvdaAmgiInfo(sig, versionStr, numAts.coerceAtLeast(0), numVts.coerceAtLeast(0), samgPresent)
    }

    fun parseSamg(bytes: ByteArray): List<DvdaSamgTrack> {
        if (bytes.size < 0x10) return emptyList()
        val sig = String(bytes, 0, 12, Charsets.US_ASCII)
        if (sig != DVDADetector.SAMG_MAGIC && !sig.startsWith("DVDAUDIO")) return emptyList()
        val count = readU16BE(bytes, 0x0C).coerceIn(0, 99)
        val tracks = mutableListOf<DvdaSamgTrack>()
        var offset = 0x10
        for (i in 0 until count) {
            if (offset + 16 > bytes.size) break
            val group = (bytes[offset + 1].toInt() and 0xFF).coerceAtLeast(1)
            val track = (bytes[offset + 2].toInt() and 0xFF).coerceAtLeast(i + 1)
            val ptsLength = Iso9660Parser.readU32BE(bytes, offset + 4) // 90 kHz ticks
            val startSector = Iso9660Parser.readU32BE(bytes, offset + 8)
            val endSector = Iso9660Parser.readU32BE(bytes, offset + 12)
            val durationMs = if (ptsLength > 0) ptsLength / 90L else 0L
            tracks.add(DvdaSamgTrack(group, track, startSector, endSector, durationMs))
            offset += 16
        }
        return tracks
    }

    fun parseAtsi(bytes: ByteArray): DvdaAtsInfo? {
        if (bytes.size < 0x220) return null
        val sig = String(bytes, 0, 12, Charsets.US_ASCII)
        if (sig != DVDADetector.ATSI_MAGIC) return null

        val ver = bytes[0x21].toInt() and 0xFF
        val versionStr = "${ver shr 4}.${ver and 0x0F}"

        // Audio stream attribute block at 0x200
        val attr0 = bytes[0x200].toInt() and 0xFF
        val attr1 = bytes[0x201].toInt() and 0xFF
        val attr2 = bytes[0x202].toInt() and 0xFF

        val codec = when ((attr0 shr 4) and 0x0F) {
            0x0A -> DvdAudioCodec.LPCM
            0x0B -> DvdAudioCodec.MLP
            0x0C -> DvdAudioCodec.PPCM
            else -> DvdAudioCodec.LPCM
        }
        val quantBits = (attr1 shr 4) and 0x0F
        val bitDepth = when (quantBits) {
            0 -> 16
            1 -> 20
            2 -> 24
            else -> 16
        }
        val rateCode = attr1 and 0x0F
        val sampleRate = VALID_SAMPLE_RATES.getOrElse(rateCode) { 96000 }.let { if (it == 0) 96000 else it }
        val channels = ((attr2 and 0x07) + 1).coerceIn(1, 6)
        val trackCount = readU16BE(bytes, 0x20E).coerceIn(0, 99)

        return DvdaAtsInfo(
            signature = sig,
            specVersion = versionStr,
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            codec = codec,
            trackCount = trackCount
        )
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
