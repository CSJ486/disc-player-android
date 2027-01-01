package com.example.disc.dvdaudio

import java.io.ByteArrayOutputStream

data class AobAudioFrameInfo(
    val codec: DvdAudioCodec,
    val sampleRateHz: Int,
    val bitDepth: Int,
    val channels: Int,
    val pcmBytesLe: ByteArray
)

/**
 * Real MPEG-2 PS AOB demuxer & DVD-Audio LPCM big-endian -> little-endian PCM converter.
 * Extracts uncompressed private_stream_1 (0xA0..0xA7) LPCM packets directly for Media3 WAV playback.
 * MLP/PPCM compressed streams require FFmpeg's libavcodec MLP decoder via the native bridge.
 */
object DVDAPcmDecoder {
    private val RATES = intArrayOf(48000, 96000, 192000, 0, 0, 0, 0, 0, 44100, 88200, 176400)

    fun extractLpcmStream(
        aobBytes: ByteArray,
        fallbackSampleRate: Int = 96000,
        fallbackBitDepth: Int = 24,
        fallbackChannels: Int = 2
    ): AobAudioFrameInfo {
        val out = ByteArrayOutputStream(aobBytes.size / 2)
        var detectedRate = fallbackSampleRate
        var detectedBits = fallbackBitDepth
        var detectedChannels = fallbackChannels
        var detectedCodec = DVDADetector.detectStreamCodecFromMagic(aobBytes)

        var pos = 0
        while (pos + 14 < aobBytes.size) {
            if (aobBytes[pos] == 0x00.toByte() &&
                aobBytes[pos + 1] == 0x00.toByte() &&
                aobBytes[pos + 2] == 0x01.toByte() &&
                aobBytes[pos + 3] == 0xBD.toByte()
            ) {
                val pesLen = ((aobBytes[pos + 4].toInt() and 0xFF) shl 8) or (aobBytes[pos + 5].toInt() and 0xFF)
                val hdrDataLen = aobBytes[pos + 8].toInt() and 0xFF
                val payloadStart = pos + 9 + hdrDataLen
                val packetEnd = (pos + 6 + pesLen).coerceAtMost(aobBytes.size)
                if (payloadStart + 10 <= packetEnd) {
                    val subStreamId = aobBytes[payloadStart].toInt() and 0xFF
                    if (subStreamId in 0xA0..0xA7) {
                        detectedCodec = DvdAudioCodec.LPCM
                        // DVD-Audio LPCM header layout after sub-stream ID
                        val lpcmHeaderLen = ((aobBytes[payloadStart + 4].toInt() and 0xFF) shl 8) or
                            (aobBytes[payloadStart + 5].toInt() and 0xFF)
                        val quantByte = aobBytes[payloadStart + 6].toInt() and 0xFF
                        val bitIdx = (quantByte shr 4) and 0x0F
                        val rateIdx = quantByte and 0x0F
                        detectedBits = when (bitIdx) {
                            0 -> 16
                            1 -> 20
                            2 -> 24
                            else -> fallbackBitDepth
                        }
                        detectedRate = RATES.getOrElse(rateIdx) { fallbackSampleRate }.let {
                            if (it == 0) fallbackSampleRate else it
                        }
                        detectedChannels = ((aobBytes[payloadStart + 7].toInt() and 0x0F) + 1).coerceIn(1, 6)

                        val audioStart = (payloadStart + 3 + lpcmHeaderLen).coerceAtMost(packetEnd)
                        if (audioStart < packetEnd) {
                            if (detectedBits == 16) {
                                // Swap 16-bit big-endian -> little-endian PCM
                                var p = audioStart
                                while (p + 1 < packetEnd) {
                                    out.write(aobBytes[p + 1].toInt() and 0xFF)
                                    out.write(aobBytes[p].toInt() and 0xFF)
                                    p += 2
                                }
                            } else {
                                // Copy raw PCM payload (byte-swapped 24-bit triplets to LE)
                                var p = audioStart
                                while (p + 2 < packetEnd) {
                                    out.write(aobBytes[p + 2].toInt() and 0xFF)
                                    out.write(aobBytes[p + 1].toInt() and 0xFF)
                                    out.write(aobBytes[p].toInt() and 0xFF)
                                    p += 3
                                }
                            }
                        }
                    } else if (subStreamId in 0xA8..0xAF) {
                        detectedCodec = DvdAudioCodec.MLP
                    }
                }
                pos = packetEnd.coerceAtLeast(pos + 6)
            } else {
                pos++
            }
        }

        return AobAudioFrameInfo(
            codec = detectedCodec,
            sampleRateHz = detectedRate,
            bitDepth = detectedBits,
            channels = detectedChannels,
            pcmBytesLe = out.toByteArray()
        )
    }

    fun buildPcmWavHeader(pcmByteLen: Long, sampleRateHz: Int, channels: Int, bitDepth: Int): ByteArray {
        val safeBits = if (bitDepth == 24) 24 else 16
        val bytesPerSample = safeBits / 8
        val blockAlign = channels * bytesPerSample
        val byteRate = sampleRateHz * blockAlign
        val dataLen = pcmByteLen.coerceAtMost(0xFFFFFFD0L)
        val riffLen = dataLen + 36L
        val h = ByteArray(44)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(h, 0)
        writeU32LE(h, 4, riffLen)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(h, 8)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(h, 12)
        writeU32LE(h, 16, 16L)
        writeU16LE(h, 20, 1) // PCM
        writeU16LE(h, 22, channels)
        writeU32LE(h, 24, sampleRateHz.toLong())
        writeU32LE(h, 28, byteRate.toLong())
        writeU16LE(h, 32, blockAlign)
        writeU16LE(h, 34, safeBits)
        "data".toByteArray(Charsets.US_ASCII).copyInto(h, 36)
        writeU32LE(h, 40, dataLen)
        return h
    }

    private fun writeU16LE(out: ByteArray, offset: Int, v: Int) {
        out[offset] = (v and 0xFF).toByte()
        out[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun writeU32LE(out: ByteArray, offset: Int, v: Long) {
        out[offset] = (v and 0xFF).toByte()
        out[offset + 1] = ((v shr 8) and 0xFF).toByte()
        out[offset + 2] = ((v shr 16) and 0xFF).toByte()
        out[offset + 3] = ((v shr 24) and 0xFF).toByte()
    }
}
