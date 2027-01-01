package com.example.player

import android.graphics.Bitmap
import com.example.data.AspectRatioMode
import com.example.disc.AudioSourceTelemetry
import com.example.disc.DiscChapter
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import com.example.disc.sacd.AudioOutputCapabilities

data class SelectableTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String,
    val isSelected: Boolean,
    val isDisabledOption: Boolean = false
)

enum class RepeatModeState(val label: String) {
    OFF("Off"),
    ALL("All"),
    ONE("One")
}

data class PlaybackUiState(
    val hasMedia: Boolean = false,
    val discName: String = "",
    val discType: DiscType = DiscType.UNKNOWN,
    val queue: List<DiscTrack> = emptyList(),
    val currentIndex: Int = 0,
    val isAudioOnly: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val volume: Float = 1.0f,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeState = RepeatModeState.OFF,
    val aspectRatio: AspectRatioMode = AspectRatioMode.FIT,
    val audioTracks: List<SelectableTrackOption> = emptyList(),
    val subtitleTracks: List<SelectableTrackOption> = emptyList(),
    val chapters: List<DiscChapter> = emptyList(),
    val albumArt: Bitmap? = null,
    val artist: String = "",
    val album: String = "",
    val errorMessage: String? = null,
    val errorCodeLabel: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val decoderInfo: String = "",
    val sourceTelemetry: AudioSourceTelemetry? = null,
    val outputCapabilities: AudioOutputCapabilities? = null
) {
    val currentTrack: DiscTrack? get() = queue.getOrNull(currentIndex)
}
