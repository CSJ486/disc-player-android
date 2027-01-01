package com.example

import android.net.Uri
import com.example.disc.dvdaudio.DVDADetector
import com.example.disc.dvdaudio.DVDAPcmDecoder
import com.example.disc.dvdaudio.DVDATitleParser
import com.example.disc.dvdaudio.DvdAudioCodec
import com.example.disc.sacd.DSDDecoder
import com.example.disc.sacd.SACDDetector
import com.example.disc.sacd.SACDTOCParser
import com.example.disc.sacd.SacdAreaType
import com.example.storage.ByteArrayRandomAccessSource
import com.example.storage.SafFileEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DvdaSacdParsersUnitTest {

    // --- DVD-Audio tests ---

    @Test
    fun dvdaDirectoryAndHybridDetection() {
        val pureDvda = listOf(
            SafFileEntry(
                uri = Uri.parse("content://test/AUDIO_TS"),
                name = "AUDIO_TS",
                relativePath = "AUDIO_TS",
                isDirectory = true,
                sizeBytes = 0L,
                lastModified = 0L,
                mimeType = null
            )
        )
        assertTrue(DVDADetector.isDvdAudioDirectory(pureDvda))
        assertFalse(DVDADetector.isHybridWithDvdVideo(pureDvda))

        val hybrid = pureDvda + SafFileEntry(
            uri = Uri.parse("content://test/VIDEO_TS"),
            name = "VIDEO_TS",
            relativePath = "VIDEO_TS",
            isDirectory = true,
            sizeBytes = 0L,
            lastModified = 0L,
            mimeType = null
        )
        assertTrue(DVDADetector.isDvdAudioDirectory(hybrid))
        assertTrue(DVDADetector.isHybridWithDvdVideo(hybrid))
    }

    @Test
    fun dvdaAmgiSamgAndAtsiBinaryParsing() {
        // AMGI
        val amgi = ByteArray(0x100)
        "DVDAUDIO-AMG".toByteArray(Charsets.US_ASCII).copyInto(amgi, 0)
        amgi[0x21] = 0x12.toByte() // v1.2
        amgi[0x3E] = 0x00; amgi[0x3F] = 0x02 // 2 ATS
        amgi[0x40] = 0x00; amgi[0x41] = 0x01 // 1 VTS
        amgi[0xC8] = 0x00; amgi[0xC9] = 0x00; amgi[0xCA] = 0x00; amgi[0xCB] = 0x10 // SAMG sector > 0
        val parsedAmgi = DVDATitleParser.parseAmgi(amgi)
        assertNotNull(parsedAmgi)
        assertEquals("1.2", parsedAmgi!!.specVersion)
        assertEquals(2, parsedAmgi.numAudioTitleSets)
        assertEquals(1, parsedAmgi.numVideoTitleSets)
        assertTrue(parsedAmgi.hasSamg)
        assertNull(DVDATitleParser.parseAmgi(ByteArray(16)))

        // SAMG
        val samg = ByteArray(0x10 + 16)
        "DVDAUDIO-SAM".toByteArray(Charsets.US_ASCII).copyInto(samg, 0)
        samg[0x0C] = 0x00; samg[0x0D] = 0x01 // 1 track
        samg[0x11] = 1 // group 1
        samg[0x12] = 3 // track 3
        ByteBuffer.wrap(samg, 0x14, 4).order(ByteOrder.BIG_ENDIAN).putInt(90_000 * 120) // 120s
        ByteBuffer.wrap(samg, 0x18, 4).order(ByteOrder.BIG_ENDIAN).putInt(100)
        ByteBuffer.wrap(samg, 0x1C, 4).order(ByteOrder.BIG_ENDIAN).putInt(500)
        val samgTracks = DVDATitleParser.parseSamg(samg)
        assertEquals(1, samgTracks.size)
        assertEquals(1, samgTracks[0].groupNumber)
        assertEquals(3, samgTracks[0].trackNumber)
        assertEquals(120_000L, samgTracks[0].durationMs)

        // ATSI (192 kHz, 24-bit, 6ch, MLP)
        val atsi = ByteArray(0x220)
        "DVDAUDIO-ATS".toByteArray(Charsets.US_ASCII).copyInto(atsi, 0)
        atsi[0x21] = 0x11.toByte()
        atsi[0x200] = 0xB0.toByte() // MLP (0x0B)
        atsi[0x201] = 0x22.toByte() // 24-bit (2) | 192kHz (2)
        atsi[0x202] = 0x05.toByte() // 6 channels (5+1)
        atsi[0x20E] = 0x00; atsi[0x20F] = 0x08 // 8 tracks
        val parsedAtsi = DVDATitleParser.parseAtsi(atsi)
        assertNotNull(parsedAtsi)
        assertEquals(DvdAudioCodec.MLP, parsedAtsi!!.codec)
        assertEquals(24, parsedAtsi.bitDepth)
        assertEquals(192000, parsedAtsi.sampleRateHz)
        assertEquals(6, parsedAtsi.channels)
        assertEquals(8, parsedAtsi.trackCount)
        assertNull(DVDATitleParser.parseAtsi(ByteArray(100)))
    }

    @Test
    fun dvdaMlpSyncAndAobLpcmExtraction() {
        val mlpMagic = byteArrayOf(0x00, 0x01, 0xF8.toByte(), 0x72, 0x6F, 0xBA.toByte(), 0x00, 0x00)
        assertEquals(DvdAudioCodec.MLP, DVDADetector.detectStreamCodecFromMagic(mlpMagic))

        // Construct MPEG-2 PS private_stream_1 (0xBD) packet with DVD-Audio LPCM sub-stream 0xA0
        // 16-bit BE, 48 kHz (quantByte = 0x00), 2 channels (0x01)
        val pcmBe = byteArrayOf(0x12, 0x34, 0xAB.toByte(), 0xCD.toByte())
        val pesHeaderLen = 3 + 3 + 3 + pcmBe.size // optional hdr(3) + sub/ack/pad(3) + lpcmHdr(3) + payload
        // payloadStart = 9 + 0 = 9; audioStart = 9 + 3 + 3 = 15 (lpcmHeaderLen = 3)
        val pkt = ByteArray(6 + 3 + 6 + pcmBe.size)
        pkt[0] = 0x00; pkt[1] = 0x00; pkt[2] = 0x01; pkt[3] = 0xBD.toByte()
        pkt[4] = ((pesHeaderLen) shr 8).toByte()
        pkt[5] = (pesHeaderLen and 0xFF).toByte()
        pkt[6] = 0x80.toByte(); pkt[7] = 0x00; pkt[8] = 0x00 // hdrDataLen = 0
        pkt[9] = 0xA0.toByte() // subStreamId LPCM
        pkt[13] = 0x00; pkt[14] = 0x06 // lpcmHeaderLen = 6 -> audioStart = 9 + 3 + 6 = 18
        // Rebuild pkt cleanly with audioStart = 18
        val fullPayloadLen = 3 + 6 + pcmBe.size
        val aob = ByteArray(9 + fullPayloadLen)
        aob[0] = 0x00; aob[1] = 0x00; aob[2] = 0x01; aob[3] = 0xBD.toByte()
        aob[4] = ((3 + fullPayloadLen) shr 8).toByte()
        aob[5] = ((3 + fullPayloadLen) and 0xFF).toByte()
        aob[8] = 0x00
        aob[9] = 0xA0.toByte()
        aob[13] = 0x00; aob[14] = 0x06 // lpcmHeaderLen = 6
        aob[15] = 0x00 // 16-bit (0) | 48kHz (0)
        aob[16] = 0x01 // 2 channels (1+1)
        System.arraycopy(pcmBe, 0, aob, 18, pcmBe.size)

        assertEquals(DvdAudioCodec.LPCM, DVDADetector.detectStreamCodecFromMagic(aob))
        val extracted = DVDAPcmDecoder.extractLpcmStream(aob)
        assertEquals(DvdAudioCodec.LPCM, extracted.codec)
        assertEquals(48000, extracted.sampleRateHz)
        assertEquals(16, extracted.bitDepth)
        assertEquals(2, extracted.channels)
        // Little-endian swapped samples
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0xCD.toByte(), 0xAB.toByte()), extracted.pcmBytesLe)

        val wav = DVDAPcmDecoder.buildPcmWavHeader(extracted.pcmBytesLe.size.toLong(), 48000, 2, 16)
        assertEquals(44, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    }

    // --- SACD & DSD tests ---

    private fun buildSyntheticSacdImage(sectorSize: Int, dataOffset: Int, isDstMultich: Boolean): ByteArray {
        val totalSectors = 520
        val img = ByteArray(totalSectors * sectorSize)
        fun writeSector(lsn: Int, content: ByteArray) {
            val base = lsn * sectorSize + dataOffset
            System.arraycopy(content, 0, img, base, minOf(content.size, 2048))
        }

        val master = ByteArray(2048)
        "SACDMTOC".toByteArray(Charsets.US_ASCII).copyInto(master, 0)
        master[8] = 1; master[9] = 2
        "CAT-001".toByteArray(Charsets.ISO_8859_1).copyInto(master, 16)
        ByteBuffer.wrap(master, 64, 4).order(ByteOrder.BIG_ENDIAN).putInt(512) // 2ch TOC
        ByteBuffer.wrap(master, 72, 4).order(ByteOrder.BIG_ENDIAN).putInt(514) // mc TOC
        writeSector(510, master)

        val text = ByteArray(2048)
        "SACDText".toByteArray(Charsets.US_ASCII).copyInto(text, 0)
        ByteBuffer.wrap(text, 16, 2).order(ByteOrder.BIG_ENDIAN).putShort(64)
        ByteBuffer.wrap(text, 18, 2).order(ByteOrder.BIG_ENDIAN).putShort(96)
        "Test Album\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(text, 64)
        "Test Artist\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(text, 96)
        writeSector(511, text)

        val twoCh = ByteArray(2048)
        "TWOCHTOC".toByteArray(Charsets.US_ASCII).copyInto(twoCh, 0)
        ByteBuffer.wrap(twoCh, 24, 4).order(ByteOrder.BIG_ENDIAN).putInt(2_822_400)
        twoCh[28] = 0 // DSD
        twoCh[32] = 2
        twoCh[36] = 10; twoCh[37] = 0; twoCh[38] = 0 // 10:00.00
        twoCh[41] = 2 // 2 tracks
        writeSector(512, twoCh)

        val trl = ByteArray(2048)
        "SACDTRL1".toByteArray(Charsets.US_ASCII).copyInto(trl, 0)
        ByteBuffer.wrap(trl, 8, 4).order(ByteOrder.BIG_ENDIAN).putInt(600)
        ByteBuffer.wrap(trl, 12, 4).order(ByteOrder.BIG_ENDIAN).putInt(900)
        ByteBuffer.wrap(trl, 1028, 4).order(ByteOrder.BIG_ENDIAN).putInt(300)
        ByteBuffer.wrap(trl, 1032, 4).order(ByteOrder.BIG_ENDIAN).putInt(400)
        writeSector(513, trl)

        val mc = ByteArray(2048)
        "MULCHTOC".toByteArray(Charsets.US_ASCII).copyInto(mc, 0)
        ByteBuffer.wrap(mc, 24, 4).order(ByteOrder.BIG_ENDIAN).putInt(2_822_400)
        mc[28] = if (isDstMultich) 2 else 0 // 2 = DST compressed
        mc[32] = 6
        mc[36] = 5; mc[37] = 0; mc[38] = 0
        mc[41] = 1
        writeSector(514, mc)
        return img
    }

    @Test
    fun sacd2048And2064SectorDetectionAndTocParsing() {
        val img2048 = ByteArrayRandomAccessSource(buildSyntheticSacdImage(2048, 0, isDstMultich = false))
        val layout2048 = SACDDetector.detectSacdImage(img2048)
        assertNotNull(layout2048)
        assertEquals(2048, layout2048!!.sectorSize)
        assertEquals(0, layout2048.dataOffset)

        val master = SACDTOCParser.parseMasterToc(img2048, layout2048)
        assertNotNull(master)
        assertEquals("Test Album", master!!.albumTitle)
        assertEquals("Test Artist", master.albumArtist)
        assertEquals("CAT-001", master.albumCatalogNumber)

        val stereo = SACDTOCParser.parseAreaToc(img2048, layout2048, master.area2chToc1Lsn)
        assertNotNull(stereo)
        assertEquals(SacdAreaType.STEREO, stereo!!.areaType)
        assertEquals(2, stereo.trackCount)
        assertEquals(600L, stereo.tracks[0].startLsn)
        assertFalse(stereo.isDstCompressed)

        val img2064 = ByteArrayRandomAccessSource(buildSyntheticSacdImage(2064, 12, isDstMultich = true))
        val layout2064 = SACDDetector.detectSacdImage(img2064)
        assertNotNull(layout2064)
        assertEquals(2064, layout2064!!.sectorSize)
        assertEquals(12, layout2064.dataOffset)

        val master2 = SACDTOCParser.parseMasterToc(img2064, layout2064)!!
        val mc = SACDTOCParser.parseAreaToc(img2064, layout2064, master2.areaMcToc1Lsn)
        assertNotNull(mc)
        assertEquals(SacdAreaType.MULTICHANNEL, mc!!.areaType)
        assertEquals("5.1 Surround", mc.speakerConfig)
        assertTrue(mc.isDstCompressed)
    }

    @Test
    fun dsfHeaderShortBufferSafetyAndDsdiffDstDetection() {
        // Short buffer must not throw IndexOutOfBoundsException
        assertFalse(SACDDetector.isDsfHeader(ByteArray(16)))

        // Valid DSF (92 header + 16 payload)
        val dsf = ByteArray(108)
        val bb = ByteBuffer.wrap(dsf).order(ByteOrder.LITTLE_ENDIAN)
        "DSD ".toByteArray(Charsets.US_ASCII).copyInto(dsf, 0)
        bb.putLong(4, 28L)
        bb.putLong(12, 108L)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(dsf, 28)
        bb.putLong(32, 52L)
        bb.putInt(40, 1) // version
        bb.putInt(44, 0) // format DSD raw
        bb.putInt(52, 2) // stereo
        bb.putInt(56, 2_822_400) // DSD64
        bb.putInt(60, 1) // LSB-first
        bb.putLong(64, 64L) // 64 samples/ch
        bb.putInt(72, 4096) // blockSize
        "data".toByteArray(Charsets.US_ASCII).copyInto(dsf, 80)
        bb.putLong(84, 28L) // 12 + 16 payload

        assertTrue(SACDDetector.isDsfHeader(dsf))
        val parsedDsf = DSDDecoder.parseDsfHeader(ByteArrayRandomAccessSource(dsf, "test.dsf"))
        assertNotNull(parsedDsf)
        assertEquals("DSF", parsedDsf!!.containerFormat)
        assertEquals("DSD64", parsedDsf.dsdRateLabel)
        assertEquals(2, parsedDsf.channels)
        assertTrue(parsedDsf.isLsbFirst)
        assertFalse(parsedDsf.isDstCompressed)
        assertEquals(92L, parsedDsf.dataOffset)

        // DSDIFF with DST compression
        val dff = ByteArray(128)
        val be = ByteBuffer.wrap(dff).order(ByteOrder.BIG_ENDIAN)
        "FRM8".toByteArray(Charsets.US_ASCII).copyInto(dff, 0)
        be.putLong(4, 116L)
        "DSD ".toByteArray(Charsets.US_ASCII).copyInto(dff, 12)
        "PROP".toByteArray(Charsets.US_ASCII).copyInto(dff, 16)
        be.putLong(20, 48L) // 4 + 16 + 14 + 16 = 50 -> keep simple
        "SND ".toByteArray(Charsets.US_ASCII).copyInto(dff, 28)
        "FS  ".toByteArray(Charsets.US_ASCII).copyInto(dff, 32)
        be.putLong(36, 4L)
        be.putInt(44, 5_644_800) // DSD128
        "CMPR".toByteArray(Charsets.US_ASCII).copyInto(dff, 48)
        be.putLong(52, 4L)
        "DST ".toByteArray(Charsets.US_ASCII).copyInto(dff, 60)
        be.putLong(20, 36L) // PROP ends at 28 + 36 = 64
        "DST ".toByteArray(Charsets.US_ASCII).copyInto(dff, 64)
        be.putLong(68, 32L)

        assertTrue(SACDDetector.isDsdiffHeader(dff))
        val parsedDff = DSDDecoder.parseDsdiffHeader(ByteArrayRandomAccessSource(dff, "test.dff"))
        assertNotNull(parsedDff)
        assertEquals("DSDIFF", parsedDff!!.containerFormat)
        assertEquals("DSD128", parsedDff.dsdRateLabel)
        assertTrue(parsedDff.isDstCompressed)
        assertEquals(76L, parsedDff.dataOffset)
    }

    @Test
    fun dsdFirDecimationOutputSymmetryAndNoClipping() {
        // All 0xFF (positive rail) vs all 0x00 (negative rail) for 1 stereo output frame (2ch * 8 bytes = 16 bytes)
        val posDsd = ByteArray(16) { 0xFF.toByte() }
        val negDsd = ByteArray(16) { 0x00.toByte() }

        val posPcm = DSDDecoder.decimateDsdBytesToPcm16(posDsd, channels = 2, isLsbFirst = true)
        val negPcm = DSDDecoder.decimateDsdBytesToPcm16(negDsd, channels = 2, isLsbFirst = true)
        assertEquals(4, posPcm.size)
        assertEquals(4, negPcm.size)

        val posSample = ByteBuffer.wrap(posPcm).order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt()
        val negSample = ByteBuffer.wrap(negPcm).order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt()
        assertTrue("Expected positive sample > 10000, got $posSample", posSample in 10000..32767)
        assertEquals(-posSample, negSample)
    }
}
