package com.example.iso

import com.example.disc.DiscEntry
import com.example.disc.FilesystemType
import com.example.storage.FormatUtils
import com.example.storage.RandomAccessSource
import java.nio.charset.Charset
import java.util.Calendar
import java.util.TimeZone

data class IsoGeometry(
    val sectorSize: Int,
    val dataOffset: Int,
    val modeLabel: String
)

data class IsoParseOutcome(
    val filesystem: FilesystemType,
    val volumeId: String,
    val systemId: String,
    val publisherId: String,
    val logicalBlockSize: Int,
    val volumeSpaceSizeBlocks: Long,
    val geometry: IsoGeometry,
    val entries: List<DiscEntry>,
    val hasUdfSignature: Boolean,
    val hasJoliet: Boolean,
    val warnings: List<String> = emptyList()
)

data class NrgDetectionResult(
    val isNrg: Boolean,
    val version: String,
    val footerOffset: Long
)

object Iso9660Parser {
    private val SYNC_PATTERN = byteArrayOf(
        0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00
    )

    private const val CD001 = "CD001"
    private const val MAX_ENTRIES = 2500
    private const val MAX_DEPTH = 8

    fun detectGeometry(source: RandomAccessSource): IsoGeometry? {
        if (source.size < 2048L * 17L) return null

        // Check standard 2048-byte ISO 9660 sector 16 first.
        val isoProbe = source.readExact(16L * 2048L, 6)
        if (isoProbe.size == 6 && String(isoProbe, 1, 5, Charsets.US_ASCII) == CD001) {
            return IsoGeometry(sectorSize = 2048, dataOffset = 0, modeLabel = "ISO Mode 1 (2048 B/sector)")
        }

        // Check raw 2352-byte sector sync pattern at sector 0 or sector 16.
        val raw0 = source.readExact(0L, 16)
        if (raw0.size >= 16 && matchesSync(raw0)) {
            val mode = raw0[15].toInt() and 0xFF
            val dataOffset = if (mode == 2) 24 else 16
            val pvdPos = 16L * 2352L + dataOffset
            val rawProbe = source.readExact(pvdPos, 6)
            if (rawProbe.size == 6 && String(rawProbe, 1, 5, Charsets.US_ASCII) == CD001) {
                return IsoGeometry(
                    sectorSize = 2352,
                    dataOffset = dataOffset,
                    modeLabel = if (mode == 2) "RAW Mode 2 Form 1 (2352 B/sector)" else "RAW Mode 1 (2352 B/sector)"
                )
            }
            // Try alternate Mode 2 offset just in case
            val altOffset = if (dataOffset == 16) 24 else 16
            val altProbe = source.readExact(16L * 2352L + altOffset, 6)
            if (altProbe.size == 6 && String(altProbe, 1, 5, Charsets.US_ASCII) == CD001) {
                return IsoGeometry(
                    sectorSize = 2352,
                    dataOffset = altOffset,
                    modeLabel = if (altOffset == 24) "RAW Mode 2 Form 1 (2352 B/sector)" else "RAW Mode 1 (2352 B/sector)"
                )
            }
            // Raw CD image without ISO9660 (could be CD-DA audio BIN)
            return null
        }

        // Check 2336-byte Mode 2 (no sync header)
        val m2Probe = source.readExact(16L * 2336L + 8, 6)
        if (m2Probe.size == 6 && String(m2Probe, 1, 5, Charsets.US_ASCII) == CD001) {
            return IsoGeometry(sectorSize = 2336, dataOffset = 8, modeLabel = "Mode 2 (2336 B/sector)")
        }

        return null
    }

    fun detectUdfSignature(source: RandomAccessSource, geometry: IsoGeometry): Boolean {
        if (source.size < 257L * geometry.sectorSize) return false
        // Check Extended Area BEA01/NSR02/NSR03 right after ISO volume descriptors (sectors 17..25)
        var foundNs = false
        for (lba in 17L..32L) {
            val sector = readSector(source, geometry, lba)
            if (sector.size < 6) break
            val sig = String(sector, 1, 5, Charsets.US_ASCII)
            if (sig == "NSR02" || sig == "NSR03") {
                foundNs = true
                break
            }
        }
        // Check UDF Anchor Volume Descriptor Pointer at sector 256 (Tag ID == 2)
        val avdp = readSector(source, geometry, 256L)
        val hasAvdp = avdp.size >= 16 && readU16LE(avdp, 0) == 2
        return foundNs || hasAvdp
    }

    fun detectRawUdfOnly(source: RandomAccessSource): Boolean {
        if (source.size < 257L * 2048L) return false
        val avdp = source.readExact(256L * 2048L, 16)
        return avdp.size >= 16 && readU16LE(avdp, 0) == 2
    }

