package com.example.audiocd

import com.example.iso.Iso9660Parser
import com.example.storage.RandomAccessSource

data class WavMetadata(
    val audioFormat: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val dataSizeBytes: Long,
    val durationMs: Long
) {
    val isPcm: Boolean get() = audioFormat == 1
    val summary: String get() = "$sampleRate Hz • $bitsPerSample-bit • ${if (channels == 2) "Stereo" else "${channels}ch"}"
}

object WavHeaderParser {
    fun parse(source: RandomAccessSource): WavMetadata? {
        if (source.size < 44) return null
        val header = source.readExact(0L, minOf(4096, source.size.toInt()))
        if (header.size < 44) return null
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        var offset = 12
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var byteRate = 0
        var bitsPerSample = 0
        var dataSize = -1L

        while (offset + 8 <= header.size) {
            val chunkId = String(header, offset, 4, Charsets.US_ASCII)
            val chunkSize = Iso9660Parser.readU32LE(header, offset + 4)
            val chunkDataStart = offset + 8
            if (chunkId == "fmt " && chunkDataStart + 16 <= header.size) {
                audioFormat = Iso9660Parser.readU16LE(header, chunkDataStart)
                channels = Iso9660Parser.readU16LE(header, chunkDataStart + 2)
                sampleRate = Iso9660Parser.readU32LE(header, chunkDataStart + 4).toInt()
                byteRate = Iso9660Parser.readU32LE(header, chunkDataStart + 8).toInt()
                bitsPerSample = Iso9660Parser.readU16LE(header, chunkDataStart + 14)
            } else if (chunkId == "data") {
                dataSize = chunkSize
                break
            }
            val next = chunkDataStart + chunkSize.toInt() + (chunkSize.toInt() and 1)
            if (next <= offset) break
            offset = next
        }

        if (channels <= 0 || sampleRate <= 0) return null
        val durationMs = if (byteRate > 0 && dataSize > 0) (dataSize * 1000L) / byteRate else 0L
        return WavMetadata(
            audioFormat = audioFormat,
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            dataSizeBytes = dataSize,
            durationMs = durationMs
        )
    }

    /**
     * Builds a canonical 44-byte RIFF/WAVE header for raw Red Book CD-DA audio
     * (44.1 kHz, 16-bit signed little-endian stereo PCM).
     */
    fun buildCdDaWavHeader(pcmByteLength: Long): ByteArray {
        val sampleRate = 44100
        val channels = 2
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val clampedData = pcmByteLength.coerceAtMost(0xFFFFFFD0L)
        val riffSize = clampedData + 36L

        val h = ByteArray(44)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(h, 0)
        writeU32LE(h, 4, riffSize)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(h, 8)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(h, 12)
        writeU32LE(h, 16, 16L)
        writeU16LE(h, 20, 1) // PCM
        writeU16LE(h, 22, channels)
        writeU32LE(h, 24, sampleRate.toLong())
        writeU32LE(h, 28, byteRate.toLong())
        writeU16LE(h, 32, blockAlign)
        writeU16LE(h, 34, bitsPerSample)
        "data".toByteArray(Charsets.US_ASCII).copyInto(h, 36)
        writeU32LE(h, 40, clampedData)
        return h
    }

    private fun writeU16LE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun writeU32LE(out: ByteArray, offset: Int, value: Long) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}
