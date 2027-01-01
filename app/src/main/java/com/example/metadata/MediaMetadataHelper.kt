package com.example.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build

data class ExtractedAudioMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val bitrateBps: Int,
    val albumArt: Bitmap?
)

data class DeviceCodecInfo(
    val name: String,
    val mimeType: String,
    val isHardwareAccelerated: Boolean,
    val isSoftwareOnly: Boolean,
    val isVideo: Boolean
)

object MediaMetadataHelper {
    fun extractMetadata(context: Context, uri: Uri): ExtractedAudioMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val picBytes = retriever.embeddedPicture
            val art = picBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            ExtractedAudioMetadata(title, artist, album, duration, bitrate, art)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Queries the actual Android device MediaCodecList so codec support claims
     * are strictly verified at runtime instead of hardcoded or invented.
     */
    fun inspectDeviceDecoders(): List<DeviceCodecInfo> {
        return try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val results = mutableListOf<DeviceCodecInfo>()
            for (info in codecList.codecInfos) {
                if (info.isEncoder) continue
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    !info.name.startsWith("OMX.google.", ignoreCase = true) &&
                        !info.name.startsWith("c2.android.", ignoreCase = true)
                }
                val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isSoftwareOnly
                } else !isHw

                for (type in info.supportedTypes) {
                    val isVideo = type.startsWith("video/", ignoreCase = true)
                    val isAudio = type.startsWith("audio/", ignoreCase = true)
                    if (isVideo || isAudio) {
                        results.add(
                            DeviceCodecInfo(
                                name = info.name,
                                mimeType = type.lowercase(),
                                isHardwareAccelerated = isHw,
                                isSoftwareOnly = isSw,
                                isVideo = isVideo
                            )
                        )
                    }
                }
            }
            results.distinctBy { "${it.name}:${it.mimeType}" }
                .sortedWith(compareByDescending<DeviceCodecInfo> { it.isVideo }.thenBy { it.mimeType })
        } catch (_: Exception) {
            emptyList()
        }
    }
}
