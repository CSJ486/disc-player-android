package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recent_media")
data class RecentMediaEntity(
    @PrimaryKey val uriString: String,
    val title: String,
    val discType: String,
    val imageFormat: String,
    val isTreeUri: Boolean,
    val sizeBytes: Long,
    val trackCount: Int,
    val lastOpenedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playback_history")
data class PlaybackHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uriString: String,
    val title: String,
    val discType: String,
    val isAudio: Boolean,
    val durationMs: Long,
    val playedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playback_resume")
data class PlaybackResumeEntity(
    @PrimaryKey val mediaKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long = System.currentTimeMillis()
)
