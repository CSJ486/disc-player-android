package com.example.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import com.example.audiocd.WavHeaderParser
import com.example.disc.PlayableSourceSpec
import com.example.disc.PlaybackStreamMode
import com.example.disc.dvdaudio.DVDADetector
import com.example.disc.dvdaudio.DVDAPcmDecoder
import com.example.disc.dvdaudio.DvdAudioCodec
import com.example.disc.sacd.DSDDecoder
import com.example.disc.sacd.DsdStreamHeader
import com.example.storage.SafRandomAccessSource
import com.example.vcd.VcdInfoParser
import java.io.IOException

/**
 * Factory selecting the appropriate real Media3 DataSource for optical disc streams.
 */
@UnstableApi
class DiscDataSourceFactory(
    private val context: Context,
    private val specProvider: (Uri) -> PlayableSourceSpec?
) : DataSource.Factory {
    private val defaultFactory = DefaultDataSource.Factory(context)

    override fun createDataSource(): DataSource {
        return RoutingDiscDataSource(context, defaultFactory.createDataSource(), specProvider)
    }
}

@UnstableApi
private class RoutingDiscDataSource(
    private val context: Context,
    private val fallback: DataSource,
    private val specProvider: (Uri) -> PlayableSourceSpec?
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        fallback.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val spec = specProvider(dataSpec.uri)
        val chosen: DataSource = when (spec?.streamMode) {
            PlaybackStreamMode.ISO_SUBFILE -> IsoSubFileDataSource(context, spec)
            PlaybackStreamMode.CDDA_BIN_RANGE -> CdDaWavDataSource(context, spec)
            PlaybackStreamMode.CDXA_DAT_STRIP -> CdxaMpegDataSource(context, spec)
            PlaybackStreamMode.M2TS_192_STRIP -> M2tsStripDataSource(context, spec)
            PlaybackStreamMode.AOB_LPCM_WAV -> AobLpcmWavDataSource(context, spec)
            PlaybackStreamMode.DSD_TO_PCM_WAV -> DsfPcmWavDataSource(context, spec)
            else -> fallback
        }
        active = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = active?.uri

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }
}

/**
 * Streams and seeks an individual file directly out of an ISO 9660 or raw Mode 1/2 BIN image.
 */
@UnstableApi
class IsoSubFileDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var source: SafRandomAccessSource? = null
    private var openedUri: Uri? = null
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var totalLength: Long = 0L
    private val sectorBuf = ByteArray(2048)
    private var cachedSectorLba: Long = -1L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        source = src
        openedUri = dataSpec.uri
        totalLength = if (spec.fileLength >= 0) spec.fileLength else src.size
        position = dataSpec.position.coerceIn(0L, totalLength)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, totalLength - position)
        } else {
            totalLength - position
        }
        cachedSectorLba = -1L
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val src = source ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        var copied = 0
        while (copied < toRead) {
            val logicalPos = position + copied
            val relSector = logicalPos / 2048L
            val offsetInSector = (logicalPos % 2048L).toInt()
            val absLba = spec.startLba + relSector
            if (absLba != cachedSectorLba) {
                val diskOffset = absLba * spec.sectorSize.toLong() + spec.sectorDataOffset.toLong()
                val n = src.read(diskOffset, sectorBuf, 0, 2048)
                if (n <= 0) break
                if (n < 2048) sectorBuf.fill(0, n, 2048)
                cachedSectorLba = absLba
            }
            val chunk = minOf(2048 - offsetInSector, toRead - copied)
            System.arraycopy(sectorBuf, offsetInSector, buffer, offset + copied, chunk)
            copied += chunk
        }
        if (copied == 0) return C.RESULT_END_OF_INPUT
        position += copied
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            source?.close()
        } finally {
            source = null
            transferEnded()
        }
    }
}

/**
 * Wraps a raw Red Book CD-DA byte range in a .bin file with a canonical 44-byte RIFF/WAVE header
 * so AndroidX Media3 decodes and seeks Audio CD tracks directly.
 */
