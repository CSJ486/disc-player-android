package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.AspectRatioMode
import com.example.data.PlayerSettings
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import com.example.disc.PlayableSourceSpec
import com.example.nativebridge.NativeLibraryRegistry
import com.example.player.FFmpegPlayer
import com.example.player.PlaybackBackend
import com.example.player.PlaybackController
import com.example.player.PlaybackEngine
import com.example.player.PlaybackUiState
import com.example.player.SelectableTrackOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeEngine(override val backend: PlaybackBackend) : PlaybackEngine {
    override val isAvailable: Boolean = true
    private val _state = MutableStateFlow(PlaybackUiState())
    override val state: StateFlow<PlaybackUiState> = _state
    var stopCount = 0
    var playCount = 0

    override fun applySettings(settings: PlayerSettings) = Unit
    override fun playQueue(discName: String, discType: DiscType, tracks: List<DiscTrack>, startIndex: Int) {
        playCount++
    }
    override fun togglePlayPause() = Unit
    override fun stop() { stopCount++ }
    override fun seekTo(positionMs: Long) = Unit
    override fun seekToChapter(chapterMs: Long) = Unit
    override fun skipNext() = Unit
    override fun skipPrevious() = Unit
    override fun jumpToQueueIndex(index: Int) = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun setVolume(volume: Float) = Unit
    override fun setAspectRatio(ratio: AspectRatioMode) = Unit
    override fun toggleShuffle() = Unit
    override fun cycleRepeatMode() = Unit
    override fun selectAudioTrack(option: SelectableTrackOption) = Unit
    override fun selectSubtitleTrack(option: SelectableTrackOption) = Unit
    override fun dismissError() = Unit
    override fun release() = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NativeEngineIntegrationTest {

    @Test
    fun `native registry reports honest runtime availability`() {
        val report = NativeLibraryRegistry.getComponentReport()
        val media3 = report.first { it.id == "media3" }
        val ffmpeg = report.first { it.id == "ffmpeg" }
        assertTrue(media3.isLoaded)
        assertEquals("1.11.1", media3.version)
        assertEquals("9.1", ffmpeg.version)
        // On JVM test runner without bundled .so, FFmpeg must honestly report not loaded.
        assertFalse(ffmpeg.isLoaded)
    }

    @Test
    fun `ffmpeg player reports explicit error when native library is not bundled`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ffmpeg = FFmpegPlayer(ctx, availabilityCheck = { false })
        val track = DiscTrack(
            number = 1,
            title = "Sample.mpg",
            sourceSpec = PlayableSourceSpec(Uri.parse("content://test/sample.mpg"), "Sample.mpg")
        )
        ffmpeg.playQueue("Test Disc", DiscType.VCD, listOf(track), 0)
        assertFalse(ffmpeg.state.value.isPlaying)
        assertEquals("NATIVE_LIB_NOT_BUNDLED", ffmpeg.state.value.errorCodeLabel)
        assertNotNull(ffmpeg.state.value.errorMessage)
    }

    @Test
    fun `playback controller stops inactive engine when switching backends or starting playback`() {
        val media3 = FakeEngine(PlaybackBackend.MEDIA3)
        val ffmpeg = FakeEngine(PlaybackBackend.FFMPEG_NATIVE)
        val controller = PlaybackController(media3, ffmpeg)
        val track = DiscTrack(
            number = 1,
            title = "Test",
            sourceSpec = PlayableSourceSpec(Uri.parse("content://test/a.mp4"), "Test")
        )

        controller.playQueue("Disc", DiscType.MEDIA_FILE, listOf(track), 0)
        assertEquals(1, media3.playCount)
        assertEquals(0, ffmpeg.playCount)
        assertEquals(1, ffmpeg.stopCount)

        controller.switchBackend(PlaybackBackend.FFMPEG_NATIVE)
        assertEquals(1, media3.stopCount)

        controller.playQueue("Disc", DiscType.MEDIA_FILE, listOf(track), 0)
        assertEquals(1, ffmpeg.playCount)
        assertEquals(2, media3.stopCount)
    }
}
