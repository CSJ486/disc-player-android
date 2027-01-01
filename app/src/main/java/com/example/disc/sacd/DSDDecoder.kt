package com.example.disc.sacd

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.example.iso.Iso9660Parser
import com.example.storage.RandomAccessSource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

data class DsdStreamHeader(
    val containerFormat: String, // "DSF" or "DSDIFF"
    val isDstCompressed: Boolean,
    val sampleRateHz: Long,
    val channels: Int,
    val sampleCountPerChannel: Long,
    val blockSizePerChannel: Int,
    val isLsbFirst: Boolean,
    val dataOffset: Long,
    val dataSizeBytes: Long
) {
    val dsdRateLabel: String
        get() = when {
            sampleRateHz >= 11_000_000L -> "DSD256"
            sampleRateHz >= 5_500_000L -> "DSD128"
            else -> "DSD64"
        }
    val durationMs: Long
        get() = if (sampleRateHz > 0 && sampleCountPerChannel > 0) {
            (sampleCountPerChannel * 1000L) / sampleRateHz
        } else 0L
    val channelLabel: String
        get() = when (channels) {
            1 -> "1.0 Mono"
            2 -> "2.0 Stereo"
            6 -> "5.1 Surround"
            else -> "$channels ch"
        }
}

data class AudioOutputCapabilities(
    val outputMode: String,
    val outputSampleRateHz: Int,
    val maxChannels: Int,
    val hasExternalUsbDac: Boolean,
    val isDopSupported: Boolean,
    val deviceSummary: String
)

/**
 * Real DSF/DSDIFF binary header parser + real windowed-sinc FIR low-pass DSD-to-PCM decimator
 * (64:1 decimation: DSD64 2.8224 MHz -> 44,100 Hz PCM; DSD128 -> 88,200 Hz PCM; DSD256 -> 176,400 Hz PCM).
 * Precomputes 256-entry lookup tables per byte position for fast, low-allocation DSP decoding.
 */
object DSDDecoder {
    private const val TAPS = 64
    private const val BYTES_PER_DECIMATION = TAPS / 8 // 8 bytes (64 DSD bits) per PCM output sample

    private val lutLsbFirst: Array<FloatArray> by lazy { buildLut(lsbFirst = true) }
    private val lutMsbFirst: Array<FloatArray> by lazy { buildLut(lsbFirst = false) }

    private fun buildLut(lsbFirst: Boolean): Array<FloatArray> {
        // Windowed-sinc low-pass filter with Blackman-Harris / Hann taper to attenuate ultrasonic DSD noise.
        val coeffs = FloatArray(TAPS)
        val cutoff = 0.012f // Normalized cutoff relative to DSD rate
        var sum = 0f
        for (i in 0 until TAPS) {
            val n = i - (TAPS - 1) / 2.0
            val sinc = if (n == 0.0) 2.0 * cutoff else sin(2.0 * PI * cutoff * n) / (PI * n)
            val window = 0.5 * (1.0 - cos(2.0 * PI * i / (TAPS - 1)))
            val c = (sinc * window).toFloat()
            coeffs[i] = c
            sum += c
        }
        // Normalize unity gain with -3 dB headroom to prevent clipping on hot SACD masters.
        val gain = (0.707f / sum.coerceAtLeast(1e-6f))
        for (i in 0 until TAPS) coeffs[i] *= gain

        return Array(BYTES_PER_DECIMATION) { byteIdx ->
            FloatArray(256) { byteVal ->
                var acc = 0f
                for (bit in 0 until 8) {
                    val shift = if (lsbFirst) bit else (7 - bit)
                    val sign = if (((byteVal shr shift) and 1) == 1) 1f else -1f
                    acc += sign * coeffs[byteIdx * 8 + bit]
                }
                acc
            }
        }
    }

    fun parseDsfHeader(source: RandomAccessSource): DsdStreamHeader? {
        if (source.size < 92L) return null
        val h = source.readExact(0L, 92)
        if (h.size < 92) return null
        if (String(h, 0, 4, Charsets.US_ASCII) != "DSD ") return null
        if (String(h, 28, 4, Charsets.US_ASCII) != "fmt ") return null
        val fmtVersion = Iso9660Parser.readU32LE(h, 40)
        val formatId = Iso9660Parser.readU32LE(h, 44)
        if (fmtVersion != 1L || formatId != 0L) return null

        val channels = Iso9660Parser.readU32LE(h, 52).toInt().coerceIn(1, 6)
        val sampleRate = Iso9660Parser.readU32LE(h, 56)
        val bitsPerSample = Iso9660Parser.readU32LE(h, 60).toInt()
        val sampleCount = readU64LE(h, 64)
        val blockSize = Iso9660Parser.readU32LE(h, 72).toInt().coerceAtLeast(1)

        val dataChunkStart = 28L + readU64LE(h, 32)
        val dataHeader = source.readExact(dataChunkStart, 12)
        if (dataHeader.size < 12 || String(dataHeader, 0, 4, Charsets.US_ASCII) != "data") return null
        val dataPayloadSize = (readU64LE(dataHeader, 4) - 12L).coerceAtLeast(0L)

        return DsdStreamHeader(
            containerFormat = "DSF",
            isDstCompressed = false,
            sampleRateHz = sampleRate,
            channels = channels,
            sampleCountPerChannel = sampleCount,
            blockSizePerChannel = blockSize,
            isLsbFirst = bitsPerSample == 1,
            dataOffset = dataChunkStart + 12L,
            dataSizeBytes = minOf(dataPayloadSize, (source.size - (dataChunkStart + 12L)).coerceAtLeast(0L))
        )
    }

