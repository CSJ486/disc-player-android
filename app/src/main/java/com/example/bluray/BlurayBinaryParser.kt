package com.example.bluray

import com.example.disc.DiscChapter
import com.example.disc.DiscStreamInfo
import com.example.disc.StreamKind
import com.example.iso.Iso9660Parser

data class BlurayPlayItem(
    val clipName: String,
    val codecId: String,
    val inTime45k: Long,
    val outTime45k: Long,
    val streams: List<DiscStreamInfo>
) {
    val durationMs: Long get() = ((outTime45k - inTime45k).coerceAtLeast(0L) * 1000L) / 45000L
}

data class BlurayPlaylist(
    val signature: String,
    val playItems: List<BlurayPlayItem>,
    val chapters: List<DiscChapter>
) {
    val totalDurationMs: Long get() = playItems.sumOf { it.durationMs }
}

data class BlurayClipInfo(
    val signature: String,
    val clipApplicationType: Int,
    val streamCount: Int
)

/**
 * Real binary parser for Blu-ray Disc MPLS playlists and CLPI clip info files.
 */
object BlurayBinaryParser {
    private val VALID_MPLS = setOf("MPLS0100", "MPLS0200", "MPLS0300")
    private val VALID_CLPI = setOf("HDMV0100", "HDMV0200", "HDMV0300")

    fun parseMpls(bytes: ByteArray): BlurayPlaylist? {
        if (bytes.size < 40) return null
        val sig = String(bytes, 0, 8, Charsets.US_ASCII)
        if (sig !in VALID_MPLS) return null

        val playlistStart = Iso9660Parser.readU32BE(bytes, 8).toInt()
        val markStart = Iso9660Parser.readU32BE(bytes, 12).toInt()
        val playItems = mutableListOf<BlurayPlayItem>()

        if (playlistStart > 0 && playlistStart + 10 <= bytes.size) {
            val numPlayItems = readU16BE(bytes, playlistStart + 6)
            var cursor = playlistStart + 10

            for (i in 0 until numPlayItems.coerceAtMost(200)) {
                if (cursor + 2 > bytes.size) break
                val itemLen = readU16BE(bytes, cursor)
                val itemStart = cursor + 2
                if (itemStart + itemLen > bytes.size || itemLen < 22) break

                val clipName = String(bytes, itemStart, 5, Charsets.US_ASCII).trim()
                val codecId = String(bytes, itemStart + 5, 4, Charsets.US_ASCII).trim()
                // Skip reserved (2 bytes) + flags (1 byte) + ref_to_STC_id (1 byte) = offset 13 (actually 11 + 1 + 1 = 13 -> inTime at +14)
                val inTime = Iso9660Parser.readU32BE(bytes, itemStart + 14)
                val outTime = Iso9660Parser.readU32BE(bytes, itemStart + 18)

                // Parse STN table if room remains
                val streams = mutableListOf<DiscStreamInfo>()
                if (itemStart + 34 <= bytes.size) {
                    var scanPos = itemStart + 22
                    // UO_mask_table (8 bytes) + random_access (1) + still_mode (1) + still_time (2) = 12 bytes
                    scanPos += 12
                    if (scanPos + 16 <= itemStart + itemLen) {
                        val stnLen = readU16BE(bytes, scanPos)
                        if (stnLen >= 14 && scanPos + 16 <= bytes.size) {
                            val numVideo = bytes[scanPos + 4].toInt() and 0xFF
                            val numAudio = bytes[scanPos + 5].toInt() and 0xFF
                            val numPg = bytes[scanPos + 6].toInt() and 0xFF
                            var stCursor = scanPos + 16
                            repeat(numVideo.coerceAtMost(4)) { idx ->
                                val parsed = parseStreamEntry(bytes, stCursor, StreamKind.VIDEO, idx)
                                if (parsed != null) {
                                    streams.add(parsed.first)
                                    stCursor = parsed.second
                                }
                            }
                            repeat(numAudio.coerceAtMost(16)) { idx ->
                                val parsed = parseStreamEntry(bytes, stCursor, StreamKind.AUDIO, idx)
                                if (parsed != null) {
                                    streams.add(parsed.first)
                                    stCursor = parsed.second
                                }
                            }
                            repeat(numPg.coerceAtMost(16)) { idx ->
                                val parsed = parseStreamEntry(bytes, stCursor, StreamKind.SUBTITLE, idx)
                                if (parsed != null) {
                                    streams.add(parsed.first)
                                    stCursor = parsed.second
                                }
                            }
                        }
                    }
                }

                playItems.add(
                    BlurayPlayItem(
                        clipName = "$clipName.M2TS",
                        codecId = codecId,
                        inTime45k = inTime,
                        outTime45k = outTime,
                        streams = streams
                    )
                )
                cursor = itemStart + itemLen
            }
        }

        val chapters = mutableListOf<DiscChapter>()
        if (markStart > 0 && markStart + 6 <= bytes.size) {
            val numMarks = readU16BE(bytes, markStart + 4)
            var mCursor = markStart + 6
            val baseInTime = playItems.firstOrNull()?.inTime45k ?: 0L
            var chapterNum = 1
            for (m in 0 until numMarks.coerceAtMost(300)) {
                if (mCursor + 14 > bytes.size) break
                val markType = bytes[mCursor + 1].toInt() and 0xFF
                val refItemId = readU16BE(bytes, mCursor + 2)
                val markTimestamp = Iso9660Parser.readU32BE(bytes, mCursor + 4)
                if (markType == 1) { // entry-mark (chapter)
                    val itemStart45k = playItems.getOrNull(refItemId)?.inTime45k ?: baseInTime
                    val relMs = ((markTimestamp - itemStart45k).coerceAtLeast(0L) * 1000L) / 45000L
                    chapters.add(
                        DiscChapter(
                            number = chapterNum,
                            title = "Chapter $chapterNum",
                            startMs = relMs
                        )
                    )
                    chapterNum++
                }
                mCursor += 14
            }
        }

        return BlurayPlaylist(sig, playItems, chapters)
    }

