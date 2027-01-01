package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.AspectRatioMode
import com.example.data.PlaybackHistoryEntity
import com.example.data.PlayerSettings
import com.example.data.RecentMediaEntity
import com.example.data.ThemeMode
import com.example.disc.DiscEntry
import com.example.disc.DiscLoadState
import com.example.disc.DiscParseResult
import com.example.disc.DiscSortOption
import com.example.disc.DiscTrack
import com.example.disc.PlayableSourceSpec
import com.example.metadata.DeviceCodecInfo
import com.example.metadata.MediaMetadataHelper
import com.example.player.PlaybackService
import com.example.player.PlaybackUiState
import com.example.player.SelectableTrackOption
import com.example.storage.SafHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppScreen(val route: String) {
    HOME("home"),
    LIBRARY("library"),
    FORMATS("formats"),
    SETTINGS("settings"),
    DISC_BROWSER("disc_browser"),
    VIDEO_PLAYER("video_player"),
    AUDIO_PLAYER("audio_player")
}

class MainViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    val recentMedia: StateFlow<List<RecentMediaEntity>> = container.repository.recentMedia
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playbackHistory: StateFlow<List<PlaybackHistoryEntity>> = container.repository.playbackHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<PlayerSettings> = container.preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PlayerSettings())

    val playbackState: StateFlow<PlaybackUiState> = container.playbackController.state
    val activeBackend: StateFlow<com.example.player.PlaybackBackend> = container.playbackController.activeBackend

    private val _discLoadState = MutableStateFlow<DiscLoadState>(DiscLoadState.Idle)
    val discLoadState: StateFlow<DiscLoadState> = _discLoadState.asStateFlow()

    private val _sortOption = MutableStateFlow(DiscSortOption.NAME)
    val sortOption: StateFlow<DiscSortOption> = _sortOption.asStateFlow()

    private val _deviceCodecs = MutableStateFlow<List<DeviceCodecInfo>>(emptyList())
    val deviceCodecs: StateFlow<List<DeviceCodecInfo>> = _deviceCodecs.asStateFlow()

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val backStack = ArrayDeque<AppScreen>()

    val exoPlayer get() = container.playerEngine.exoPlayer

    init {
        viewModelScope.launch {
            settings.collect { s ->
                container.playbackController.applySettings(s)
            }
        }
        viewModelScope.launch {
            val codecs = withContext(Dispatchers.IO) {
                MediaMetadataHelper.inspectDeviceDecoders()
            }
            _deviceCodecs.value = codecs
        }
    }

    fun navigateTo(screen: AppScreen, resetRoot: Boolean = false) {
        if (resetRoot) {
            backStack.clear()
            _currentScreen.value = screen
        } else if (_currentScreen.value != screen) {
            backStack.addLast(_currentScreen.value)
            _currentScreen.value = screen
        }
    }

    fun navigateBack(): Boolean {
        if (backStack.isEmpty()) return false
        _currentScreen.value = backStack.removeLast()
        return true
    }

    fun openDiscImage(uri: Uri) {
        SafHelper.takePersistableReadPermission(getApplication(), uri)
        _discLoadState.value = DiscLoadState.Loading("Reading disc image metadata...")
        navigateTo(AppScreen.DISC_BROWSER)
        viewModelScope.launch {
            val result = container.discIdentifier.loadDocument(getApplication(), uri, forceMediaFile = false)
            _discLoadState.value = result
            if (result is DiscLoadState.Loaded) {
                container.repository.recordRecentDisc(result.disc)
            }
        }
    }

    fun openDiscFolder(treeUri: Uri) {
        SafHelper.takePersistableReadPermission(getApplication(), treeUri)
        _discLoadState.value = DiscLoadState.Loading("Scanning disc directory structure...")
        navigateTo(AppScreen.DISC_BROWSER)
        viewModelScope.launch {
            val result = container.discIdentifier.loadFolder(getApplication(), treeUri)
            _discLoadState.value = result
            if (result is DiscLoadState.Loaded) {
                container.repository.recordRecentDisc(result.disc)
            }
        }
    }

    fun openMediaFile(uri: Uri) {
        SafHelper.takePersistableReadPermission(getApplication(), uri)
        _discLoadState.value = DiscLoadState.Loading("Opening media file...")
        viewModelScope.launch {
            val result = container.discIdentifier.loadDocument(getApplication(), uri, forceMediaFile = true)
            _discLoadState.value = result
            if (result is DiscLoadState.Loaded) {
                container.repository.recordRecentDisc(result.disc)
                val firstTrack = result.disc.tracks.firstOrNull()
                if (firstTrack != null) {
                    playTrack(result.disc, 0)
                } else {
                    navigateTo(AppScreen.DISC_BROWSER)
                }
            } else {
                navigateTo(AppScreen.DISC_BROWSER)
            }
        }
    }

    fun reopenRecent(item: RecentMediaEntity) {
        val uri = Uri.parse(item.uriString)
        if (item.isTreeUri) {
            openDiscFolder(uri)
        } else {
            openDiscImage(uri)
        }
    }

    fun playTrack(disc: DiscParseResult, index: Int) {
        if (disc.isDrmProtected) {
            _discLoadState.value = DiscLoadState.Error(
                title = "Copy-Protected Content",
                message = disc.protectionMessage
                    ?: "Encrypted disc content cannot be played. DRM circumvention is not supported."
            )
            return
        }
        val track = disc.tracks.getOrNull(index) ?: return
        startPlaybackService()
        container.playbackController.playQueue(
            discName = disc.discName,
            discType = disc.discType,
            tracks = disc.tracks,
            startIndex = index
        )
        navigateTo(if (track.isAudio) AppScreen.AUDIO_PLAYER else AppScreen.VIDEO_PLAYER)
    }

    fun playEntry(disc: DiscParseResult, entry: DiscEntry) {
        if (!entry.isPlayableMedia) return
        val existingIdx = disc.tracks.indexOfFirst { it.title.equals(entry.name, true) || it.sourceSpec.uri == entry.uri }
        if (existingIdx >= 0) {
            playTrack(disc, existingIdx)
            return
        }
        val uri = entry.uri ?: disc.sourceUri
        val streamMode = if (entry.uri == null && !disc.isTreeUri) {
            com.example.disc.PlaybackStreamMode.ISO_SUBFILE
        } else {
            com.example.disc.PlaybackStreamMode.STANDARD_URI
        }
        val track = DiscTrack(
            number = 1,
            title = entry.name,
            album = disc.discName,
            sizeBytes = entry.sizeBytes,
            isAudio = entry.isAudio,
            sourceSpec = PlayableSourceSpec(
                uri = uri,
                title = entry.name,
                mimeType = entry.mimeType,
                streamMode = streamMode,
                sectorSize = disc.sectorSize,
                startLba = entry.startLba,
                fileLength = entry.sizeBytes,
                isAudioOnly = entry.isAudio
            )
        )
        startPlaybackService()
        container.playbackController.playQueue(disc.discName, disc.discType, listOf(track), 0)
        navigateTo(if (entry.isAudio) AppScreen.AUDIO_PLAYER else AppScreen.VIDEO_PLAYER)
    }

    fun resumeActivePlayer() {
        val pb = playbackState.value
        if (!pb.hasMedia) return
        navigateTo(if (pb.isAudioOnly) AppScreen.AUDIO_PLAYER else AppScreen.VIDEO_PLAYER)
    }

    private fun startPlaybackService() {
        runCatching {
            val ctx = getApplication<Application>()
            ctx.startService(Intent(ctx, PlaybackService::class.java))
        }
    }

    fun setSortOption(option: DiscSortOption) {
        _sortOption.value = option
    }

    fun switchPlaybackBackend(backend: com.example.player.PlaybackBackend) {
        container.playbackController.switchBackend(backend)
    }

    // Player controls delegated to PlaybackController
    fun togglePlayPause() = container.playbackController.togglePlayPause()
    fun stopPlayback() = container.playbackController.stop()
    fun seekTo(ms: Long) = container.playbackController.seekTo(ms)
    fun seekToChapter(ms: Long) = container.playbackController.seekToChapter(ms)
    fun skipNext() = container.playbackController.skipNext()
    fun skipPrevious() = container.playbackController.skipPrevious()
    fun jumpToQueueIndex(index: Int) = container.playbackController.jumpToQueueIndex(index)
    fun setPlaybackSpeed(speed: Float) = container.playbackController.setPlaybackSpeed(speed)
    fun setVolume(volume: Float) = container.playbackController.setVolume(volume)
    fun setAspectRatio(ratio: AspectRatioMode) = container.playbackController.setAspectRatio(ratio)
    fun toggleShuffle() = container.playbackController.toggleShuffle()
    fun cycleRepeatMode() = container.playbackController.cycleRepeatMode()
    fun selectAudioTrack(option: SelectableTrackOption) = container.playbackController.selectAudioTrack(option)
    fun selectSubtitleTrack(option: SelectableTrackOption) = container.playbackController.selectSubtitleTrack(option)
    fun dismissPlaybackError() = container.playbackController.dismissError()

    // Library mutations
    fun removeRecent(uriString: String) = viewModelScope.launch { container.repository.removeRecent(uriString) }
    fun clearRecentMedia() = viewModelScope.launch { container.repository.clearRecent() }
    fun removeHistory(id: Long) = viewModelScope.launch { container.repository.removeHistory(id) }
    fun clearPlaybackHistory() = viewModelScope.launch { container.repository.clearHistory() }

    // Settings mutations
    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { container.preferences.setThemeMode(mode) }
    fun setHardwareDecoding(enabled: Boolean) = viewModelScope.launch { container.preferences.setHardwareDecoding(enabled) }
    fun setSoftwareFallback(enabled: Boolean) = viewModelScope.launch { container.preferences.setSoftwareFallback(enabled) }
    fun setDefaultAspectRatio(ratio: AspectRatioMode) = viewModelScope.launch { container.preferences.setDefaultAspectRatio(ratio) }
    fun setSubtitlesEnabled(enabled: Boolean) = viewModelScope.launch { container.preferences.setSubtitlesEnabled(enabled) }
    fun setResumePlayback(enabled: Boolean) = viewModelScope.launch { container.preferences.setResumePlayback(enabled) }
    fun setDefaultPlaybackSpeed(speed: Float) = viewModelScope.launch { container.preferences.setDefaultPlaybackSpeed(speed) }

    class Factory(
        private val application: Application,
        private val container: AppContainer
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(application, container) as T
        }
    }
}
