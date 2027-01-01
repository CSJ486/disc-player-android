package com.example.disc.dvdaudio

import com.example.disc.DiscEntry
import com.example.storage.SafFileEntry

object DVDADetector {
    const val AMGI_MAGIC = "DVDAUDIO-AMG"
    const val ATSI_MAGIC = "DVDAUDIO-ATS"
    const val SAMG_MAGIC = "DVDAUDIO-SAM"

    fun isDvdAudioDirectory(entries: List<SafFileEntry>): Boolean {
        val upperNames = entries.map { it.name.uppercase() }.toSet()
        return "AUDIO_TS" in upperNames ||
            "AUDIO_TS.IFO" in upperNames ||
            "AUDIO_PP.IFO" in upperNames ||
            upperNames.any { it.startsWith("ATS_") && (it.endsWith(".IFO") || it.endsWith(".AOB")) }
    }

    fun isHybridWithDvdVideo(entries: List<SafFileEntry>): Boolean {
        val upperNames = entries.map { it.name.uppercase() }.toSet()
        return isDvdAudioDirectory(entries) && ("VIDEO_TS" in upperNames || "VIDEO_TS.IFO" in upperNames)
    }

    fun isDvdAudioImage(entries: List<DiscEntry>): Boolean {
        return entries.any {
            it.name.equals("AUDIO_TS", true) ||
                it.name.equals("AUDIO_TS.IFO", true) ||
                it.relativePath.uppercase().contains("AUDIO_TS/")
        }
    }

    fun detectStreamCodecFromMagic(header: ByteArray): DvdAudioCodec {
        // Check direct MLP major sync word (F8 72 6F BA or F8 72 6F BB)
        for (i in 0..(header.size - 4)) {
            if (header[i] == 0xF8.toByte() && header[i + 1] == 0x72.toByte() && header[i + 2] == 0x6F.toByte()) {
                val sub = header[i + 3].toInt() and 0xFF
                if (sub == 0xBA || sub == 0xBB) return DvdAudioCodec.MLP
            }
        }
        // Check MPEG-2 PS Private Stream 1 (00 00 01 BD) sub-stream ID for DVD-Audio LPCM (0xA0..0xA7) or MLP (0xA1)
        var pos = 0
        while (pos + 16 < header.size) {
            if (header[pos] == 0x00.toByte() && header[pos + 1] == 0x00.toByte() &&
                header[pos + 2] == 0x01.toByte() && header[pos + 3] == 0xBD.toByte()
            ) {
                val hdrDataLen = header[pos + 8].toInt() and 0xFF
                val subIdPos = pos + 9 + hdrDataLen
                if (subIdPos < header.size) {
                    val subId = header[subIdPos].toInt() and 0xFF
                    return when (subId) {
                        in 0xA0..0xA7 -> DvdAudioCodec.LPCM
                        in 0xA8..0xAF -> DvdAudioCodec.MLP
                        else -> DvdAudioCodec.UNKNOWN
                    }
                }
            }
            pos++
        }
        return DvdAudioCodec.UNKNOWN
    }
}

enum class DvdAudioCodec(val displayName: String) {
    LPCM("LPCM (Linear PCM)"),
    MLP("MLP (Meridian Lossless Packing)"),
    PPCM("PPCM (Packed PCM)"),
    UNKNOWN("Unknown AOB Stream")
}
