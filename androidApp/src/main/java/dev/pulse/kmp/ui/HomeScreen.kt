package dev.pulse.kmp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    vm: AppViewModel,
    goScanner: () -> Unit,
    goPlaylists: () -> Unit,
    goSettings: () -> Unit,
    openPlayer: () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    // Only current/playing: position ticks must not recompose the list.
    val playback by vm.currentPlaying.collectAsStateWithLifecycle()
    val updateHint by vm.updateHint.collectAsStateWithLifecycle()
    val scanState by vm.scanState.collectAsStateWithLifecycle()
    val isPlayingNow by vm.isPlayingNow.collectAsStateWithLifecycle()

    var query by rememberSaveable { mutableStateOf("") }
    var favOnly by rememberSaveable { mutableStateOf(false) }
    // Debounce the expensive filter+sort; the text field stays instant.
    var debouncedQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) {
        kotlinx.coroutines.delay(150L)
        debouncedQuery = query
    }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    var confirmClearLibrary by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showHomeMenu by remember { mutableStateOf(false) }

    val sortKey = settings.librarySortKey
    val sortDir = settings.librarySortDir

    // Precomputed index: keystrokes scan folded haystacks and reuse
    // cached sort orders instead of re-folding/re-sorting per query.
    val trackIndex = remember(tracks) { dev.pulse.kmp.data.TrackIndex(tracks) }
    val visible = remember(trackIndex, debouncedQuery, favOnly, sortKey, sortDir) {
        trackIndex.visible(debouncedQuery, favOnly, sortKey, sortDir)
    }
    val recent = remember(tracks) {
        val stamped = tracks.filter { it.addedAt > 0 }
        if (stamped.size < 4) emptyList()
        else stamped.sortedByDescending { it.addedAt }.take(8)
    }

    // One scrolling list: the header block (title, actions, search, recent)
    // scrolls away with the tracks so the visible list grows; scrolling
    // back up brings it back. Only the slim count/sort row sticks
    // (docs/DECISIONS.md (ae)).
    LazyColumn(
        // Keyboard must not cover the last rows while searching.
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
    ) {
        item(key = "header-title") {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(vm.t("musicLibrary"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(vm.t("exploreYourMusic"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                PulseIconButton(onClick = { goSettings() }) { Icon(Icons.Filled.Settings, contentDescription = vm.t("settings")) }
                Box {
                    PulseIconButton(onClick = { showHomeMenu = true }) { Icon(Icons.Filled.MoreHoriz, contentDescription = vm.t("menu")) }
                    DropdownMenu(
                        expanded = showHomeMenu,
                        onDismissRequest = { haptics.tap(); showHomeMenu = false },
                        containerColor = pulsePalette.elevated,
                    ) {
                        PulseDropdownMenuItem(
                            text = { Text(vm.t("rescan"), color = pulsePalette.text) },
                            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null, tint = pulsePalette.textSecondary) },
                            onClick = { showHomeMenu = false; vm.autoScan(force = true) },
                        )
                        PulseDropdownMenuItem(
                            text = { Text(vm.t("sortBy"), color = pulsePalette.text) },
                            leadingIcon = { Icon(Icons.Filled.Sort, contentDescription = null, tint = pulsePalette.textSecondary) },
                            onClick = { showHomeMenu = false; showSort = true },
                        )
                        PulseDropdownMenuItem(
                            text = { Text(vm.t("clearLibrary"), color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { showHomeMenu = false; confirmClearLibrary = true },
                        )
                    }
                }
            }
        }

        if (updateHint != null) {
            item(key = "header-update") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        vm.t("updateHint", "v$updateHint"),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    PulseTextButton(onClick = { vm.checkForUpdateNow() }) { Text(vm.t("downloadUpdate")) }
                    PulseIconButton(onClick = { vm.dismissUpdateHint() }) {
                        Icon(Icons.Filled.Close, contentDescription = vm.t("dismiss"))
                    }
                }
            }
        }

        item(key = "header-actions") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PulseButton(onClick = { goScanner() }, modifier = Modifier.weight(1f)) { Text(vm.t("scanMusic")) }
                PulseOutlinedButton(onClick = { goPlaylists() }, modifier = Modifier.weight(1f)) { Text(vm.t("playlist")) }
            }
        }

        item(key = "header-search") {
            Column {
                Spacer(Modifier.height(12.dp))
                PulseTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = vm.t("searchHint"),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    showClear = true,
                    clearLabel = vm.t("clear"),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }

        if (query.isBlank() && !favOnly && recent.isNotEmpty()) {
            item(key = "header-recent-title") {
                Text(
                    vm.t("recentlyAdded"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
                )
            }
            item(key = "header-recent") {
                LazyRow(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(recent, key = { it.id }) { tr ->
                        val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        Column(
                            Modifier
                                .width(112.dp)
                                .pressScale(interaction, pressedScale = 0.97f)
                                .pulseClickable(interactionSource = interaction, indication = null) {
                                    vm.playTrack(tr, recent); openPlayer()
                                }
                                .padding(8.dp),
                        ) {
                            ArtworkImage(tr.playableUri, 88, cornerRadius = PulseTokens.RadiusArt)
                            Text(tr.displayTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (query.isBlank()) "${visible.size}" else "${vm.t("results")} · ${visible.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PulseIconButton(kind = HapticPolicy.toggleKind(!favOnly), onClick = { favOnly = !favOnly }) {
                    Icon(
                        if (favOnly) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = vm.t("favorites"),
                        tint = if (favOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PulseTextButton(onClick = { showSort = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(vm.t("sort" + sortKey.replaceFirstChar { it.uppercase() }))
                    Text(if (sortDir == "asc") " ↑" else " ↓")
                }
            }
        }

        when {
            tracks.isEmpty() && scanState is ScanState.Scanning -> item(key = "scanning-library") {
                // First scan in flight: loading, not an empty library.
                Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        androidx.compose.material3.CircularProgressIndicator(
                            color = pulsePalette.textSecondary,
                            trackColor = pulsePalette.sliderTrack,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(vm.t("scanning"), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            tracks.isEmpty() -> item(key = "empty-library") {
                Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(vm.t("emptyLibrary"), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        Text(vm.t("emptyLibraryHint"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        PulseButton(onClick = { goScanner() }) { Text(vm.t("scanMusic")) }
                    }
                }
            }
            visible.isEmpty() -> item(key = "no-results") {
                Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (favOnly && query.isBlank()) {
                            Text(vm.t("favoritesEmpty"), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                vm.t("favoritesEmptyHint"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(vm.t("noResults"), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (query.isBlank()) vm.t("tryOtherKeywords") else vm.t("noResultsFor", query.trim()),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            else -> items(visible, key = { it.id }) { tr ->
                TrackRow(
                    track = tr,
                    isCurrent = playback.first == tr.id,
                    isPlaying = isPlayingNow && playback.first == tr.id,
                    menuLabel = vm.t("menu"),
                    // Removal slides/fades instead of the list jumping (flash).
                    modifier = Modifier.animateItem(),
                    onClick = { vm.playTrack(tr, visible); openPlayer() },
                    onMenu = { menuTrack = tr },
                )
            }
        }
    }

    if (showSort) {
        PulseSortDialog(
            vm = vm,
            title = vm.t("sortBy"),
            options = SortTracks.KEYS.map { it to vm.t("sort" + it.replaceFirstChar { c -> c.uppercase() }) },
            selectedKey = sortKey,
            ascending = sortDir == "asc",
            showDirectionButtons = true,
            onSelect = { key ->
                if (key == sortKey) {
                    vm.updateSettings { it.copy(librarySortDir = if (sortDir == "asc") "desc" else "asc") }
                } else {
                    vm.updateSettings { it.copy(librarySortKey = key, librarySortDir = SortTracks.defaultDir(key)) }
                }
                showSort = false
            },
            onDirection = { asc ->
                vm.updateSettings { it.copy(librarySortDir = if (asc) "asc" else "desc") }
            },
            onDismiss = { showSort = false },
        )
    }

    menuTrack?.let { tr ->
        androidx.compose.runtime.key(tr.id) { TrackMenuHost(vm = vm, track = tr, playlistId = null, onDismiss = { menuTrack = null }) }
    }

    if (confirmClearLibrary) {
        AlertDialog(
            onDismissRequest = { haptics.tap(); confirmClearLibrary = false },
            title = { Text(vm.t("clearLibrary")) },
            text = { Text(vm.t("clearLibraryConfirm")) },
            confirmButton = {
                PulseTextButton(kind = HapticKind.REJECT, onClick = { vm.clearLibrary(); confirmClearLibrary = false; vm.showToast(vm.t("libraryCleared")) }) {
                    Text(vm.t("delete"))
                }
            },
            dismissButton = { PulseTextButton(onClick = { confirmClearLibrary = false }) { Text(vm.t("cancel")) } },
        )
    }
}
