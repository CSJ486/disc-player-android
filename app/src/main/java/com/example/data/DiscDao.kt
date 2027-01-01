package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DiscDao {
    @Query("SELECT * FROM recent_media ORDER BY lastOpenedAt DESC LIMIT 50")
    fun observeRecentMedia(): Flow<List<RecentMediaEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecentMedia(item: RecentMediaEntity)

    @Query("DELETE FROM recent_media WHERE uriString = :uriString")
    suspend fun deleteRecentByUri(uriString: String)

    @Query("DELETE FROM recent_media")
    suspend fun clearRecentMedia()

    @Query("SELECT * FROM playback_history ORDER BY playedAt DESC LIMIT 100")
    fun observePlaybackHistory(): Flow<List<PlaybackHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(entry: PlaybackHistoryEntity)

    @Query("DELETE FROM playback_history WHERE id = :id")
    suspend fun deleteHistoryById(id: Long)

    @Query("DELETE FROM playback_history")
    suspend fun clearPlaybackHistory()

    @Query("SELECT * FROM playback_resume WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getResumePosition(mediaKey: String): PlaybackResumeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertResumePosition(entity: PlaybackResumeEntity)

    @Query("DELETE FROM playback_resume")
    suspend fun clearResumePositions()
}