    fun detectNrgFooter(source: RandomAccessSource): NrgDetectionResult {
        if (source.size < 12) return NrgDetectionResult(false, "", -1)
        val tail12 = source.readExact(source.size - 12, 12)
        if (tail12.size == 12) {
            val sig = String(tail12, 0, 4, Charsets.US_ASCII)
            if (sig == "NER5") {
                val offset = readU64BE(tail12, 4)
                return NrgDetectionResult(true, "NER5 (Nero v2 64-bit)", offset)
            }
        }
        val tail8 = source.readExact(source.size - 8, 8)
        if (tail8.size == 8) {
            val sig = String(tail8, 0, 4, Charsets.US_ASCII)
            if (sig == "NERO") {
                val offset = readU32BE(tail8, 4)
                return NrgDetectionResult(true, "NERO (Nero v1 32-bit)", offset)
            }
        }
        return NrgDetectionResult(false, "", -1)
    }

    fun parse(source: RandomAccessSource): IsoParseOutcome? {
        val geometry = detectGeometry(source) ?: return null
        val warnings = mutableListOf<String>()

        var pvdSector: ByteArray? = null
        var svdJolietSector: ByteArray? = null

        for (lba in 16L..32L) {
            val sector = readSector(source, geometry, lba)
            if (sector.size < 2048) break
            val type = sector[0].toInt() and 0xFF
            val id = String(sector, 1, 5, Charsets.US_ASCII)
            if (id != CD001) continue
            when (type) {
                1 -> if (pvdSector == null) pvdSector = sector
                2 -> {
                    // Escape sequence at bytes 88..90 identifies Joliet UCS-2 levels 1..3
                    val e0 = sector[88].toInt() and 0xFF
                    val e1 = sector[89].toInt() and 0xFF
                    val e2 = sector[90].toInt() and 0xFF
                    val isJoliet = e0 == 0x25 && e1 == 0x2F && (e2 == 0x40 || e2 == 0x43 || e2 == 0x45)
                    if (isJoliet && svdJolietSector == null) {
                        svdJolietSector = sector
                    }
                }
                255 -> break // Volume Descriptor Set Terminator
            }
        }

        val primary = pvdSector ?: return null
        val useJoliet = svdJolietSector != null
        val activeVd = svdJolietSector ?: primary
        val charset = if (useJoliet) Charset.forName("UTF-16BE") else Charsets.ISO_8859_1

        val systemId = readString(activeVd, 8, 32, charset).ifBlank {
            readString(primary, 8, 32, Charsets.ISO_8859_1)
        }
        val volumeId = readString(activeVd, 40, 32, charset).ifBlank {
            readString(primary, 40, 32, Charsets.ISO_8859_1)
        }
        val publisherId = readString(activeVd, 318, 128, charset).ifBlank {
            readString(primary, 318, 128, Charsets.ISO_8859_1)
        }

        val volumeSpaceBlocks = readU32LE(primary, 80)
        val logicalBlockSize = readU16LE(primary, 128).let { if (it in 512..8192) it else 2048 }

        val rootExtentLba = readU32LE(activeVd, 156 + 2)
        val rootExtentLen = readU32LE(activeVd, 156 + 10)

        val hasUdf = detectUdfSignature(source, geometry)
        val filesystem = when {
            hasUdf -> FilesystemType.ISO_UDF_HYBRID
            useJoliet -> FilesystemType.JOLIET
            else -> FilesystemType.ISO_9660
        }

        val entries = mutableListOf<DiscEntry>()
        val visitedDirs = mutableSetOf<Long>()

        fun readDirectory(dirLba: Long, dirLength: Long, parentPath: String, depth: Int) {
            if (depth > MAX_DEPTH || entries.size >= MAX_ENTRIES || dirLength <= 0L) return
            if (!visitedDirs.add(dirLba)) return

            val safeLen = dirLength.coerceAtMost(4L * 1024L * 1024L).toInt()
            val dirBytes = ByteArray(safeLen)
            val numSectors = (safeLen + 2047) / 2048
            var copied = 0
            for (s in 0 until numSectors) {
                val sec = readSector(source, geometry, dirLba + s)
                if (sec.isEmpty()) break
                val take = minOf(2048, sec.size, safeLen - copied)
                System.arraycopy(sec, 0, dirBytes, copied, take)
                copied += take
            }

            var pos = 0
            while (pos < copied && entries.size < MAX_ENTRIES) {
                val recordLen = dirBytes[pos].toInt() and 0xFF
                if (recordLen == 0) {
                    // Advance to next 2048-byte sector boundary
                    val nextSector = ((pos / 2048) + 1) * 2048
                    if (nextSector <= pos) break
                    pos = nextSector
                    continue
                }
                if (pos + recordLen > copied || recordLen < 34) break

                val extentLba = readU32LE(dirBytes, pos + 2)
                val dataLen = readU32LE(dirBytes, pos + 10)
                val dateMs = parseIsoDate(dirBytes, pos + 18)
                val flags = dirBytes[pos + 25].toInt() and 0xFF
                val isDir = (flags and 0x02) != 0
                val nameLen = dirBytes[pos + 32].toInt() and 0xFF

                if (pos + 33 + nameLen <= copied && nameLen > 0) {
                    val isDot = nameLen == 1 && (dirBytes[pos + 33].toInt() == 0x00 || dirBytes[pos + 33].toInt() == 0x01)
                    if (!isDot) {
                        val rawName = if (useJoliet && nameLen >= 2) {
                            String(dirBytes, pos + 33, nameLen - (nameLen % 2), charset)
                        } else {
                            String(dirBytes, pos + 33, nameLen, Charsets.ISO_8859_1)
                        }
                        val cleanName = rawName.substringBefore(';').trimEnd('.')
                        if (cleanName.isNotEmpty()) {
                            val relPath = if (parentPath.isEmpty()) cleanName else "$parentPath/$cleanName"
                            val ext = FormatUtils.fileExtension(cleanName)
                            val isVideo = !isDir && ext in FormatUtils.VIDEO_EXTENSIONS
                            val isAudio = !isDir && ext in FormatUtils.AUDIO_EXTENSIONS
                            entries.add(
                                DiscEntry(
                                    name = cleanName,
                                    relativePath = relPath,
                                    isDirectory = isDir,
                                    sizeBytes = if (isDir) 0L else dataLen,
                                    lastModifiedMs = dateMs,
                                    startLba = extentLba,
                                    isPlayableMedia = isVideo || isAudio,
                                    isAudio = isAudio,
                                    mimeType = guessMimeType(ext)
                                )
                            )
                            if (isDir) {
                                readDirectory(extentLba, dataLen, relPath, depth + 1)
                            }
                        }
                    }
                }
                pos += recordLen
            }
        }

        readDirectory(rootExtentLba, rootExtentLen, "", 0)

        if (entries.size >= MAX_ENTRIES) {
            warnings.add("Directory listing capped at $MAX_ENTRIES entries for memory safety.")
        }

        return IsoParseOutcome(
            filesystem = filesystem,
            volumeId = volumeId,
            systemId = systemId,
            publisherId = publisherId,
            logicalBlockSize = logicalBlockSize,
            volumeSpaceSizeBlocks = volumeSpaceBlocks,
            geometry = geometry,
            entries = entries,
            hasUdfSignature = hasUdf,
            hasJoliet = useJoliet,
            warnings = warnings
        )
    }

