package com.example.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.example.data.AspectRatioMode
import com.example.data.MediaLibraryRepository
import com.example.data.PlayerSettings
import com.example.disc.DiscTrack
import com.example.disc.DiscType
import com.example.disc.PlayableSourceSpec
import com.example.disc.sacd.DSDDecoder
import com.example.metadata.MediaMetadataHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
class DiscPlayerEngine(
    private val context: Context,
    private val repository: MediaLibraryRepository
) : PlaybackEngine {
    override val backend: PlaybackBackend = PlaybackBackend.MEDIA3
    override val isAvailable: Boolean = true
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val specRegistry = ConcurrentHashMap<String, PlayableSourceSpec>()
    private val trackSelector = DefaultTrackSelector(context)

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(
            DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        )
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                DiscDataSourceFactory(context) { uri -> specRegistry[uri.toString()] }
            )
        )
        .setTrackSelector(trackSelector)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _state = MutableStateFlow(PlaybackUiState())
    override val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var positionTicker: Job? = null
    private var currentSettings: PlayerSettings = PlayerSettings()

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) startTicker() else stopTickerAndSave()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                _state.update {
                    it.copy(
                        isBuffering = buffering,
                        durationMs = exoPlayer.duration.coerceAtLeast(it.durationMs)
                    )
                }
                if (playbackState == Player.STATE_ENDED) {
                    saveCurrentResume()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = exoPlayer.currentMediaItemIndex.coerceAtLeast(0)
                val queue = _state.value.queue
                val track = queue.getOrNull(idx)
                _state.update {
                    it.copy(
                        currentIndex = idx,
                        isAudioOnly = track?.isAudio ?: it.isAudioOnly,
                        chapters = track?.chapters ?: emptyList(),
                        artist = track?.performer ?: "",
                        album = track?.album ?: it.discName,
                        durationMs = track?.durationMs ?: 0L,
                        positionMs = 0L,
                        albumArt = null,
                        errorMessage = null,
                        errorCodeLabel = null,
                        sourceTelemetry = track?.sourceSpec?.audioTelemetry,
                        outputCapabilities = if (track?.isAudio == true) DSDDecoder.queryOutputCapabilities(context) else it.outputCapabilities
                    )
                }
                if (track != null) {
                    loadAudioMetadataIfApplicable(track)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateSelectableTracks(tracks)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                _state.update { it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height) }
            }

            override fun onPlayerError(error: PlaybackException) {
                val humanMessage = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                        "No compatible hardware or software decoder is available on this device for this stream (${error.message ?: "unsupported codec"})."
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                        "This container format is unsupported or the media file is damaged (${error.message ?: "parse error"})."
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        "The referenced media file or track could not be located."
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                        "Read position exceeded file size — image or track may be truncated."
                    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR ->
                        "Protected/DRM content cannot be decoded."
                    else -> error.message ?: "An unexpected playback error occurred."
                }
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = humanMessage,
                        errorCodeLabel = error.errorCodeName
                    )
                }
            }
        })
    }

    override fun applySettings(settings: PlayerSettings) {
        currentSettings = settings
        exoPlayer.setPlaybackSpeed(settings.defaultPlaybackSpeed)
        _state.update {
            it.copy(
                playbackSpeed = settings.defaultPlaybackSpeed,
                aspectRatio = settings.defaultAspectRatio
            )
        }
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !settings.subtitlesEnabled)
            .setPreferredTextLanguage(settings.preferredSubtitleLang)
            .build()
    }

    override fun playQueue(
        discName: String,
        discType: DiscType,
        tracks: List<DiscTrack>,
        startIndex: Int
    ) {
        if (tracks.isEmpty()) return
        specRegistry.clear()

        val mediaItems = tracks.mapIndexed { idx, track ->
            val spec = track.sourceSpec
            val virtualUri = buildPlaybackUri(spec, idx)
            specRegistry[virtualUri.toString()] = spec
            MediaItem.Builder()
                .setMediaId("${discName}_$idx")
                .setUri(virtualUri)
                .setMimeType(spec.mimeType)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.performer.ifBlank { null })
                        .setAlbumTitle(track.album.ifBlank { discName })
                        .build()
                )
                .build()
        }

        val clampedStart = startIndex.coerceIn(0, tracks.lastIndex)
        val firstTrack = tracks[clampedStart]

        _state.update {
            it.copy(
                hasMedia = true,
                discName = discName,
                discType = discType,
                queue = tracks,
                currentIndex = clampedStart,
                isAudioOnly = firstTrack.isAudio,
                chapters = firstTrack.chapters,
                artist = firstTrack.performer,
                album = firstTrack.album.ifBlank { discName },
                durationMs = firstTrack.durationMs,
                positionMs = 0L,
                albumArt = null,
                errorMessage = null,
                errorCodeLabel = null,
                decoderInfo = if (currentSettings.hardwareDecoding) "Hardware preferred" else "Software fallback",
                sourceTelemetry = firstTrack.sourceSpec.audioTelemetry,
                outputCapabilities = if (firstTrack.isAudio) DSDDecoder.queryOutputCapabilities(context) else null
            )
        }

        exoPlayer.setMediaItems(mediaItems, clampedStart, firstTrack.sourceSpec.initialSeekMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        exoPlayer.setPlaybackSpeed(currentSettings.defaultPlaybackSpeed)

        scope.launch {
            if (currentSettings.resumePlayback && !firstTrack.isAudio) {
                val resumeKey = mediaKeyFor(firstTrack)
                val savedPos = repository.getResumePosition(resumeKey)
                if (savedPos > 2000L) {
                    exoPlayer.seekTo(savedPos)
                }
            }
            repository.recordPlayback(
                uriString = firstTrack.sourceSpec.uri.toString(),
                title = firstTrack.title,
                discType = discType.displayName,
                isAudio = firstTrack.isAudio,
                durationMs = firstTrack.durationMs
            )
        }

        loadAudioMetadataIfApplicable(firstTrack)
    }

    private fun buildPlaybackUri(spec: PlayableSourceSpec, index: Int): Uri {
        return when (spec.streamMode) {
            com.example.disc.PlaybackStreamMode.STANDARD_URI -> spec.uri
            else -> spec.uri.buildUpon()
                .fragment("disc_${spec.streamMode.name}_${index}_${spec.startLba}_${spec.byteOffset}")
                .build()
        }
    }

    private fun loadAudioMetadataIfApplicable(track: DiscTrack) {
        if (!track.isAudio || track.sourceSpec.streamMode != com.example.disc.PlaybackStreamMode.STANDARD_URI) return
        scope.launch {
            val meta = withContext(Dispatchers.IO) {
                MediaMetadataHelper.extractMetadata(context, track.sourceSpec.uri)
            }
            if (meta != null && _state.value.currentTrack == track) {
                _state.update {
                    it.copy(
                        artist = meta.artist ?: it.artist,
                        album = meta.album ?: it.album,
                        albumArt = meta.albumArt,
                        durationMs = if (meta.durationMs > 0) meta.durationMs else it.durationMs
                    )
                }
            }
        }
    }

    override fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(0L)
            }
            exoPlayer.play()
        }
    }

    override fun stop() {
        saveCurrentResume()
        exoPlayer.stop()
        _state.update { it.copy(isPlaying = false, positionMs = 0L) }
    }

    override fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        exoPlayer.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    override fun seekToChapter(chapterMs: Long) = seekTo(chapterMs)

    override fun skipNext() {
        val chapters = _state.value.chapters
        if (!_state.value.isAudioOnly && chapters.size > 1) {
            val pos = exoPlayer.currentPosition
            val nextChapter = chapters.firstOrNull { it.startMs > pos + 1500L }
            if (nextChapter != null) {
                seekTo(nextChapter.startMs)
                return
            }
        }
        if (exoPlayer.hasNextMediaItem()) exoPlayer.seekToNextMediaItem()
    }

    override fun skipPrevious() {
        val chapters = _state.value.chapters
        if (!_state.value.isAudioOnly && chapters.size > 1) {
            val pos = exoPlayer.currentPosition
            val prevChapter = chapters.lastOrNull { it.startMs < pos - 2500L }
            if (prevChapter != null) {
                seekTo(prevChapter.startMs)
                return
            }
        }
        if (exoPlayer.currentPosition > 3000L) {
            exoPlayer.seekTo(0L)
        } else if (exoPlayer.hasPreviousMediaItem()) {
            exoPlayer.seekToPreviousMediaItem()
        }
    }

    override fun jumpToQueueIndex(index: Int) {
        if (index in _state.value.queue.indices) {
            exoPlayer.seekTo(index, 0L)
            exoPlayer.play()
        }
    }

    override fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        exoPlayer.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        exoPlayer.volume = clamped
        _state.update { it.copy(volume = clamped) }
    }

    override fun setAspectRatio(ratio: AspectRatioMode) {
        _state.update { it.copy(aspectRatio = ratio) }
    }

    override fun toggleShuffle() {
        val next = !exoPlayer.shuffleModeEnabled
        exoPlayer.shuffleModeEnabled = next
        _state.update { it.copy(shuffleEnabled = next) }
    }

    override fun cycleRepeatMode() {
        val next = when (_state.value.repeatMode) {
            RepeatModeState.OFF -> {
                exoPlayer.repeatMode = Player.REPEAT_MODE_ALL
                RepeatModeState.ALL
            }
            RepeatModeState.ALL -> {
                exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
                RepeatModeState.ONE
            }
            RepeatModeState.ONE -> {
                exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
                RepeatModeState.OFF
            }
        }
        _state.update { it.copy(repeatMode = next) }
    }

    override fun selectAudioTrack(option: SelectableTrackOption) {
        val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        val override = TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setOverrideForType(override)
            .build()
    }

    override fun selectSubtitleTrack(option: SelectableTrackOption) {
        if (option.isDisabledOption) {
            trackSelector.parameters = trackSelector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
            return
        }
        val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        val override = TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(override)
            .build()
    }

    override fun dismissError() {
        _state.update { it.copy(errorMessage = null, errorCodeLabel = null) }
    }

    private fun updateSelectableTracks(tracks: Tracks) {
        val audioOpts = mutableListOf<SelectableTrackOption>()
        val subOpts = mutableListOf(
            SelectableTrackOption(
                groupIndex = -1,
                trackIndex = -1,
                label = "Subtitles Off",
                language = "",
                isSelected = trackSelector.parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT),
                isDisabledOption = true
            )
        )

        tracks.groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                val fmt = group.getTrackFormat(tIdx)
                val lang = fmt.language ?: "und"
                val label = fmt.label ?: buildString {
                    append(lang.uppercase())
                    if (fmt.sampleMimeType != null) append(" • ${fmt.sampleMimeType!!.substringAfter('/').uppercase()}")
                    if (fmt.channelCount > 0) append(" • ${fmt.channelCount}ch")
                }
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> audioOpts.add(
                        SelectableTrackOption(gIdx, tIdx, label, lang, group.isTrackSelected(tIdx))
                    )
                    C.TRACK_TYPE_TEXT -> subOpts.add(
                        SelectableTrackOption(gIdx, tIdx, label, lang, group.isTrackSelected(tIdx))
                    )
                }
            }
        }
        _state.update { it.copy(audioTracks = audioOpts, subtitleTracks = subOpts) }
    }

    private fun startTicker() {
        positionTicker?.cancel()
        positionTicker = scope.launch {
            while (isActive) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.takeIf { it > 0L } ?: _state.value.durationMs
                _state.update { it.copy(positionMs = pos, durationMs = dur) }
                delay(500L)
            }
        }
    }

    private fun stopTickerAndSave() {
        positionTicker?.cancel()
        saveCurrentResume()
    }

    private fun saveCurrentResume() {
        val track = _state.value.currentTrack ?: return
        val pos = exoPlayer.currentPosition
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        if (pos > 2000L && !track.isAudio) {
            scope.launch {
                repository.saveResumePosition(mediaKeyFor(track), pos, dur)
            }
        }
    }

    private fun mediaKeyFor(track: DiscTrack): String =
        "${track.sourceSpec.uri}|${track.sourceSpec.streamMode.name}|${track.sourceSpec.startLba}|${track.sourceSpec.byteOffset}"

    override fun release() {
        stopTickerAndSave()
        exoPlayer.release()
    }
}