@UnstableApi
class CdDaWavDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var source: SafRandomAccessSource? = null
    private var openedUri: Uri? = null
    private var header = ByteArray(44)
    private var virtualPos = 0L
    private var bytesRemaining = 0L
    private var pcmLength = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        source = src
        openedUri = dataSpec.uri
        val start = spec.byteOffset.coerceIn(0L, src.size)
        val avail = (src.size - start).coerceAtLeast(0L)
        pcmLength = if (spec.byteLength > 0) minOf(spec.byteLength, avail) else avail
        header = WavHeaderParser.buildCdDaWavHeader(pcmLength)
        val totalSize = 44L + pcmLength
        virtualPos = dataSpec.position.coerceIn(0L, totalSize)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, totalSize - virtualPos)
        } else {
            totalSize - virtualPos
        }
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val src = source ?: return C.RESULT_END_OF_INPUT

        var copied = 0
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (virtualPos < 44L) {
            val hOff = virtualPos.toInt()
            val hTake = minOf(44 - hOff, toRead)
            System.arraycopy(header, hOff, buffer, offset, hTake)
            virtualPos += hTake
            copied += hTake
        }
        if (copied < toRead) {
            val pcmPos = (virtualPos - 44L).coerceAtLeast(0L)
            val diskPos = spec.byteOffset + pcmPos
            val n = src.read(diskPos, buffer, offset + copied, toRead - copied)
            if (n > 0) {
                virtualPos += n
                copied += n
            }
        }
        if (copied == 0) return C.RESULT_END_OF_INPUT
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            source?.close()
        } finally {
            source = null
            transferEnded()
        }
    }
}

/**
 * Strips RIFF/CDXA Mode 2 Form 2 framing (44-byte file header + 24-byte sector headers + 4-byte EDC)
 * to expose raw MPEG-PS bytes for VCD/SVCD .DAT playback.
 */
@UnstableApi
class CdxaMpegDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var source: SafRandomAccessSource? = null
    private var openedUri: Uri? = null
    private var isCdxa = false
    private var fileBaseOffset = 0L
    private var virtualSize = 0L
    private var position = 0L
    private var bytesRemaining = 0L
    private var cachedSector = -1L
    private val sectorBuf = ByteArray(2324)

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        source = src
        openedUri = dataSpec.uri
        val start = if (spec.startLba > 0) spec.startLba * spec.sectorSize.toLong() + spec.sectorDataOffset else 0L
        val rawLen = if (spec.fileLength > 0) spec.fileLength else (src.size - start).coerceAtLeast(0L)
        val probe = src.readExact(start, minOf(128, rawLen.toInt()))
        isCdxa = VcdInfoParser.isRiffCdxa(probe)
        if (isCdxa && rawLen > 44L) {
            fileBaseOffset = start + 44L
            val numSectors = (rawLen - 44L) / 2352L
            virtualSize = numSectors * 2324L
        } else {
            fileBaseOffset = start
            virtualSize = rawLen
        }
        position = dataSpec.position.coerceIn(0L, virtualSize)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, virtualSize - position)
        } else {
            virtualSize - position
        }
        cachedSector = -1L
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val src = source ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (!isCdxa) {
            val n = src.read(fileBaseOffset + position, buffer, offset, toRead)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            position += n
            bytesRemaining -= n
            bytesTransferred(n)
            return n
        }

        var copied = 0
        while (copied < toRead) {
            val logical = position + copied
            val secIdx = logical / 2324L
            val inSec = (logical % 2324L).toInt()
            if (secIdx != cachedSector) {
                val diskPos = fileBaseOffset + secIdx * 2352L + 24L
                val n = src.read(diskPos, sectorBuf, 0, 2324)
                if (n <= 0) break
                if (n < 2324) sectorBuf.fill(0, n, 2324)
                cachedSector = secIdx
            }
            val take = minOf(2324 - inSec, toRead - copied)
            System.arraycopy(sectorBuf, inSec, buffer, offset + copied, take)
            copied += take
        }
        if (copied == 0) return C.RESULT_END_OF_INPUT
        position += copied
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            source?.close()
        } finally {
            source = null
            transferEnded()
        }
    }
}

