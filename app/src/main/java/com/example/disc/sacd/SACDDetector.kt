package com.example.disc.sacd

import com.example.storage.RandomAccessSource

data class SacdLayoutDetection(
    val isSacd: Boolean,
    val sectorSize: Int,
    val dataOffset: Int,
    val modeLabel: String
)

object SACDDetector {
    const val MASTER_TOC_LSN = 510L
    const val MASTER_TOC_MAGIC = "SACDMTOC"
    const val TWO_CH_TOC_MAGIC = "TWOCHTOC"
    const val MUL_CH_TOC_MAGIC = "MULCHTOC"

    /**
     * Detects Scarlet Book SACD ISO images for both 2048-byte standard ISO sectors
     * and 2064-byte raw sectors (12-byte header + 2048-byte data + 4-byte EDC).
     */
    fun detectSacdImage(
        source: RandomAccessSource,
        explicitSectorSize: Int? = null
    ): SacdLayoutDetection? {
        val candidates = when (explicitSectorSize) {
            2048 -> listOf(2048 to 0)
            2064 -> listOf(2064 to 12)
            else -> listOf(2048 to 0, 2064 to 12)
        }
        for ((secSize, dataOff) in candidates) {
            val pos = MASTER_TOC_LSN * secSize.toLong() + dataOff.toLong()
            if (pos + 8L <= source.size) {
                val probe = source.readExact(pos, 8)
                if (probe.size == 8 && String(probe, Charsets.US_ASCII) == MASTER_TOC_MAGIC) {
                    val label = if (secSize == 2064) "SACD Raw (2064 B/sector)" else "SACD ISO (2048 B/sector)"
                    return SacdLayoutDetection(true, secSize, dataOff, label)
                }
            }
        }
        return null
    }

    fun isDsfHeader(prefix: ByteArray): Boolean {
        return prefix.size >= 32 &&
            String(prefix, 0, 4, Charsets.US_ASCII) == "DSD " &&
            String(prefix, 28, 4, Charsets.US_ASCII) == "fmt "
    }

    fun isDsdiffHeader(prefix: ByteArray): Boolean {
        return prefix.size >= 16 &&
            String(prefix, 0, 4, Charsets.US_ASCII) == "FRM8" &&
            String(prefix, 12, 4, Charsets.US_ASCII) == "DSD "
    }
}
