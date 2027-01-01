package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.AspectRatioMode
import com.example.data.PlayerSettings
import com.example.data.ThemeMode

@Composable
fun SettingsScreen(
    settings: PlayerSettings,
    onThemeModeChange: (ThemeMode) -> Unit,
    onHardwareDecodingChange: (Boolean) -> Unit,
    onSoftwareFallbackChange: (Boolean) -> Unit,
    onAspectRatioChange: (AspectRatioMode) -> Unit,
    onSubtitlesEnabledChange: (Boolean) -> Unit,
    onResumePlaybackChange: (Boolean) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onClearHistory: () -> Unit,
    onClearRecent: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAboutDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }

        // Appearance
        item {
            SettingsCard(title = "Appearance") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }
        }

        // Decoding & Playback
        item {
            SettingsCard(title = "Decoding & Playback") {
                SwitchRow(
                    title = "Hardware Decoding",
                    subtitle = "Prefer platform MediaCodec hardware acceleration when available",
                    checked = settings.hardwareDecoding,
                    onCheckedChange = onHardwareDecodingChange
                )
                SwitchRow(
                    title = "Software Decoder Fallback",
                    subtitle = "Fall back to software decoders if hardware init fails",
                    checked = settings.softwareFallback,
                    onCheckedChange = onSoftwareFallbackChange
                )
                SwitchRow(
                    title = "Resume Playback",
                    subtitle = "Restore saved video positions locally using Room",
                    checked = settings.resumePlayback,
                    onCheckedChange = onResumePlaybackChange
                )
                SwitchRow(
                    title = "Enable Subtitles by Default",
                    subtitle = "Display embedded text/subtitle tracks automatically",
                    checked = settings.subtitlesEnabled,
                    onCheckedChange = onSubtitlesEnabledChange
                )
            }
        }

        // Aspect Ratio & Default Speed
        item {
            SettingsCard(title = "Default Aspect Ratio") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(AspectRatioMode.FIT, AspectRatioMode.FILL, AspectRatioMode.ZOOM, AspectRatioMode.RATIO_16_9).forEach { mode ->
                        FilterChip(
                            selected = settings.defaultAspectRatio == mode,
                            onClick = { onAspectRatioChange(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }
        }

        item {
            SettingsCard(title = "Default Playback Speed") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                        FilterChip(
                            selected = settings.defaultPlaybackSpeed == speed,
                            onClick = { onPlaybackSpeedChange(speed) },
                            label = { Text("${speed}x") }
                        )
                    }
                }
            }
        }

        // Data Management
        item {
            SettingsCard(title = "Local Storage & History") {
                ActionRow("Clear Recent Media", "Remove saved recent disc entries") {
                    confirmAction = "recent"
                }
                ActionRow("Clear Playback History", "Delete local play log and resume positions") {
                    confirmAction = "history"
                }
            }
        }

        // About & Licenses
        item {
            SettingsCard(title = "About") {
                ActionRow("About Disc Player", "Version ${BuildConfig.VERSION_NAME} • Offline local engine") {
                    showAboutDialog = true
                }
                ActionRow("Open-Source Licenses", "Apache 2.0 & AndroidX third-party notices") {
                    showLicensesDialog = true
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }

    if (confirmAction != null) {
        val isRecent = confirmAction == "recent"
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text(if (isRecent) "Clear Recent Media?" else "Clear Playback History?") },
            text = {
                Text(
                    if (isRecent) "All recent disc entries will be removed from this device."
                    else "Your local playback log and saved resume positions will be cleared."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (isRecent) onClearRecent() else onClearHistory()
                    confirmAction = null
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }) { Text("Cancel") }
            }
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("Disc Player for Android") },
            text = {
                Text(
                    "Version ${BuildConfig.VERSION_NAME}\n\n" +
                        "Offline optical disc image, folder, and multimedia player powered by AndroidX Media3, Room, DataStore, and Storage Access Framework.\n\n" +
                        "No internet connection required for local media playback. No DRM circumvention is included."
                )
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) { Text("Close") }
            }
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Open-Source Licenses") },
            text = {
                Text(
                    "• AndroidX Media3 (ExoPlayer, UI, Session, Common) — Apache License 2.0\n" +
                        "• Jetpack Compose & Material 3 — Apache License 2.0\n" +
                        "• AndroidX Room & DataStore — Apache License 2.0\n" +
                        "• AndroidX DocumentFile & Lifecycle — Apache License 2.0\n" +
                        "• Kotlin Coroutines — Apache License 2.0\n" +
                        "• Google Fonts: Space Grotesk, Inter, JetBrains Mono — SIL Open Font License 1.1\n\n" +
                        "See THIRD_PARTY_LICENSES.md in the project repository for full notices."
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 8.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