    fun readSector(source: RandomAccessSource, geometry: IsoGeometry, lba: Long): ByteArray {
        val offset = lba * geometry.sectorSize.toLong() + geometry.dataOffset.toLong()
        return source.readExact(offset, 2048)
    }

    private fun matchesSync(bytes: ByteArray): Boolean {
        if (bytes.size < SYNC_PATTERN.size) return false
        for (i in SYNC_PATTERN.indices) {
            if (bytes[i] != SYNC_PATTERN[i]) return false
        }
        return true
    }

    private fun readString(data: ByteArray, offset: Int, length: Int, charset: Charset): String {
        if (offset + length > data.size) return ""
        return String(data, offset, length, charset)
            .replace("\u0000", "")
            .trim()
    }

    private fun parseIsoDate(data: ByteArray, offset: Int): Long {
        if (offset + 7 > data.size) return 0L
        return try {
            val year = 1900 + (data[offset].toInt() and 0xFF)
            val month = (data[offset + 1].toInt() and 0xFF) - 1
            val day = data[offset + 2].toInt() and 0xFF
            val hour = data[offset + 3].toInt() and 0xFF
            val minute = data[offset + 4].toInt() and 0xFF
            val second = data[offset + 5].toInt() and 0xFF
            val tzOffsetQuarterHours = data[offset + 6].toInt() // signed byte
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.set(year, month.coerceIn(0, 11), day.coerceIn(1, 31), hour, minute, second)
            cal.set(Calendar.MILLISECOND, 0)
            cal.timeInMillis - (tzOffsetQuarterHours * 15L * 60L * 1000L)
        } catch (_: Exception) {
            0L
        }
    }

    fun readU16LE(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    fun readU32LE(data: ByteArray, offset: Int): Long =
        (data[offset].toLong() and 0xFF) or
            ((data[offset + 1].toLong() and 0xFF) shl 8) or
            ((data[offset + 2].toLong() and 0xFF) shl 16) or
            ((data[offset + 3].toLong() and 0xFF) shl 24)

    fun readU32BE(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)

    fun readU64BE(data: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = (result shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        return result
    }

    fun guessMimeType(ext: String): String? = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mpg", "mpeg", "vob", "dat" -> "video/mpeg"
        "m2ts", "mts", "ts" -> "video/mp2t"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "m4a", "aac" -> "audio/aac"
        "ac3" -> "audio/ac3"
        "eac3" -> "audio/eac3"
        else -> null
    }
}
