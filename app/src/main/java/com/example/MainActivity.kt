package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.screens.DiscBrowserScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SupportedFormatsScreen
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.theme.DiscPlayerTheme
import com.example.ui.viewmodel.AppScreen
import com.example.ui.viewmodel.MainViewModel

private data class NavDestination(
    val screen: AppScreen,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val TOP_DESTINATIONS = listOf(
    NavDestination(AppScreen.HOME, R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home),
    NavDestination(AppScreen.LIBRARY, R.string.nav_library, Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
    NavDestination(AppScreen.FORMATS, R.string.nav_formats, Icons.Filled.Album, Icons.Outlined.Album),
    NavDestination(AppScreen.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
)

class MainActivity : ComponentActivity() {
    private var incomingIntent: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingIntent = intent

        val app = application as DiscPlayerApp
        setContent {
            val vm: MainViewModel = viewModel(
                factory = MainViewModel.Factory(app, app.container)
            )
            val settings by vm.settings.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                incomingIntent?.data?.let { uri ->
                    vm.openDiscImage(uri)
                    incomingIntent = null
                }
            }

            DiscPlayerTheme(themeMode = settings.themeMode) {
                DiscPlayerRoot(vm = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntent = intent
    }
}

@Composable
private fun DiscPlayerRoot(vm: MainViewModel) {
    val currentScreen by vm.currentScreen.collectAsStateWithLifecycle()
    val recentMedia by vm.recentMedia.collectAsStateWithLifecycle()
    val playbackHistory by vm.playbackHistory.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val playbackState by vm.playbackState.collectAsStateWithLifecycle()
    val discLoadState by vm.discLoadState.collectAsStateWithLifecycle()
    val sortOption by vm.sortOption.collectAsStateWithLifecycle()
    val deviceCodecs by vm.deviceCodecs.collectAsStateWithLifecycle()

    // Android Storage Access Framework launchers (no broad storage permissions required).
    val openDiscImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.openDiscImage(it) } }

    val openMediaFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.openMediaFile(it) } }

    val openDiscFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { vm.openDiscFolder(it) } }

    val isTopLevel = currentScreen in setOf(AppScreen.HOME, AppScreen.LIBRARY, AppScreen.FORMATS, AppScreen.SETTINGS)

    if (!isTopLevel) {
        BackHandler { vm.navigateBack() }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        if (!isTopLevel) {
            when (currentScreen) {
                AppScreen.DISC_BROWSER -> DiscBrowserScreen(
                    loadState = discLoadState,
                    sortOption = sortOption,
                    onSortChange = vm::setSortOption,
                    onBack = { vm.navigateBack() },
                    onPlayTrack = vm::playTrack,
                    onPlayEntry = vm::playEntry
                )
                AppScreen.VIDEO_PLAYER -> VideoPlayerScreen(
                    exoPlayer = vm.exoPlayer,
                    state = playbackState,
                    onBack = { vm.navigateBack() },
                    onTogglePlayPause = vm::togglePlayPause,
                    onStop = vm::stopPlayback,
                    onSeek = vm::seekTo,
                    onPrevious = vm::skipPrevious,
                    onNext = vm::skipNext,
                    onSelectAudio = vm::selectAudioTrack,
                    onSelectSubtitle = vm::selectSubtitleTrack,
                    onAspectRatioChange = vm::setAspectRatio,
                    onSpeedChange = vm::setPlaybackSpeed,
                    onDismissError = vm::dismissPlaybackError
                )
                AppScreen.AUDIO_PLAYER -> AudioPlayerScreen(
                    state = playbackState,
                    onBack = { vm.navigateBack() },
                    onTogglePlayPause = vm::togglePlayPause,
                    onPrevious = vm::skipPrevious,
                    onNext = vm::skipNext,
                    onSeek = vm::seekTo,
                    onToggleShuffle = vm::toggleShuffle,
                    onCycleRepeat = vm::cycleRepeatMode,
                    onVolumeChange = vm::setVolume,
                    onJumpToIndex = vm::jumpToQueueIndex,
                    onDismissError = vm::dismissPlaybackError
                )
                else -> Unit
            }
        } else {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                            TOP_DESTINATIONS.forEach { dest ->
                                val selected = currentScreen == dest.screen
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { vm.navigateTo(dest.screen, resetRoot = true) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) }
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    if (useRail) {
                        NavigationRail {
                            TOP_DESTINATIONS.forEach { dest ->
                                val selected = currentScreen == dest.screen
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { vm.navigateTo(dest.screen, resetRoot = true) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) }
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                        when (currentScreen) {
                            AppScreen.HOME -> HomeScreen(
                                recentMedia = recentMedia,
                                playbackState = playbackState,
                                onOpenDiscImage = {
                                    openDiscImageLauncher.launch(arrayOf("*/*"))
                                },
                                onOpenDiscFolder = {
                                    openDiscFolderLauncher.launch(null)
                                },
                                onOpenMediaFile = {
                                    openMediaFileLauncher.launch(arrayOf("video/*", "audio/*", "*/*"))
                                },
                                onReopenRecent = vm::reopenRecent,
                                onOpenLibrary = { vm.navigateTo(AppScreen.LIBRARY, resetRoot = true) },
                                onOpenFormats = { vm.navigateTo(AppScreen.FORMATS, resetRoot = true) },
                                onResumeActivePlayer = vm::resumeActivePlayer,
                                onTogglePlayPause = vm::togglePlayPause
                            )
                            AppScreen.LIBRARY -> LibraryScreen(
                                recentMedia = recentMedia,
                                playbackHistory = playbackHistory,
                                onReopenRecent = vm::reopenRecent,
                                onRemoveRecent = vm::removeRecent,
                                onClearRecent = vm::clearRecentMedia,
                                onRemoveHistory = vm::removeHistory,
                                onClearHistory = vm::clearPlaybackHistory
                            )
                            AppScreen.FORMATS -> SupportedFormatsScreen(
                                deviceCodecs = deviceCodecs
                            )
                            AppScreen.SETTINGS -> SettingsScreen(
                                settings = settings,
                                onThemeModeChange = vm::setThemeMode,
                                onHardwareDecodingChange = vm::setHardwareDecoding,
                                onSoftwareFallbackChange = vm::setSoftwareFallback,
                                onAspectRatioChange = vm::setDefaultAspectRatio,
                                onSubtitlesEnabledChange = vm::setSubtitlesEnabled,
                                onResumePlaybackChange = vm::setResumePlayback,
                                onPlaybackSpeedChange = vm::setDefaultPlaybackSpeed,
                                onClearHistory = vm::clearPlaybackHistory,
                                onClearRecent = vm::clearRecentMedia
                            )
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}
