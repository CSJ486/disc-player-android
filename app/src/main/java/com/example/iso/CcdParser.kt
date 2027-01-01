package com.example.iso

data class CcdDiscInfo(
    val version: Int,
    val sessionCount: Int,
    val trackCount: Int,
    val sections: Map<String, Map<String, String>>
)

/**
 * Real INI parser for CloneCD (.ccd) descriptor files.
 */
object CcdParser {
    fun parse(content: String): CcdDiscInfo? {
        val sections = linkedMapOf<String, LinkedHashMap<String, String>>()
        var currentSection: String? = null

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length - 1).trim()
                sections.getOrPut(currentSection) { linkedMapOf() }
            } else if (currentSection != null && '=' in line) {
                val idx = line.indexOf('=')
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                sections[currentSection]?.put(key, value)
            }
        }

        val cloneCd = sections["CloneCD"] ?: return null
        val version = cloneCd["Version"]?.toIntOrNull() ?: return null
        val disc = sections["Disc"]
        val sessionCount = disc?.get("Sessions")?.toIntOrNull() ?: 1
        val trackCount = sections.keys.count { it.startsWith("Entry ") }

        return CcdDiscInfo(
            version = version,
            sessionCount = sessionCount,
            trackCount = trackCount,
            sections = sections
        )
    }
}
