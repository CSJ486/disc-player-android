package com.example.player

import android.view.Surface
import com.example.data.AspectRatioMode
import com.example.data.PlayerSettings
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Single active-engine coordinator ensuring two playback pipelines never run simultaneously
 * for the same media stream.
 */
class PlaybackController(
    val media3Engine: PlaybackEngine,
    val ffmpegEngine: PlaybackEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _activeBackend = MutableStateFlow(PlaybackBackend.MEDIA3)
    val activeBackend: StateFlow<PlaybackBackend> = _activeBackend.asStateFlow()

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var stateForwardJob: Job? = null

    init {
        observeEngine(media3Engine)
    }

    val activeEngine: PlaybackEngine
        get() = when (_activeBackend.value) {
            PlaybackBackend.MEDIA3 -> media3Engine
            PlaybackBackend.FFMPEG_NATIVE -> ffmpegEngine
        }

    fun switchBackend(target: PlaybackBackend): Boolean {
        if (target == _activeBackend.value) return true
        // Stop the currently running pipeline so two engines never decode simultaneously.
        activeEngine.stop()
        _activeBackend.value = target
        observeEngine(activeEngine)
        return true
    }

    private fun observeEngine(engine: PlaybackEngine) {
        stateForwardJob?.cancel()
        stateForwardJob = scope.launch {
            engine.state.collect { _state.value = it }
        }
    }

    fun applySettings(settings: PlayerSettings) {
        media3Engine.applySettings(settings)
        ffmpegEngine.applySettings(settings)
    }

    fun playQueue(discName: String, discType: DiscType, tracks: List<DiscTrack>, startIndex: Int = 0) {
        // Ensure the inactive engine is strictly stopped.
        val inactive = if (_activeBackend.value == PlaybackBackend.MEDIA3) ffmpegEngine else media3Engine
        inactive.stop()
        activeEngine.playQueue(discName, discType, tracks, startIndex)
    }

    fun attachSurface(surface: Surface?) = activeEngine.attachSurface(surface)
    fun togglePlayPause() = activeEngine.togglePlayPause()
    fun stop() = activeEngine.stop()
    fun seekTo(positionMs: Long) = activeEngine.seekTo(positionMs)
    fun seekToChapter(chapterMs: Long) = activeEngine.seekToChapter(chapterMs)
    fun skipNext() = activeEngine.skipNext()
    fun skipPrevious() = activeEngine.skipPrevious()
    fun jumpToQueueIndex(index: Int) = activeEngine.jumpToQueueIndex(index)
    fun setPlaybackSpeed(speed: Float) = activeEngine.setPlaybackSpeed(speed)
    fun setVolume(volume: Float) = activeEngine.setVolume(volume)
    fun setAspectRatio(ratio: AspectRatioMode) = activeEngine.setAspectRatio(ratio)
    fun toggleShuffle() = activeEngine.toggleShuffle()
    fun cycleRepeatMode() = activeEngine.cycleRepeatMode()
    fun selectAudioTrack(option: SelectableTrackOption) = activeEngine.selectAudioTrack(option)
    fun selectSubtitleTrack(option: SelectableTrackOption) = activeEngine.selectSubtitleTrack(option)
    fun dismissError() = activeEngine.dismissError()

    fun release() {
        stateForwardJob?.cancel()
        media3Engine.release()
        ffmpegEngine.release()
    }
}
