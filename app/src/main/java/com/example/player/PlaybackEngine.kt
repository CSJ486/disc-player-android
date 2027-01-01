package com.example.player

import android.view.Surface
import com.example.data.AspectRatioMode
import com.example.data.PlayerSettings
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import kotlinx.coroutines.flow.StateFlow

enum class PlaybackBackend(val label: String) {
    MEDIA3("AndroidX Media3"),
    FFMPEG_NATIVE("FFmpeg 9.1 Native")
}

/**
 * Shared contract implemented by both AndroidX Media3 and FFmpeg native backends.
 * PlaybackController guarantees only one active pipeline runs at any time.
 */
interface PlaybackEngine {
    val backend: PlaybackBackend
    val isAvailable: Boolean
    val state: StateFlow<PlaybackUiState>

    fun applySettings(settings: PlayerSettings)
    fun playQueue(discName: String, discType: DiscType, tracks: List<DiscTrack>, startIndex: Int = 0)
    fun attachSurface(surface: Surface?) {}
    fun togglePlayPause()
    fun stop()
    fun seekTo(positionMs: Long)
    fun seekToChapter(chapterMs: Long)
    fun skipNext()
    fun skipPrevious()
    fun jumpToQueueIndex(index: Int)
    fun setPlaybackSpeed(speed: Float)
    fun setVolume(volume: Float)
    fun setAspectRatio(ratio: AspectRatioMode)
    fun toggleShuffle()
    fun cycleRepeatMode()
    fun selectAudioTrack(option: SelectableTrackOption)
    fun selectSubtitleTrack(option: SelectableTrackOption)
    fun dismissError()
    fun release()
}