    fun parseDsdiffHeader(source: RandomAccessSource): DsdStreamHeader? {
        if (source.size < 32L) return null
        val h = source.readExact(0L, minOf(4096, source.size.toInt()))
        if (h.size < 32) return null
        if (String(h, 0, 4, Charsets.US_ASCII) != "FRM8") return null
        if (String(h, 12, 4, Charsets.US_ASCII) != "DSD ") return null

        var sampleRate = 2_822_400L
        var channels = 2
        var isDst = false
        var dataOffset = -1L
        var dataSize = 0L

        var pos = 16
        while (pos + 12 <= h.size) {
            val id = String(h, pos, 4, Charsets.US_ASCII)
            val chunkSize = Iso9660Parser.readU64BE(h, pos + 4)
            val chunkBody = pos + 12
            if (id == "PROP" && chunkBody + 4 <= h.size) {
                var sub = chunkBody + 4 // skip "SND "
                val propEnd = (chunkBody + chunkSize.toInt()).coerceAtMost(h.size)
                while (sub + 12 <= propEnd) {
                    val subId = String(h, sub, 4, Charsets.US_ASCII)
                    val subLen = Iso9660Parser.readU64BE(h, sub + 4).toInt()
                    val subBody = sub + 12
                    if (subId == "FS  " && subBody + 4 <= h.size) {
                        sampleRate = Iso9660Parser.readU32BE(h, subBody)
                    } else if (subId == "CHNL" && subBody + 2 <= h.size) {
                        channels = (((h[subBody].toInt() and 0xFF) shl 8) or (h[subBody + 1].toInt() and 0xFF)).coerceIn(1, 6)
                    } else if (subId == "CMPR" && subBody + 4 <= h.size) {
                        val comp = String(h, subBody, 4, Charsets.US_ASCII)
                        isDst = comp == "DST "
                    }
                    val nextSub = subBody + subLen + (subLen and 1)
                    if (nextSub <= sub) break
                    sub = nextSub
                }
            } else if (id == "DSD " || id == "DST ") {
                if (id == "DST ") isDst = true
                dataOffset = chunkBody.toLong()
                dataSize = chunkSize
                break
            }
            val next = chunkBody + chunkSize.toInt() + (chunkSize.toInt() and 1)
            if (next <= pos) break
            pos = next
        }

        if (dataOffset < 0L) return null
        val samplesPerCh = if (!isDst && channels > 0) (dataSize / channels) * 8L else 0L
        return DsdStreamHeader(
            containerFormat = "DSDIFF",
            isDstCompressed = isDst,
            sampleRateHz = sampleRate,
            channels = channels,
            sampleCountPerChannel = samplesPerCh,
            blockSizePerChannel = 1,
            isLsbFirst = false,
            dataOffset = dataOffset,
            dataSizeBytes = dataSize
        )
    }

    /**
     * Converts a block of 1-bit DSD bytes (8 bytes per channel per output PCM frame)
     * into 16-bit signed little-endian interleaved PCM samples using the FIR lookup table.
     */
    fun decimateDsdBytesToPcm16(
        dsdInterleavedFrames: ByteArray,
        channels: Int,
        isLsbFirst: Boolean
    ): ByteArray {
        val lut = if (isLsbFirst) lutLsbFirst else lutMsbFirst
        val bytesPerOutputFrame = channels * BYTES_PER_DECIMATION
        val outFrames = dsdInterleavedFrames.size / bytesPerOutputFrame
        val out = ByteArray(outFrames * channels * 2)
        var outPos = 0

        for (f in 0 until outFrames) {
            val baseFrame = f * bytesPerOutputFrame
            for (ch in 0 until channels) {
                var sample = 0f
                val chBase = baseFrame + ch * BYTES_PER_DECIMATION
                for (b in 0 until BYTES_PER_DECIMATION) {
                    sample += lut[b][dsdInterleavedFrames[chBase + b].toInt() and 0xFF]
                }
                val pcm16 = (sample * 32767f).roundToInt().coerceIn(-32768, 32767)
                out[outPos++] = (pcm16 and 0xFF).toByte()
                out[outPos++] = ((pcm16 shr 8) and 0xFF).toByte()
            }
        }
        return out
    }

    fun outputPcmSampleRate(dsdRateHz: Long): Int = (dsdRateHz / TAPS).toInt().coerceIn(44100, 192000)

    /**
     * Queries Android's real AudioManager output properties & connected USB DACs.
     * Never advertises DoP or multichannel output unless actually exposed by the hardware.
     */
    fun queryOutputCapabilities(context: Context): AudioOutputCapabilities {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nativeRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        var hasUsbDac = false
        var maxChannels = 2
        var deviceName = "Device Audio Output"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && am != null) {
            val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            for (dev in devices) {
                if (dev.type == AudioDeviceInfo.TYPE_USB_DEVICE || dev.type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                    hasUsbDac = true
                    deviceName = dev.productName?.toString()?.ifBlank { "USB Audio DAC" } ?: "USB Audio DAC"
                    val devCh = dev.channelCounts.maxOrNull() ?: 2
                    if (devCh > maxChannels) maxChannels = devCh
                }
            }
        }

        // True bit-perfect DoP requires verified USB Audio Class exclusive mode; Android AudioTrack resamples by default.
        return AudioOutputCapabilities(
            outputMode = "PCM",
            outputSampleRateHz = nativeRate,
            maxChannels = maxChannels,
            hasExternalUsbDac = hasUsbDac,
            isDopSupported = false,
            deviceSummary = if (hasUsbDac) "$deviceName (PCM fallback — exclusive DoP unverified)" else "Android AudioTrack PCM ($nativeRate Hz)"
        )
    }

    private fun readU64LE(data: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 7 downTo 0) {
            result = (result shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        return result
    }
}
