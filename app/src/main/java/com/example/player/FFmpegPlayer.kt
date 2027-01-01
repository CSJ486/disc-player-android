package com.example.player

import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.Surface
import com.example.data.AspectRatioMode
import com.example.data.PlayerSettings
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import com.example.nativebridge.FFmpegNativeBridge
import com.example.nativebridge.NativeLibraryRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

/**
 * Native FFmpeg 9.1 "Gauss" PlaybackEngine backend via JNI + custom SAF AVIOContext.
 * Reports an explicit error when libdiscplayer_native.so is not packaged in the APK.
 */
class FFmpegPlayer(
    private val context: Context,
    private val availabilityCheck: () -> Boolean = {
        NativeLibraryRegistry.isNativeBridgeLoaded && NativeLibraryRegistry.ffmpegVersion != null
    }
) : PlaybackEngine {

    override val backend: PlaybackBackend = PlaybackBackend.FFMPEG_NATIVE
    override val isAvailable: Boolean get() = availabilityCheck()

    private val _state = MutableStateFlow(PlaybackUiState(decoderInfo = "FFmpeg 9.1 Native"))
    override val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var nativeHandle: Long = 0L
    private var openPfd: ParcelFileDescriptor? = null

    override fun applySettings(settings: PlayerSettings) {
        _state.update {
            it.copy(
                playbackSpeed = settings.defaultPlaybackSpeed,
                aspectRatio = settings.defaultAspectRatio
            )
        }
        if (nativeHandle != 0L) {
            FFmpegNativeBridge.nativeSetSpeed(nativeHandle, settings.defaultPlaybackSpeed)
        }
    }

    override fun playQueue(discName: String, discType: DiscType, tracks: List<DiscTrack>, startIndex: Int) {
        val track = tracks.getOrNull(startIndex) ?: return
        if (!isAvailable) {
            _state.update {
                it.copy(
                    hasMedia = true,
                    discName = discName,
                    discType = discType,
                    queue = tracks,
                    currentIndex = startIndex,
                    isAudioOnly = track.isAudio,
                    isPlaying = false,
                    errorCodeLabel = "NATIVE_LIB_NOT_BUNDLED",
                    errorMessage = "FFmpeg 9.1 native library (libdiscplayer_native.so) is not bundled in this APK. " +
                        "Build with NDK/CMake using -PenableNativeBuild=true or switch the playback engine to AndroidX Media3."
                )
            }
            return
        }

        stop()
        try {
            val pfd = context.contentResolver.openFileDescriptor(track.sourceSpec.uri, "r")
                ?: throw IOException("Unable to open seekable file descriptor for FFmpeg AVIOContext.")
            openPfd = pfd
            val handle = FFmpegNativeBridge.nativeOpenFd(pfd.fd)
            if (handle == 0L) {
                throw IOException("FFmpeg avformat_open_input failed for '${track.title}'.")
            }
            nativeHandle = handle
            val durationMs = FFmpegNativeBridge.nativeGetDurationMs(handle)
            _state.update {
                it.copy(
                    hasMedia = true,
                    discName = discName,
                    discType = discType,
                    queue = tracks,
                    currentIndex = startIndex,
                    isAudioOnly = track.isAudio,
                    isPlaying = true,
                    durationMs = durationMs,
                    positionMs = 0L,
                    errorMessage = null,
                    errorCodeLabel = null,
                    decoderInfo = "FFmpeg ${NativeLibraryRegistry.ffmpegVersion ?: "9.1"}"
                )
            }
        } catch (e: Exception) {
            stop()
            _state.update {
                it.copy(
                    hasMedia = true,
                    discName = discName,
                    discType = discType,
                    queue = tracks,
                    currentIndex = startIndex,
                    isPlaying = false,
                    errorCodeLabel = "FFMPEG_OPEN_FAILED",
                    errorMessage = e.message ?: "Native FFmpeg failed to open media stream."
                )
            }
        }
    }

    override fun attachSurface(surface: Surface?) {
        if (nativeHandle != 0L && isAvailable) {
            FFmpegNativeBridge.nativeSetSurface(nativeHandle, surface)
        }
    }

    override fun togglePlayPause() {
        if (nativeHandle == 0L || !isAvailable) return
        val nextPlaying = !_state.value.isPlaying
        FFmpegNativeBridge.nativeSetPaused(nativeHandle, !nextPlaying)
        _state.update { it.copy(isPlaying = nextPlaying) }
    }

    override fun stop() {
        if (nativeHandle != 0L && isAvailable) {
            FFmpegNativeBridge.nativeRelease(nativeHandle)
        }
        nativeHandle = 0L
        runCatching { openPfd?.close() }
        openPfd = null
        _state.update { it.copy(isPlaying = false, positionMs = 0L) }
    }

    override fun seekTo(positionMs: Long) {
        if (nativeHandle != 0L && isAvailable) {
            FFmpegNativeBridge.nativeSeekMs(nativeHandle, positionMs.coerceAtLeast(0L))
            _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
        }
    }

    override fun seekToChapter(chapterMs: Long) = seekTo(chapterMs)
    override fun skipNext() {
        val st = _state.value
        if (st.currentIndex + 1 < st.queue.size) playQueue(st.discName, st.discType, st.queue, st.currentIndex + 1)
    }
    override fun skipPrevious() {
        val st = _state.value
        if (st.currentIndex - 1 >= 0) playQueue(st.discName, st.discType, st.queue, st.currentIndex - 1)
    }
    override fun jumpToQueueIndex(index: Int) {
        val st = _state.value
        if (index in st.queue.indices) playQueue(st.discName, st.discType, st.queue, index)
    }
    override fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        if (nativeHandle != 0L && isAvailable) FFmpegNativeBridge.nativeSetSpeed(nativeHandle, clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
    }
    override fun setVolume(volume: Float) {
        _state.update { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }
    override fun setAspectRatio(ratio: AspectRatioMode) {
        _state.update { it.copy(aspectRatio = ratio) }
    }
    override fun toggleShuffle() {
        _state.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }
    override fun cycleRepeatMode() {
        val next = when (_state.value.repeatMode) {
            RepeatModeState.OFF -> RepeatModeState.ALL
            RepeatModeState.ALL -> RepeatModeState.ONE
            RepeatModeState.ONE -> RepeatModeState.OFF
        }
        _state.update { it.copy(repeatMode = next) }
    }
    override fun selectAudioTrack(option: SelectableTrackOption) = Unit
    override fun selectSubtitleTrack(option: SelectableTrackOption) = Unit
    override fun dismissError() {
        _state.update { it.copy(errorMessage = null, errorCodeLabel = null) }
    }
    override fun release() = stop()
}