/**
 * Detects Blu-ray BDAV 192-byte M2TS packets (4-byte TP_extra_header + 188-byte TS packet)
 * and strips the 4-byte prefix so Media3 TsExtractor receives standard 188-byte TS packets.
 * Falls back to zero-copy passthrough if the stream is already 188-byte TS.
 */
@UnstableApi
class M2tsStripDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var source: SafRandomAccessSource? = null
    private var openedUri: Uri? = null
    private var is192Byte = false
    private var virtualSize = 0L
    private var position = 0L
    private var bytesRemaining = 0L
    private var cachedPacket = -1L
    private val pktBuf = ByteArray(188)

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        source = src
        openedUri = dataSpec.uri
        val probe = src.readExact(0L, minOf(192 * 4, src.size.toInt()))
        is192Byte = probe.size >= 192 * 3 &&
            probe[4] == 0x47.toByte() &&
            probe[192 + 4] == 0x47.toByte() &&
            probe[384 + 4] == 0x47.toByte()

        virtualSize = if (is192Byte) (src.size / 192L) * 188L else src.size
        position = dataSpec.position.coerceIn(0L, virtualSize)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, virtualSize - position)
        } else {
            virtualSize - position
        }
        cachedPacket = -1L
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val src = source ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (!is192Byte) {
            val n = src.read(position, buffer, offset, toRead)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            position += n
            bytesRemaining -= n
            bytesTransferred(n)
            return n
        }

        var copied = 0
        while (copied < toRead) {
            val logical = position + copied
            val pktIdx = logical / 188L
            val inPkt = (logical % 188L).toInt()
            if (pktIdx != cachedPacket) {
                val diskPos = pktIdx * 192L + 4L
                val n = src.read(diskPos, pktBuf, 0, 188)
                if (n <= 0) break
                if (n < 188) pktBuf.fill(0, n, 188)
                cachedPacket = pktIdx
            }
            val take = minOf(188 - inPkt, toRead - copied)
            System.arraycopy(pktBuf, inPkt, buffer, offset + copied, take)
            copied += take
        }
        if (copied == 0) return C.RESULT_END_OF_INPUT
        position += copied
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            source?.close()
        } finally {
            source = null
            transferEnded()
        }
    }
}

/**
 * Demuxes uncompressed MPEG-2 PS private_stream_1 (0xA0..0xA7) LPCM packets from a DVD-Audio .AOB file
 * and wraps the converted little-endian PCM payload in a canonical RIFF/WAVE header for Media3 playback.
 * Honest error reporting: MLP/PPCM streams throw an IOException noting the native FFmpeg requirement.
 */
@UnstableApi
class AobLpcmWavDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var openedUri: Uri? = null
    private var wavData: ByteArray = ByteArray(0)
    private var position: Int = 0
    private var bytesRemaining: Int = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        openedUri = dataSpec.uri
        try {
            val probeLen = minOf(src.size, 64L * 1024L).toInt()
            val probe = src.readExact(0L, probeLen)
            val probeCodec = DVDADetector.detectStreamCodecFromMagic(probe)
            if (probeCodec == DvdAudioCodec.MLP) {
                throw IOException("DVD-Audio MLP/PPCM streams require FFmpeg's native AV_CODEC_ID_MLP decoder (build with -PenableNativeBuild=true).")
            }

            // Cap in-memory extraction safely to avoid OOM on multi-gigabyte AOBs.
            val maxExtractBytes = 24L * 1024L * 1024L
            val readLen = minOf(src.size, maxExtractBytes).toInt()
            val rawAob = src.readExact(0L, readLen)
            val extracted = DVDAPcmDecoder.extractLpcmStream(rawAob)
            if (extracted.codec == DvdAudioCodec.MLP && extracted.pcmBytesLe.isEmpty()) {
                throw IOException("DVD-Audio MLP/PPCM stream detected. Native FFmpeg build (-PenableNativeBuild=true) is required for MLP decoding.")
            }
            if (extracted.pcmBytesLe.isEmpty()) {
                throw IOException("No uncompressed LPCM audio frames found in this AOB file (stream may be MLP-compressed or CPPM-encrypted).")
            }

            val safeBits = if (extracted.bitDepth == 24) 24 else 16
            val header = DVDAPcmDecoder.buildPcmWavHeader(
                pcmByteLen = extracted.pcmBytesLe.size.toLong(),
                sampleRateHz = extracted.sampleRateHz,
                channels = extracted.channels,
                bitDepth = safeBits
            )
            wavData = ByteArray(header.size + extracted.pcmBytesLe.size)
            System.arraycopy(header, 0, wavData, 0, header.size)
            System.arraycopy(extracted.pcmBytesLe, 0, wavData, header.size, extracted.pcmBytesLe.size)

            val totalSize = wavData.size
            position = dataSpec.position.coerceIn(0L, totalSize.toLong()).toInt()
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(dataSpec.length, (totalSize - position).toLong()).toInt()
            } else {
                totalSize - position
            }
            transferStarted(dataSpec)
            return bytesRemaining.toLong()
        } finally {
            src.close()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0) return C.RESULT_END_OF_INPUT
        val toRead = minOf(length, bytesRemaining)
        System.arraycopy(wavData, position, buffer, offset, toRead)
        position += toRead
        bytesRemaining -= toRead
        bytesTransferred(toRead)
        return toRead
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        wavData = ByteArray(0)
        transferEnded()
    }
}