    fun parseClpi(bytes: ByteArray): BlurayClipInfo? {
        if (bytes.size < 40) return null
        val sig = String(bytes, 0, 8, Charsets.US_ASCII)
        if (sig !in VALID_CLPI) return null
        val programInfoStart = Iso9660Parser.readU32BE(bytes, 12).toInt()
        var streamCount = 0
        if (programInfoStart > 0 && programInfoStart + 14 <= bytes.size) {
            streamCount = bytes[programInfoStart + 12].toInt() and 0xFF
        }
        return BlurayClipInfo(
            signature = sig,
            clipApplicationType = 1,
            streamCount = streamCount
        )
    }

    private fun parseStreamEntry(
        bytes: ByteArray,
        offset: Int,
        kind: StreamKind,
        index: Int
    ): Pair<DiscStreamInfo, Int>? {
        if (offset + 2 > bytes.size) return null
        val entryLen = bytes[offset].toInt() and 0xFF
        val attrStart = offset + 1 + entryLen
        if (attrStart + 1 > bytes.size) return null
        val pid = if (entryLen >= 3 && offset + 4 <= bytes.size) readU16BE(bytes, offset + 2) else null
        val attrLen = bytes[attrStart].toInt() and 0xFF
        val attrData = attrStart + 1
        if (attrData + attrLen > bytes.size) return null

        val codingType = if (attrLen >= 1) bytes[attrData].toInt() and 0xFF else 0
        val codecName = streamCodingTypeToName(codingType)
        val lang = if (attrLen >= 5 && kind != StreamKind.VIDEO) {
            val l = String(bytes, attrData + 2, 3, Charsets.US_ASCII).trim('\u0000', ' ')
            l.ifBlank { "und" }
        } else "und"

        val nextOffset = attrData + attrLen
        return DiscStreamInfo(
            index = index,
            kind = kind,
            codec = codecName,
            language = lang,
            pid = pid
        ) to nextOffset
    }

    private fun streamCodingTypeToName(codingType: Int): String = when (codingType) {
        0x02 -> "MPEG-2 Video"
        0x1B -> "H.264 / AVC"
        0x24 -> "H.265 / HEVC"
        0xEA -> "VC-1"
        0x80 -> "LPCM"
        0x81 -> "AC-3 (Dolby Digital)"
        0x82 -> "DTS"
        0x83 -> "Dolby TrueHD"
        0x84 -> "E-AC-3 (Dolby Digital Plus)"
        0x85 -> "DTS-HD High Resolution"
        0x86 -> "DTS-HD Master Audio"
        0x90 -> "PGS Subtitle"
        0x91 -> "IGS Menu Graphics"
        0x92 -> "Text Subtitle"
        else -> "Stream (0x${codingType.toString(16).uppercase()})"
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
