package com.example

import com.example.audiocd.CueSheetParser
import com.example.audiocd.WavHeaderParser
import com.example.bluray.BlurayBinaryParser
import com.example.dvd.DvdIfoParser
import com.example.iso.CcdParser
import com.example.iso.Iso9660Parser
import com.example.storage.ByteArrayRandomAccessSource
import com.example.vcd.VcdInfoParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscParsersUnitTest {

    @Test
    fun `cue sheet parser extracts tracks, metadata, MSF offsets, and durations`() {
        val cue = """
            CATALOG 0012345678901
            PERFORMER "Reference Quartet"
            TITLE "Live Session"
            FILE "disc.bin" BINARY
              TRACK 01 AUDIO
                TITLE "Opening Overture"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Nocturne in C"
                INDEX 00 03:20:00
                INDEX 01 03:22:00
        """.trimIndent()

        val totalBinBytes = (7L * 60L * 75L) * 2352L
        val parsed = CueSheetParser.parse(cue, totalBinBytes)

        assertEquals("Live Session", parsed.title)
        assertEquals("Reference Quartet", parsed.performer)
        assertEquals("0012345678901", parsed.catalog)
        assertEquals(2, parsed.tracks.size)
        assertEquals("Opening Overture", parsed.tracks[0].title)
        assertEquals(0L, parsed.tracks[0].startMs)
        assertEquals(200_000L, parsed.tracks[0].durationMs)
        assertEquals(202_000L, parsed.tracks[1].startMs)
        assertEquals(218_000L, parsed.tracks[1].durationMs)
        assertTrue(parsed.warnings.isEmpty())
    }

    @Test
    fun `cue sheet parser reports warnings for malformed or orphaned directives`() {
        val cue = """
            TRACK 01 AUDIO
              INDEX 01 00:75:90
        """.trimIndent()

        val parsed = CueSheetParser.parse(cue)
        assertTrue("Expected warnings for missing FILE and bad MSF", parsed.warnings.size >= 2)
    }

    @Test
    fun `wav header parser reads canonical CD-DA header accurately`() {
        val pcmBytes = 44100L * 4L * 10L // 10 seconds
        val header = WavHeaderParser.buildCdDaWavHeader(pcmBytes)
        val parsed = WavHeaderParser.parse(ByteArrayRandomAccessSource(header, "test.wav"))

        assertNotNull(parsed)
        assertTrue(parsed!!.isPcm)
        assertEquals(44100, parsed.sampleRate)
        assertEquals(2, parsed.channels)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(10_000L, parsed.durationMs)
    }

    @Test
    fun `iso 9660 parser reads synthetic volume descriptor and directory entry`() {
        val totalSectors = 22
        val image = ByteArray(totalSectors * 2048)

        fun writeU32Both(pos: Int, v: Int) {
            image[pos] = (v and 0xFF).toByte()
            image[pos + 1] = ((v shr 8) and 0xFF).toByte()
            image[pos + 2] = ((v shr 16) and 0xFF).toByte()
            image[pos + 3] = ((v shr 24) and 0xFF).toByte()
            image[pos + 4] = ((v shr 24) and 0xFF).toByte()
            image[pos + 5] = ((v shr 16) and 0xFF).toByte()
            image[pos + 6] = ((v shr 8) and 0xFF).toByte()
            image[pos + 7] = (v and 0xFF).toByte()
        }

        // Sector 16: PVD
        val pvd = 16 * 2048
        image[pvd] = 1
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(image, pvd + 1)
        image[pvd + 6] = 1
        "TEST_SYS".toByteArray(Charsets.US_ASCII).copyInto(image, pvd + 8)
        "DEMO_DISC_2026".toByteArray(Charsets.US_ASCII).copyInto(image, pvd + 40)
        writeU32Both(pvd + 80, totalSectors)
        image[pvd + 128] = 0x00
        image[pvd + 129] = 0x08 // 2048 LE
        // Root directory record at pvd + 156 pointing to sector 20
        image[pvd + 156] = 34
        writeU32Both(pvd + 156 + 2, 20)
        writeU32Both(pvd + 156 + 10, 2048)
        image[pvd + 156 + 25] = 0x02
        image[pvd + 156 + 32] = 1
        image[pvd + 156 + 33] = 0

        // Sector 17: Terminator
        val term = 17 * 2048
        image[term] = 255.toByte()
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(image, term + 1)

        // Sector 20: Root directory with MOVIE.MPG;1
        val dir = 20 * 2048
        val fname = "MOVIE.MPG;1".toByteArray(Charsets.US_ASCII)
        val recLen = 33 + fname.size + ((fname.size + 1) % 2)
        image[dir] = recLen.toByte()
        writeU32Both(dir + 2, 21)
        writeU32Both(dir + 10, 1024)
        image[dir + 18] = 126 // 2026
        image[dir + 19] = 5
        image[dir + 20] = 12
        image[dir + 25] = 0
        image[dir + 32] = fname.size.toByte()
        fname.copyInto(image, dir + 33)

        val outcome = Iso9660Parser.parse(ByteArrayRandomAccessSource(image, "demo.iso"))
        assertNotNull(outcome)
        assertEquals("DEMO_DISC_2026", outcome!!.volumeId)
        assertEquals(1, outcome.entries.size)
        assertEquals("MOVIE.MPG", outcome.entries[0].name)
        assertTrue(outcome.entries[0].isPlayableMedia)
        assertEquals(21L, outcome.entries[0].startLba)
        assertEquals(1024L, outcome.entries[0].sizeBytes)
    }

    @Test
    fun `nrg footer detector recognizes NER5 signature and rejects invalid bytes`() {
        val valid = ByteArray(100)
        "NER5".toByteArray(Charsets.US_ASCII).copyInto(valid, 88)
        valid[99] = 0x40
        val res = Iso9660Parser.detectNrgFooter(ByteArrayRandomAccessSource(valid, "test.nrg"))
        assertTrue(res.isNrg)
        assertEquals(0x40L, res.footerOffset)

        val bad = ByteArray(100)
        assertFalse(Iso9660Parser.detectNrgFooter(ByteArrayRandomAccessSource(bad, "bad.nrg")).isNrg)
    }

    @Test
    fun `ccd parser reads CloneCD metadata`() {
        val ccdText = """
            [CloneCD]
            Version=3
            [Disc]
            Sessions=1
            [Entry 0]
            Session=1
            [Entry 1]
            Session=1
        """.trimIndent()
        val info = CcdParser.parse(ccdText)
        assertNotNull(info)
        assertEquals(3, info!!.version)
        assertEquals(1, info.sessionCount)
        assertEquals(2, info.trackCount)
    }

    @Test
    fun `vcd info parser detects VIDEO_CD and SUPERVCD signatures and CDXA header`() {
        val vcd = ByteArray(64)
        "VIDEO_CD".toByteArray(Charsets.US_ASCII).copyInto(vcd, 0)
        vcd[8] = 2; vcd[9] = 0
        "ALBUM_ONE".toByteArray(Charsets.US_ASCII).copyInto(vcd, 10)
        vcd[27] = 1; vcd[29] = 1
        val parsedVcd = VcdInfoParser.parse(vcd)
        assertNotNull(parsedVcd)
        assertFalse(parsedVcd!!.isSvcd)
        assertEquals("2.0", parsedVcd.version)

        val svcd = ByteArray(64)
        "SUPERVCD".toByteArray(Charsets.US_ASCII).copyInto(svcd, 0)
        svcd[8] = 1; svcd[9] = 0
        assertTrue(VcdInfoParser.parse(svcd)!!.isSvcd)

        val cdxa = ByteArray(32)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(cdxa, 0)
        "CDXA".toByteArray(Charsets.US_ASCII).copyInto(cdxa, 8)
        assertTrue(VcdInfoParser.isRiffCdxa(cdxa))
    }

    @Test
    fun `dvd ifo parser parses VMG, VTS streams, BCD duration, and detects CSS scrambling`() {
        val vmg = ByteArray(256)
        "DVDVIDEO-VMG".toByteArray(Charsets.US_ASCII).copyInto(vmg, 0)
        vmg[0x21] = 0x11
        vmg[0x3F] = 3
        val vmgInfo = DvdIfoParser.parseVmg(vmg)
        assertNotNull(vmgInfo)
        assertEquals("1.1", vmgInfo!!.specVersion)
        assertEquals(3, vmgInfo.titleSetCount)

        val vts = ByteArray(4096)
        "DVDVIDEO-VTS".toByteArray(Charsets.US_ASCII).copyInto(vts, 0)
        vts[0x21] = 0x11
        // Video attr: MPEG-2 (01), PAL (01), 16:9 (11) -> 01011100 00000000 = 0x5C00
        vts[0x200] = 0x5C
        vts[0x201] = 0x00
        // 1 audio stream: AC-3 (000), 6ch (5), lang "en"
        vts[0x203] = 1
        vts[0x204] = 0x00
        vts[0x205] = 0x05
        vts[0x206] = 'e'.code.toByte()
        vts[0x207] = 'n'.code.toByte()
        // 1 subtitle stream: "ja"
        vts[0x255] = 1
        vts[0x258] = 'j'.code.toByte()
        vts[0x259] = 'a'.code.toByte()
        // PGCIT at sector 1 (offset 2048)
        vts[0xCF] = 1
        val pgcit = 2048
        vts[pgcit + 1] = 1 // 1 PGC
        vts[pgcit + 8 + 7] = 16 // relative offset 16 -> 2064
        vts[pgcit + 16 + 2] = 4 // 4 chapters
        // BCD 01:02:03:00 (25 fps)
        vts[pgcit + 16 + 4] = 0x01
        vts[pgcit + 16 + 5] = 0x02
        vts[pgcit + 16 + 6] = 0x03
        vts[pgcit + 16 + 7] = 0x00

        val vtsInfo = DvdIfoParser.parseVts(vts)
        assertNotNull(vtsInfo)
        assertEquals("MPEG-2", vtsInfo!!.videoStream?.codec)
        assertEquals("16:9", vtsInfo.aspectRatio)
        assertEquals("AC-3", vtsInfo.audioStreams[0].codec)
        assertEquals("en", vtsInfo.audioStreams[0].language)
        assertEquals("ja", vtsInfo.subtitleStreams[0].language)
        assertEquals(4, vtsInfo.pgcs[0].chapterCount)
        assertEquals(3_723_000L, vtsInfo.pgcs[0].durationMs)

        // CSS scrambling test
        val scrambled = ByteArray(2048)
        scrambled[0] = 0x00; scrambled[1] = 0x00; scrambled[2] = 0x01; scrambled[3] = 0xBA.toByte()
        scrambled[0x14] = 0x10 // scrambling bit set
        assertTrue(DvdIfoParser.detectCssScrambling(scrambled))

        val clean = ByteArray(2048)
        clean[0] = 0x00; clean[1] = 0x00; clean[2] = 0x01; clean[3] = 0xBA.toByte()
        assertFalse(DvdIfoParser.detectCssScrambling(clean))
    }

    @Test
    fun `bluray mpls parser reads clip name, 45kHz duration, and chapter marks`() {
        val mpls = ByteArray(256)
        "MPLS0200".toByteArray(Charsets.US_ASCII).copyInto(mpls, 0)
        // playlistStart = 58
        mpls[11] = 58
        // markStart = 120
        mpls[15] = 120

        // PlayList section at 58
        mpls[58 + 7] = 1 // 1 PlayItem
        // PlayItem len = 40 at 68
        mpls[68 + 1] = 40
        "00001".toByteArray(Charsets.US_ASCII).copyInto(mpls, 70)
        "M2TS".toByteArray(Charsets.US_ASCII).copyInto(mpls, 75)
        // inTime = 45000 (1s), outTime = 45000 * 61 (61s) -> 60_000ms
        val inT = 45000
        val outT = 45000 * 61
        mpls[84] = ((inT shr 24) and 0xFF).toByte()
        mpls[85] = ((inT shr 16) and 0xFF).toByte()
        mpls[86] = ((inT shr 8) and 0xFF).toByte()
        mpls[87] = (inT and 0xFF).toByte()
        mpls[88] = ((outT shr 24) and 0xFF).toByte()
        mpls[89] = ((outT shr 16) and 0xFF).toByte()
        mpls[90] = ((outT shr 8) and 0xFF).toByte()
        mpls[91] = (outT and 0xFF).toByte()

        // Mark section at 120
        mpls[120 + 5] = 1
        mpls[126 + 1] = 1 // entry-mark
        val markT = 45000 * 31 // 30s into clip
        mpls[126 + 4] = ((markT shr 24) and 0xFF).toByte()
        mpls[126 + 5] = ((markT shr 16) and 0xFF).toByte()
        mpls[126 + 6] = ((markT shr 8) and 0xFF).toByte()
        mpls[126 + 7] = (markT and 0xFF).toByte()

        val parsed = BlurayBinaryParser.parseMpls(mpls)
        assertNotNull(parsed)
        assertEquals("MPLS0200", parsed!!.signature)
        assertEquals("00001.M2TS", parsed.playItems[0].clipName)
        assertEquals(60_000L, parsed.totalDurationMs)
        assertEquals(1, parsed.chapters.size)
        assertEquals(30_000L, parsed.chapters[0].startMs)

        // Invalid signature returns null
        assertNull(BlurayBinaryParser.parseMpls(ByteArray(64)))
    }
}
