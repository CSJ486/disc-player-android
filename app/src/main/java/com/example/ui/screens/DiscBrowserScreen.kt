package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.disc.DiscEntry
import com.example.disc.DiscLoadState
import com.example.disc.DiscParseResult
import com.example.disc.DiscSortOption
import com.example.disc.DiscTrack
import com.example.disc.StreamKind
import com.example.storage.FormatUtils
import com.example.ui.components.DiscFormatBadge
import com.example.ui.components.EmptyStateView
import com.example.ui.components.NoticeBanner
import com.example.ui.components.discTypeAccent
import com.example.ui.components.discTypeIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscBrowserScreen(
    loadState: DiscLoadState,
    sortOption: DiscSortOption,
    onSortChange: (DiscSortOption) -> Unit,
    onBack: () -> Unit,
    onPlayTrack: (DiscParseResult, Int) -> Unit,
    onPlayEntry: (DiscParseResult, DiscEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    val title = when (loadState) {
                        is DiscLoadState.Loaded -> loadState.disc.discName
                        is DiscLoadState.Loading -> "Inspecting Disc"
                        is DiscLoadState.Error -> loadState.title
                        DiscLoadState.Idle -> "Disc Browser"
                    }
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("browser_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (selectedTab == 1 && loadState is DiscLoadState.Loaded) {
                        Box {
                            IconButton(onClick = { sortMenuExpanded = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.cd_sort_entries))
                            }
                            DropdownMenu(expanded = sortMenuExpanded, onDismissRequest = { sortMenuExpanded = false }) {
                                DiscSortOption.entries.forEach { opt ->
                                    DropdownMenuItem(
                                        text = { Text("Sort by ${opt.label}") },
                                        onClick = {
                                            onSortChange(opt)
                                            sortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        when (loadState) {
            is DiscLoadState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        CircularProgressIndicator()
                        Text(loadState.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            is DiscLoadState.Error -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(loadState.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
                            Text(loadState.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            is DiscLoadState.Idle -> {
                Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    EmptyStateView(
                        icon = Icons.Filled.Folder,
                        title = "No disc loaded",
                        subtitle = "Return home to select a disc image, folder, or media file."
                    )
                }
            }
            is DiscLoadState.Loaded -> {
                val disc = loadState.disc
                var selectedArea by remember(disc.sourceUri) { mutableStateOf<String?>(null) }
                val filteredIndexedTracks = remember(disc.tracks, selectedArea) {
                    disc.tracks.mapIndexedNotNull { idx, track ->
                        if (selectedArea == null || track.groupOrArea == selectedArea) idx to track else null
                    }
                }
                val sortedEntries = remember(disc.entries, sortOption) {
                    when (sortOption) {
                        DiscSortOption.NAME -> disc.entries.sortedWith(compareByDescending<DiscEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
                        DiscSortOption.TYPE -> disc.entries.sortedWith(compareByDescending<DiscEntry> { it.isDirectory }.thenBy { FormatUtils.fileExtension(it.name) })
                        DiscSortOption.SIZE -> disc.entries.sortedWith(compareByDescending<DiscEntry> { it.isDirectory }.thenByDescending { it.sizeBytes })
                        DiscSortOption.DATE -> disc.entries.sortedWith(compareByDescending<DiscEntry> { it.isDirectory }.thenByDescending { it.lastModifiedMs })
                    }
                }

                Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    // Disc Header Summary
                    val accent = discTypeAccent(disc.discType)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = discTypeIcon(disc.discType),
                                    contentDescription = disc.discType.displayName,
                                    tint = accent,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    DiscFormatBadge(disc.discType)
                                    if (disc.isDrmProtected) {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = "Protected content",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "${disc.imageFormat.displayName} • ${disc.filesystem.displayName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Size: ${FormatUtils.formatFileSize(disc.totalSizeBytes)} • ${disc.tracks.size} playable title(s)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Tabs
                    PrimaryTabRow(selectedTabIndex = selectedTab) {
                        Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Titles (${disc.tracks.size})") })
                        Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Files (${disc.entries.size})") })
                        Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Info") })
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (disc.isDrmProtected && disc.protectionMessage != null) {
                            item {
                                NoticeBanner(text = disc.protectionMessage, isWarning = true)
                            }
                        }
                        items(disc.limitations) { note ->
                            NoticeBanner(text = note, isWarning = note.contains("DRM", true) || note.contains("CSS", true) || note.contains("AACS", true))
                        }

                        when (selectedTab) {
                            0 -> {
                                if (disc.availableGroupsOrAreas.isNotEmpty()) {
                                    item {
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            item {
                                                FilterChip(
                                                    selected = selectedArea == null,
                                                    onClick = { selectedArea = null },
                                                    label = { Text("All (${disc.tracks.size})") },
                                                    modifier = Modifier.testTag("area_chip_all")
                                                )
                                            }
                                            items(disc.availableGroupsOrAreas) { area ->
                                                val count = disc.tracks.count { it.groupOrArea == area }
                                                FilterChip(
                                                    selected = selectedArea == area,
                                                    onClick = { selectedArea = area },
                                                    label = { Text("$area ($count)") },
                                                    modifier = Modifier.testTag("area_chip_${area.lowercase().replace(" ", "_")}")
                                                )
                                            }
                                        }
                                    }
                                }
                                if (filteredIndexedTracks.isEmpty()) {
                                    item {
                                        EmptyStateView(
                                            icon = Icons.Filled.VideoFile,
                                            title = "No playable titles found",
                                            subtitle = if (selectedArea != null) "No tracks match the selected group or audio area." else "Inspect the Files tab to browse raw directory contents."
                                        )
                                    }
                                } else {
                                    items(filteredIndexedTracks, key = { (origIdx, t) -> "${origIdx}_${t.number}_${t.title}" }) { (origIdx, track) ->
                                        TrackCard(track = track, enabled = !disc.isDrmProtected) {
                                            onPlayTrack(disc, origIdx)
                                        }
                                    }
                                }
                            }
                            1 -> {
                                if (sortedEntries.isEmpty()) {
                                    item {
                                        EmptyStateView(
                                            icon = Icons.Filled.Folder,
                                            title = "No directory entries",
                                            subtitle = "No filesystem directory records were reported for this source."
                                        )
                                    }
                                } else {
                                    items(sortedEntries) { entry ->
                                        FileEntryRow(entry = entry, onClick = {
                                            if (entry.isPlayableMedia) onPlayEntry(disc, entry)
                                        })
                                    }
                                }
                            }
                            2 -> {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Disc Metadata", style = MaterialTheme.typography.titleMedium)
                                            MetaRow("Disc Name", disc.discName)
                                            MetaRow("Disc Type", disc.discType.displayName)
                                            MetaRow("Image Format", disc.imageFormat.displayName)
                                            MetaRow("Filesystem", disc.filesystem.displayName)
                                            MetaRow("Sector Size", "${disc.sectorSize} bytes")
                                            if (disc.volumeId.isNotBlank()) MetaRow("Volume ID", disc.volumeId)
                                            if (disc.systemId.isNotBlank()) MetaRow("System ID", disc.systemId)
                                            if (disc.publisherId.isNotBlank()) MetaRow("Publisher", disc.publisherId)
                                            disc.metadataPairs.forEach { (k, v) -> MetaRow(k, v) }
                                        }
                                    }
                                }
                                if (disc.streams.isNotEmpty()) {
                                    item {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text("Detected Elementary Streams", style = MaterialTheme.typography.titleMedium)
                                                disc.streams.forEach { st ->
                                                    val tag = when (st.kind) {
                                                        StreamKind.VIDEO -> "VIDEO"
                                                        StreamKind.AUDIO -> "AUDIO"
                                                        StreamKind.SUBTITLE -> "SUB"
                                                    }
                                                    MetaRow(
                                                        label = "$tag #${st.index + 1}",
                                                        value = buildString {
                                                            append(st.codec)
                                                            if (st.language != "und") append(" (${st.language.uppercase()})")
                                                            if (st.details.isNotBlank()) append(" • ${st.details}")
                                                            if (st.pid != null) append(" [PID 0x${st.pid.toString(16).uppercase()}]")
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackCard(
    track: DiscTrack,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onClick() }
            .testTag("track_card_${track.number}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = track.number.toString().padStart(2, '0'),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = buildString {
                    if (track.groupOrArea.isNotBlank()) append("${track.groupOrArea} • ")
                    if (track.performer.isNotBlank()) append("${track.performer} • ")
                    if (track.durationMs > 0) append("${FormatUtils.formatDuration(track.durationMs)} • ")
                    if (track.sizeBytes > 0) append(FormatUtils.formatFileSize(track.sizeBytes))
                    if (track.chapters.isNotEmpty()) append(" • ${track.chapters.size} ch")
                }
                if (sub.isNotBlank()) {
                    Text(
                        text = sub.trim(' ', '•'),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (track.metadataNote.isNotBlank()) {
                    Text(
                        text = track.metadataNote,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                imageVector = if (enabled) Icons.Filled.PlayArrow else Icons.Filled.Lock,
                contentDescription = if (enabled) stringResource(R.string.action_play) else "Protected",
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun FileEntryRow(entry: DiscEntry, onClick: () -> Unit) {
    val icon = when {
        entry.isDirectory -> Icons.Filled.Folder
        entry.isAudio -> Icons.Filled.AudioFile
        entry.isPlayableMedia -> Icons.Filled.VideoFile
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = entry.isPlayableMedia) { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.secondary
                else if (entry.isPlayableMedia) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = entry.relativePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!entry.isDirectory) {
                Text(
                    text = FormatUtils.formatFileSize(entry.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun MetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(120.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}
