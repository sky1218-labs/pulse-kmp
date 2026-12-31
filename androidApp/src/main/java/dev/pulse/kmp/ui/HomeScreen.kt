package dev.pulse.kmp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackIndex
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    viewModel: AppViewModel,
    onNavigateToScanner: () -> Unit,
    onNavigateToPlaylists: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // Only current/playing: position ticks must not recompose the list.
    val currentPlayback by viewModel.currentPlaying.collectAsStateWithLifecycle()
    val updateHint by viewModel.updateHint.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val isPlayingNow by viewModel.isPlayingNow.collectAsStateWithLifecycle()

    var query by rememberSaveable { mutableStateOf("") }
    var isFavoritesOnly by rememberSaveable { mutableStateOf(false) }
    // Debounced so typing stays instant while filter+sort lags behind.
    var debouncedQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) {
        delay(SEARCH_DEBOUNCE_MS)
        debouncedQuery = query
    }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    var isClearLibraryConfirmationVisible by remember { mutableStateOf(false) }
    var isSortDialogVisible by remember { mutableStateOf(false) }
    var isHomeMenuVisible by remember { mutableStateOf(false) }

    val sortKey = settings.librarySortKey
    val sortDirection = settings.librarySortDir

    // Precomputed index avoids re-folding/re-sorting on every keystroke.
    val trackIndex = remember(tracks) { TrackIndex(tracks) }
    val visibleTracks = remember(trackIndex, debouncedQuery, isFavoritesOnly, sortKey, sortDirection) {
        trackIndex.visible(debouncedQuery, isFavoritesOnly, sortKey, sortDirection)
    }
    val recentTracks = remember(tracks) {
        val stamped = tracks.filter { it.addedAt > 0 }
        if (stamped.size < 4) emptyList()
        else stamped.sortedByDescending { it.addedAt }.take(8)
    }

    // Header scrolls away with the tracks; only the count/sort row sticks
    // (docs/DECISIONS.md (ae)).
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
    ) {
        item(key = "header-title") {
            Row(
                Modifier.fillMaxWidth().padding(PulseTokens.Space4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(viewModel.translate("musicLibrary"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(viewModel.translate("exploreYourMusic"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                PulseIconButton(onClick = { onNavigateToSettings() }, modifier = Modifier.testTag("home_settings")) { Icon(Icons.Filled.Settings, contentDescription = viewModel.translate("settings")) }
                Box {
                    PulseIconButton(onClick = { isHomeMenuVisible = true }) { Icon(Icons.Filled.MoreHoriz, contentDescription = viewModel.translate("menu")) }
                    DropdownMenu(
                        expanded = isHomeMenuVisible,
                        onDismissRequest = { haptics.tap(); isHomeMenuVisible = false },
                        containerColor = pulsePalette.elevated,
                    ) {
                        PulseDropdownMenuItem(
                            text = { Text(viewModel.translate("rescan"), color = pulsePalette.text) },
                            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null, tint = pulsePalette.textSecondary) },
                            onClick = { isHomeMenuVisible = false; viewModel.autoScan(force = true) },
                        )
                        PulseDropdownMenuItem(
                            text = { Text(viewModel.translate("sortBy"), color = pulsePalette.text) },
                            leadingIcon = { Icon(Icons.Filled.Sort, contentDescription = null, tint = pulsePalette.textSecondary) },
                            onClick = { isHomeMenuVisible = false; isSortDialogVisible = true },
                        )
                        PulseDropdownMenuItem(
                            text = { Text(viewModel.translate("clearLibrary"), color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { isHomeMenuVisible = false; isClearLibraryConfirmationVisible = true },
                        )
                    }
                }
            }
        }

        if (updateHint != null) {
            item(key = "header-update") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4).padding(bottom = PulseTokens.Space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(PulseTokens.Space2))
                    Text(
                        viewModel.translate("updateHint", "v$updateHint"),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    PulseTextButton(onClick = { viewModel.checkForUpdateNow() }) { Text(viewModel.translate("downloadUpdate")) }
                    PulseIconButton(onClick = { viewModel.dismissUpdateHint() }) {
                        Icon(Icons.Filled.Close, contentDescription = viewModel.translate("dismiss"))
                    }
                }
            }
        }

        item(key = "header-actions") {
            Row(Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                PulseButton(onClick = { onNavigateToScanner() }, modifier = Modifier.weight(1f)) { Text(viewModel.translate("scanMusic")) }
                PulseOutlinedButton(onClick = { onNavigateToPlaylists() }, modifier = Modifier.weight(1f).testTag("home_playlists")) { Text(viewModel.translate("playlist")) }
            }
        }

        item(key = "header-search") {
            Column {
                Spacer(Modifier.height(PulseTokens.Space3))
                PulseTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = viewModel.translate("searchHint"),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    showClear = true,
                    clearLabel = viewModel.translate("clear"),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4),
                )
            }
        }

        if (debouncedQuery.isBlank() && !isFavoritesOnly && recentTracks.isNotEmpty()) {
            item(key = "header-recent-title") {
                Text(
                    viewModel.translate("recentlyAdded"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = PulseTokens.Space4, top = PulseTokens.Space4, bottom = PulseTokens.Space2),
                )
            }
            item(key = "header-recent") {
                LazyRow(
                    Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space2),
                    horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space1),
                ) {
                    items(recentTracks, key = { it.id }) { track ->
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            Modifier
                                .width(112.dp)
                                .pressScale(interaction, pressedScale = 0.97f)
                                .pulseClickable(interactionSource = interaction, indication = null) {
                                    viewModel.playTrack(track, recentTracks); onOpenPlayer()
                                }
                                .padding(PulseTokens.Space2),
                        ) {
                            ArtworkImage(track.playableUri, PulseTokens.RecentArtSize.value.toInt(), cornerRadius = PulseTokens.RadiusArt)
                            Text(track.displayTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        stickyHeader(key = "header-sort") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(pulsePalette.bg)
                    .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (debouncedQuery.isBlank()) "${visibleTracks.size}" else "${viewModel.translate("results")} · ${visibleTracks.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PulseIconButton(kind = HapticPolicy.kindForToggleState(!isFavoritesOnly), onClick = { isFavoritesOnly = !isFavoritesOnly }, modifier = Modifier.testTag("home_favorites")) {
                    Icon(
                        if (isFavoritesOnly) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = viewModel.translate("favorites"),
                        tint = if (isFavoritesOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PulseTextButton(onClick = { isSortDialogVisible = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = null)
                    Spacer(Modifier.width(PulseTokens.Space1))
                    Text(viewModel.translate("sort" + sortKey.replaceFirstChar { it.uppercase() }))
                    Text(if (sortDirection == "asc") " ↑" else " ↓")
                }
            }
        }

        when {
            tracks.isEmpty() && scanState is ScanState.Scanning -> item(key = "scanning-library") {
                // First scan in flight is loading, not an empty library.
                HomeEmptyState {
                    CircularProgressIndicator(
                        color = pulsePalette.textSecondary,
                        trackColor = pulsePalette.sliderTrack,
                    )
                    Spacer(Modifier.height(PulseTokens.Space4))
                    Text(viewModel.translate("scanning"), style = MaterialTheme.typography.titleLarge)
                }
            }
            tracks.isEmpty() -> item(key = "empty-library") {
                HomeEmptyState {
                    Text(viewModel.translate("emptyLibrary"), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(PulseTokens.Space2))
                    Text(viewModel.translate("emptyLibraryHint"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(PulseTokens.Space4))
                    PulseButton(onClick = { onNavigateToScanner() }) { Text(viewModel.translate("scanMusic")) }
                }
            }
            visibleTracks.isEmpty() -> item(key = "no-results") {
                HomeEmptyState {
                    if (isFavoritesOnly && debouncedQuery.isBlank()) {
                        Text(viewModel.translate("favoritesEmpty"), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(PulseTokens.Space2))
                        Text(
                            viewModel.translate("favoritesEmptyHint"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(viewModel.translate("noResults"), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(PulseTokens.Space2))
                        Text(
                            if (debouncedQuery.isBlank()) viewModel.translate("tryOtherKeywords") else viewModel.translate("noResultsFor", debouncedQuery.trim()),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            else -> items(visibleTracks, key = { it.id }) { track ->
                TrackRow(
                    track = track,
                    isCurrent = currentPlayback.first == track.id,
                    isPlaying = isPlayingNow && currentPlayback.first == track.id,
                    menuLabel = viewModel.translate("menu"),
                    nowPlayingLabel = viewModel.translate("nowPlaying"),
                    modifier = Modifier.animateItem(),
                    onClick = { viewModel.playTrack(track, visibleTracks); onOpenPlayer() },
                    onMenu = { menuTrack = track },
                )
            }
        }
    }

    if (isSortDialogVisible) {
        PulseSortDialog(
            viewModel = viewModel,
            title = viewModel.translate("sortBy"),
            options = SortTracks.KEYS.map { it to viewModel.translate("sort" + it.replaceFirstChar { c -> c.uppercase() }) },
            selectedKey = sortKey,
            isAscending = sortDirection == "asc",
            shouldShowDirectionButtons = true,
            onSelect = { key ->
                if (key == sortKey) {
                    viewModel.updateSettings { it.copy(librarySortDir = if (sortDirection == "asc") "desc" else "asc") }
                } else {
                    viewModel.updateSettings { it.copy(librarySortKey = key, librarySortDir = SortTracks.defaultDirection(key)) }
                }
                isSortDialogVisible = false
            },
            onDirection = { isAscending ->
                viewModel.updateSettings { it.copy(librarySortDir = if (isAscending) "asc" else "desc") }
            },
            onDismiss = { isSortDialogVisible = false },
        )
    }

    menuTrack?.let { track ->
        key(track.id) { TrackMenuHost(viewModel = viewModel, track = track, playlistId = null, onDismiss = { menuTrack = null }) }
    }

    if (isClearLibraryConfirmationVisible) {
        AlertDialog(
            onDismissRequest = { haptics.tap(); isClearLibraryConfirmationVisible = false },
            title = { Text(viewModel.translate("clearLibrary")) },
            text = { Text(viewModel.translate("clearLibraryConfirm")) },
            confirmButton = {
                PulseTextButton(kind = HapticKind.REJECT, onClick = { viewModel.clearLibrary(); isClearLibraryConfirmationVisible = false; viewModel.showToast(viewModel.translate("libraryCleared")) }) {
                    Text(viewModel.translate("delete"))
                }
            },
            dismissButton = { PulseTextButton(onClick = { isClearLibraryConfirmationVisible = false }) { Text(viewModel.translate("cancel")) } },
        )
    }
}

private const val SEARCH_DEBOUNCE_MS = 150L

@Composable
private fun HomeEmptyState(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}
