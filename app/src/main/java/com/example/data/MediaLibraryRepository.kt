package com.example.data

import com.example.disc.DiscParseResult
import kotlinx.coroutines.flow.Flow

class MediaLibraryRepository(private val dao: DiscDao) {
    val recentMedia: Flow<List<RecentMediaEntity>> = dao.observeRecentMedia()
    val playbackHistory: Flow<List<PlaybackHistoryEntity>> = dao.observePlaybackHistory()

    suspend fun recordRecentDisc(disc: DiscParseResult) {
        dao.upsertRecentMedia(
            RecentMediaEntity(
                uriString = disc.sourceUri.toString(),
                title = disc.discName,
                discType = disc.discType.name,
                imageFormat = disc.imageFormat.displayName,
                isTreeUri = disc.isTreeUri,
                sizeBytes = disc.totalSizeBytes,
                trackCount = disc.tracks.size,
                lastOpenedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun recordPlayback(
        uriString: String,
        title: String,
        discType: String,
        isAudio: Boolean,
        durationMs: Long
    ) {
        dao.insertHistory(
            PlaybackHistoryEntity(
                uriString = uriString,
                title = title,
                discType = discType,
                isAudio = isAudio,
                durationMs = durationMs,
                playedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun saveResumePosition(mediaKey: String, positionMs: Long, durationMs: Long) {
        if (positionMs < 2000L) return
        val effectivePos = if (durationMs > 5000L && positionMs >= durationMs - 3000L) 0L else positionMs
        dao.upsertResumePosition(
            PlaybackResumeEntity(
                mediaKey = mediaKey,
                positionMs = effectivePos,
                durationMs = durationMs,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun getResumePosition(mediaKey: String): Long {
        return dao.getResumePosition(mediaKey)?.positionMs ?: 0L
    }

    suspend fun removeRecent(uriString: String) = dao.deleteRecentByUri(uriString)
    suspend fun clearRecent() = dao.clearRecentMedia()
    suspend fun removeHistory(id: Long) = dao.deleteHistoryById(id)
    suspend fun clearHistory() {
        dao.clearPlaybackHistory()
        dao.clearResumePositions()
    }
}