/**
 * Real-time seekable DSF / uncompressed DSDIFF -> 16-bit PCM WAV DataSource powered by DSDDecoder's
 * 64-tap windowed-sinc FIR low-pass decimator (64:1 decimation: DSD64 -> 44,100 Hz PCM).
 * DST-compressed DSDIFF streams fail cleanly with an explicit native FFmpeg decoder message.
 */
@UnstableApi
class DsfPcmWavDataSource(
    private val context: Context,
    private val spec: PlayableSourceSpec
) : BaseDataSource(/* isNetwork = */ false) {
    private var source: SafRandomAccessSource? = null
    private var openedUri: Uri? = null
    private var headerInfo: DsdStreamHeader? = null
    private var wavHeader = ByteArray(44)
    private var isDsf = true
    private var usableBlockBytes = 4096
    private var dsdBlockDiskSize = 8192
    private var pcmBytesPerBlock = 2048
    private var totalPcmBytes = 0L
    private var virtualPos = 0L
    private var bytesRemaining = 0L
    private var cachedBlockIdx = -1L
    private var cachedPcmBlock = ByteArray(0)
    private var rawBlockBuf = ByteArray(0)
    private var reorderedBuf = ByteArray(0)

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val src = SafRandomAccessSource.open(context, spec.uri, spec.title)
        source = src
        openedUri = dataSpec.uri

        val dsf = DSDDecoder.parseDsfHeader(src)
        val dff = if (dsf == null) DSDDecoder.parseDsdiffHeader(src) else null
        val parsed = dsf ?: dff
            ?: throw IOException("Unrecognized or corrupted DSF/DSDIFF audio header.")

        if (parsed.isDstCompressed) {
            throw IOException("DST-compressed SACD/DSDIFF stream detected. Native FFmpeg AV_CODEC_ID_DST decoder (-PenableNativeBuild=true) is required.")
        }

        headerInfo = parsed
        isDsf = dsf != null
        val channels = parsed.channels.coerceIn(1, 6)
        val outRate = DSDDecoder.outputPcmSampleRate(parsed.sampleRateHz)

        if (isDsf) {
            val blk = parsed.blockSizePerChannel.coerceAtLeast(8)
            usableBlockBytes = (blk / 8) * 8
            dsdBlockDiskSize = blk * channels
            pcmBytesPerBlock = (usableBlockBytes / 8) * channels * 2
            val totalBlocks = if (dsdBlockDiskSize > 0) parsed.dataSizeBytes / dsdBlockDiskSize.toLong() else 0L
            val maxByData = totalBlocks * pcmBytesPerBlock.toLong()
            val maxBySamples = if (parsed.sampleCountPerChannel > 0) {
                (parsed.sampleCountPerChannel / 64L) * channels.toLong() * 2L
            } else maxByData
            totalPcmBytes = minOf(maxByData, maxBySamples).coerceAtLeast(0L)
            rawBlockBuf = ByteArray(dsdBlockDiskSize)
            reorderedBuf = ByteArray(usableBlockBytes * channels)
        } else {
            // Uncompressed DSDIFF: 1 byte per channel interleaved; group 512 PCM frames per cached block
            val dsdBytesPerPcmFrame = 8 * channels
            val framesPerBlock = 512
            usableBlockBytes = framesPerBlock * 8
            dsdBlockDiskSize = framesPerBlock * dsdBytesPerPcmFrame
            pcmBytesPerBlock = framesPerBlock * channels * 2
            val totalPcmFrames = parsed.dataSizeBytes / dsdBytesPerPcmFrame.toLong()
            totalPcmBytes = totalPcmFrames * channels.toLong() * 2L
            rawBlockBuf = ByteArray(dsdBlockDiskSize)
            reorderedBuf = ByteArray(dsdBlockDiskSize)
        }

        wavHeader = DVDAPcmDecoder.buildPcmWavHeader(totalPcmBytes, outRate, channels, 16)
        val totalVirtualSize = 44L + totalPcmBytes
        virtualPos = dataSpec.position.coerceIn(0L, totalVirtualSize)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, totalVirtualSize - virtualPos)
        } else {
            totalVirtualSize - virtualPos
        }
        cachedBlockIdx = -1L
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val src = source ?: return C.RESULT_END_OF_INPUT
        val hdr = headerInfo ?: return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        var copied = 0

        if (virtualPos < 44L) {
            val hOff = virtualPos.toInt()
            val hTake = minOf(44 - hOff, toRead)
            System.arraycopy(wavHeader, hOff, buffer, offset, hTake)
            virtualPos += hTake
            copied += hTake
        }

        while (copied < toRead) {
            val pcmPos = (virtualPos - 44L).coerceAtLeast(0L)
            val blockIdx = pcmPos / pcmBytesPerBlock.toLong()
            val inBlockOff = (pcmPos % pcmBytesPerBlock.toLong()).toInt()
            if (blockIdx != cachedBlockIdx) {
                val diskPos = hdr.dataOffset + blockIdx * dsdBlockDiskSize.toLong()
                val n = src.read(diskPos, rawBlockBuf, 0, rawBlockBuf.size)
                if (n <= 0) break
                if (n < rawBlockBuf.size) rawBlockBuf.fill(0, n, rawBlockBuf.size)
                val chCount = hdr.channels.coerceIn(1, 6)
                if (isDsf) {
                    val blkPerCh = hdr.blockSizePerChannel.coerceAtLeast(8)
                    val frames = usableBlockBytes / 8
                    for (f in 0 until frames) {
                        for (ch in 0 until chCount) {
                            val srcOff = ch * blkPerCh + f * 8
                            val dstOff = (f * chCount + ch) * 8
                            System.arraycopy(rawBlockBuf, srcOff, reorderedBuf, dstOff, 8)
                        }
                    }
                } else {
                    // DSDIFF byte-interleaved [ch0, ch1, ...] -> [frame_ch0_8bytes, frame_ch1_8bytes, ...]
                    val frames = usableBlockBytes / 8
                    for (f in 0 until frames) {
                        for (ch in 0 until chCount) {
                            val dstBase = (f * chCount + ch) * 8
                            for (b in 0 until 8) {
                                val srcIdx = (f * 8 + b) * chCount + ch
                                reorderedBuf[dstBase + b] = rawBlockBuf[srcIdx]
                            }
                        }
                    }
                }
                cachedPcmBlock = DSDDecoder.decimateDsdBytesToPcm16(reorderedBuf, chCount, hdr.isLsbFirst)
                cachedBlockIdx = blockIdx
            }
            val avail = (cachedPcmBlock.size - inBlockOff).coerceAtLeast(0)
            if (avail == 0) break
            val take = minOf(avail, toRead - copied)
            System.arraycopy(cachedPcmBlock, inBlockOff, buffer, offset + copied, take)
            virtualPos += take
            copied += take
        }

        if (copied == 0) return C.RESULT_END_OF_INPUT
        bytesRemaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            source?.close()
        } finally {
            source = null
            cachedPcmBlock = ByteArray(0)
            transferEnded()
        }
    }
}
