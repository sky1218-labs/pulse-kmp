package dev.pulse.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.window.Dialog
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.Track

@Composable
fun PlaylistsScreen(vm: AppViewModel, goBack: () -> Unit, openPlaylist: (String) -> Unit, openFavorites: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var showSort by remember { mutableStateOf(false) }
    val sortKey = settings.playlistSortKey
    val sortDir = settings.playlistSortDir
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Playlist?>(null) }
    var renameText by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<Playlist?>(null) }
    var menu by remember { mutableStateOf<Playlist?>(null) }

    val visible = remember(playlists, query, sortKey, sortDir) {
        val filtered = if (query.isBlank()) playlists
            else playlists.filter { dev.pulse.kmp.data.TrackSearch.matchesName(it.name, query) }
        dev.pulse.kmp.data.PlaylistSort.sort(filtered, sortKey, sortDir)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PulseIconButton(onClick = { goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
                Text(vm.t("playlist"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            PulseTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = vm.t("searchHint"),
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                showClear = true,
                clearLabel = vm.t("clear"),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    vm.t("playlistsCount", playlists.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PulseTextButton(onClick = { showSort = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = null)
                    Spacer(Modifier.padding(4.dp))
                    Text(vm.t("playlistSort" + sortKey.replaceFirstChar { it.uppercase() }))
                    Text(if (sortDir == "asc") " ↑" else " ↓")
                }
            }
            // Cover = first track artwork. Pinned Favorites card is always first.
            val byId = remember(tracks) { tracks.associateBy { it.id } }
            val favCount = remember(tracks) {
                dev.pulse.kmp.data.Favorites.favoriteTracks(tracks).size
            }
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = PulseTokens.Space4,
                    end = PulseTokens.Space4,
                    top = PulseTokens.Space2,
                    bottom = PulseTokens.FabClearance,
                ),
                horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3),
                verticalArrangement = Arrangement.spacedBy(PulseTokens.Space4),
            ) {
                item(key = "__favorites__") {
                    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                    Column(
                        Modifier
                            .pressScale(interaction, pressedScale = 0.98f)
                            .pulseClickable(interactionSource = interaction, indication = null) { openFavorites() },
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(PulseTokens.Radius3))
                                .background(pulsePalette.elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Favorite,
                                contentDescription = vm.t("favorites"),
                                tint = PulseTokens.Accent,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                        Spacer(Modifier.height(PulseTokens.Space2))
                        Text(
                            vm.t("favorites"),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = pulsePalette.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            vm.t("songsCount", favCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = pulsePalette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (playlists.isNotEmpty() && visible.isEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(top = PulseTokens.Space4),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(vm.t("noResults"), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                vm.t("noResultsFor", query.trim()),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (playlists.isEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(top = PulseTokens.Space4),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(vm.t("playlistsEmpty"), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(vm.t("playlistsEmptyHint"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(16.dp))
                            PulseButton(onClick = { name = ""; creating = true }) { Text(vm.t("createPlaylist")) }
                        }
                    }
                }
                items(visible.size, key = { visible[it].id }) { index ->
                        val p = visible[index]
                        val coverTrack = p.trackIds.firstNotNullOfOrNull { byId[it] }
                        val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        Column(
                            Modifier
                                .pressScale(interaction, pressedScale = 0.98f)
                                .pulseClickable(interactionSource = interaction, indication = null) { openPlaylist(p.id) },
                        ) {
                            Box(Modifier.fillMaxWidth()) {
                                if (coverTrack != null) {
                                    ArtworkImage(
                                        coverTrack.playableUri,
                                        160,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                        cornerRadius = PulseTokens.Radius3,
                                    )
                                } else {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(PulseTokens.Radius3))
                                            .background(pulsePalette.elevated),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Filled.QueueMusic,
                                            contentDescription = null,
                                            tint = pulsePalette.textMuted,
                                            modifier = Modifier.size(40.dp),
                                        )
                                    }
                                }
                                Box(Modifier.align(Alignment.TopEnd)) {
                                    PulseIconButton(
                                        onClick = { menu = p },
                                        modifier = Modifier
                                            .padding(PulseTokens.Space1)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(pulsePalette.bg.copy(alpha = 0.55f)),
                                    ) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = vm.t("menu"), tint = pulsePalette.text)
                                    }
                                    DropdownMenu(
                                        expanded = menu == p,
                                        onDismissRequest = { haptics.tap(); menu = null },
                                        containerColor = pulsePalette.elevated,
                                    ) {
                                        PulseDropdownMenuItem(
                                            text = { Text(vm.t("rename"), color = pulsePalette.text) },
                                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null, tint = pulsePalette.textSecondary) },
                                            onClick = { renameText = p.name; renaming = p; menu = null },
                                        )
                                        PulseDropdownMenuItem(
                                            text = { Text(vm.t("deletePlaylist"), color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                            onClick = { confirmDelete = p; menu = null },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(PulseTokens.Space2))
                            Text(
                                p.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = pulsePalette.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                vm.t("songsCount", p.trackIds.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = pulsePalette.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
        }
        PulseFab(
            onClick = { name = ""; creating = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 96.dp),
        ) { Icon(Icons.Filled.Add, contentDescription = vm.t("createPlaylist")) }
    }

    if (showSort) {
        PulseSortDialog(
            vm = vm,
            title = vm.t("sortBy"),
            options = dev.pulse.kmp.data.PlaylistSort.KEYS.map {
                it to vm.t("playlistSort" + it.replaceFirstChar { c -> c.uppercase() })
            },
            selectedKey = sortKey,
            ascending = sortDir == "asc",
            showDirectionButtons = true,
            onSelect = { key ->
                if (key == sortKey) {
                    vm.updateSettings { it.copy(playlistSortDir = if (sortDir == "asc") "desc" else "asc") }
                } else {
                    vm.updateSettings {
                        it.copy(playlistSortKey = key, playlistSortDir = dev.pulse.kmp.data.PlaylistSort.defaultDir(key))
                    }
                }
                showSort = false
            },
            onDirection = { asc ->
                vm.updateSettings { it.copy(playlistSortDir = if (asc) "asc" else "desc") }
            },
            onDismiss = { showSort = false },
        )
    }

    if (creating) {
        Dialog(onDismissRequest = { haptics.tap(); creating = false }) {
            PulseDialogSurface {
                Text(
                    vm.t("createPlaylist"),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = pulsePalette.text,
                )
                Spacer(Modifier.height(PulseTokens.Space4))
                PulseTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = vm.t("playlistName"),
                    placeholder = vm.t("playlistName"),
                    autoFocus = true,
                    clearLabel = vm.t("clear"),
                    onImeAction = {
                        if (name.isNotBlank()) {
                            vm.createPlaylist(name.trim()); creating = false
                        }
                    },
                )
                Spacer(Modifier.height(PulseTokens.Space5))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PulseTextButton(onClick = { creating = false }) { Text(vm.t("cancel")) }
                    Spacer(Modifier.width(PulseTokens.Space2))
                    PulseButton(
                        kind = HapticKind.CONFIRM,
                        enabled = name.isNotBlank(),
                        onClick = { vm.createPlaylist(name.trim()); creating = false },
                    ) { Text(vm.t("create")) }
                }
            }
        }
    }
    renaming?.let { p ->
        Dialog(onDismissRequest = { haptics.tap(); renaming = null }) {
            PulseDialogSurface {
                Text(
                    vm.t("rename"),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = pulsePalette.text,
                )
                Spacer(Modifier.height(PulseTokens.Space4))
                PulseTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = vm.t("playlistName"),
                    placeholder = vm.t("playlistName"),
                    autoFocus = true,
                    clearLabel = vm.t("clear"),
                    onImeAction = {
                        if (renameText.isNotBlank()) {
                            vm.renamePlaylist(p.id, renameText.trim()); renaming = null
                        }
                    },
                )
                Spacer(Modifier.height(PulseTokens.Space5))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PulseTextButton(onClick = { renaming = null }) { Text(vm.t("cancel")) }
                    Spacer(Modifier.width(PulseTokens.Space2))
                    PulseButton(
                        kind = HapticKind.CONFIRM,
                        enabled = renameText.isNotBlank(),
                        onClick = { vm.renamePlaylist(p.id, renameText.trim()); renaming = null },
                    ) { Text(vm.t("confirm")) }
                }
            }
        }
    }
    confirmDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { haptics.tap(); confirmDelete = null },
            title = { Text(vm.t("deletePlaylist")) },
            text = { Text(vm.t("deletePlaylistConfirm")) },
            confirmButton = {
                PulseTextButton(kind = HapticKind.REJECT, onClick = { vm.deletePlaylist(p.id); confirmDelete = null }) { Text(vm.t("delete")) }
            },
            dismissButton = { PulseTextButton(onClick = { confirmDelete = null }) { Text(vm.t("cancel")) } },
        )
    }
}

@Composable
fun PlaylistDetailScreen(vm: AppViewModel, playlistId: String, goBack: () -> Unit, openPlayer: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val allTracks by vm.tracks.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val playback by vm.currentPlaying.collectAsStateWithLifecycle()
    val isPlayingNow by vm.isPlayingNow.collectAsStateWithLifecycle()
    val playlist = playlists.find { it.id == playlistId }
    if (playlist == null) {
        LaunchedBack(goBack)
        return
    }
    val byId = remember(allTracks) { allTracks.associateBy { it.id } }
    val tracks = remember(playlist.trackIds, byId) { playlist.trackIds.mapNotNull { byId[it] } }
    var showTrackSort by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PulseIconButton(onClick = { goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(vm.t("songsCount", tracks.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PulseIconButton(onClick = { showTrackSort = true }) {
                Icon(Icons.Filled.Sort, contentDescription = vm.t("sortPlaylistTracks"))
            }
            PulseButton(
                enabled = tracks.isNotEmpty(),
                onClick = { if (tracks.isNotEmpty()) { vm.playTrack(tracks.first(), tracks); openPlayer() } },
            ) {
                Text(vm.t("nowPlaying"))
            }
        }
        var menuTrack by remember { mutableStateOf<Track?>(null) }
        var localTracks by remember(playlist.id) { mutableStateOf(tracks) }
        val lazyListState = rememberLazyListState()
        val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
            // Local only while dragging; writing data per step recomposes
            // and re-saves the whole library on every row crossed.
            localTracks = localTracks.toMutableList().apply { add(to.index, removeAt(from.index)) }
        }
        androidx.compose.runtime.LaunchedEffect(playlist.trackIds, tracks) {
            if (!reorderState.isAnyItemDragging) localTracks = tracks
        }
        // Leaving mid-drag (back/dispose) must not lose the local order:
        // commit on dispose if it differs from the persisted order.
        val localIdsState = androidx.compose.runtime.rememberUpdatedState(localTracks.map { it.id })
        val persistedIdsState = androidx.compose.runtime.rememberUpdatedState(playlist.trackIds)
        androidx.compose.runtime.DisposableEffect(playlist.id) {
            onDispose {
                if (localIdsState.value != persistedIdsState.value) {
                    vm.setPlaylistTrackIds(playlist.id, localIdsState.value)
                }
            }
        }
        if (tracks.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.QueueMusic,
                        contentDescription = null,
                        tint = pulsePalette.textMuted,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(PulseTokens.Space3))
                    Text(vm.t("playlistDetailEmpty"), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(PulseTokens.Space2))
                    Text(vm.t("playlistDetailEmptyHint"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = lazyListState,
            contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
        ) {
            items(localTracks, key = { it.id }) { tr ->
                ReorderableItem(reorderState, key = tr.id) { isDragging ->
                    var wasDragging by remember { mutableStateOf(false) }
                    androidx.compose.runtime.LaunchedEffect(isDragging) {
                        if (isDragging && !wasDragging) haptics.dragStart()
                        if (!isDragging && wasDragging) {
                            haptics.dragEnd()
                            vm.setPlaylistTrackIds(playlist.id, localTracks.map { it.id })
                        }
                        wasDragging = isDragging
                    }
                    Row(
                        Modifier
                            .shadow(
                                if (isDragging) 8.dp else 0.dp,
                                RoundedCornerShape(PulseTokens.Radius2),
                            )
                            .background(
                                if (isDragging) pulsePalette.elevated else pulsePalette.bg,
                                RoundedCornerShape(PulseTokens.Radius2),
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) {
                            TrackRow(
                                track = tr,
                                isCurrent = playback.first == tr.id,
                                isPlaying = isPlayingNow && playback.first == tr.id,
                                menuLabel = vm.t("menu"),
                                onClick = { vm.playTrack(tr, localTracks); openPlayer() },
                                onMenu = { menuTrack = tr },
                            )
                        }
                        Icon(
                            Icons.Filled.DragHandle,
                            contentDescription = vm.t("dragToReorder"),
                            tint = pulsePalette.textMuted,
                            modifier = Modifier
                                .size(PulseTokens.MinTouchTarget)
                                .padding(PulseTokens.Space3)
                                .longPressDraggableHandle(),
                        )
                    }
                }
            }
        }
        }
        menuTrack?.let { tr ->
            androidx.compose.runtime.key(tr.id) { TrackMenuHost(vm = vm, track = tr, playlistId = playlist.id, onDismiss = { menuTrack = null }) }
        }
    }

    if (showTrackSort) {
        // One-shot reorder: rewrites manual order once; nothing re-sorts on its own afterwards.
        PulseSortDialog(
            vm = vm,
            title = vm.t("sortPlaylistTracks"),
            options = dev.pulse.kmp.data.SortTracks.KEYS.map {
                it to vm.t("sort" + it.replaceFirstChar { c -> c.uppercase() })
            },
            selectedKey = "",
            ascending = settings.playlistTrackSortDir == "asc",
            showDirectionButtons = true,
            onSelect = { key ->
                val dir = settings.playlistTrackSortDir
                val sorted = dev.pulse.kmp.data.SortTracks.sort(tracks, key, dir)
                vm.setPlaylistTrackIds(playlist.id, sorted.map { it.id })
                showTrackSort = false
                vm.showToast(vm.t("sortApplied"))
            },
            onDirection = { asc ->
                vm.updateSettings { it.copy(playlistTrackSortDir = if (asc) "asc" else "desc") }
            },
            onDismiss = { showTrackSort = false },
        )
    }
}

/** Favorites （最愛）: every hearted track, reached from the pinned Playlists card. */
@Composable
fun FavoritesScreen(vm: AppViewModel, goBack: () -> Unit, openPlayer: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val allTracks by vm.tracks.collectAsStateWithLifecycle()
    val playback by vm.currentPlaying.collectAsStateWithLifecycle()
    val isPlayingNow by vm.isPlayingNow.collectAsStateWithLifecycle()
    val tracks = remember(allTracks) { dev.pulse.kmp.data.Favorites.favoriteTracks(allTracks) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PulseIconButton(onClick = { goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
            Column(Modifier.weight(1f)) {
                Text(vm.t("favorites"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(vm.t("songsCount", tracks.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PulseButton(
                enabled = tracks.isNotEmpty(),
                onClick = { if (tracks.isNotEmpty()) { vm.playTrack(tracks.first(), tracks); openPlayer() } },
            ) {
                Text(vm.t("nowPlaying"))
            }
        }
        if (tracks.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.Favorite,
                        contentDescription = null,
                        tint = pulsePalette.textMuted,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(PulseTokens.Space3))
                    Text(vm.t("favoritesEmpty"), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(PulseTokens.Space2))
                    Text(vm.t("favoritesEmptyHint"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
            ) {
                items(tracks, key = { it.id }) { tr ->
                    TrackRow(
                        track = tr,
                        isCurrent = playback.first == tr.id,
                        isPlaying = isPlayingNow && playback.first == tr.id,
                        menuLabel = vm.t("menu"),
                        modifier = Modifier.animateItem(),
                        onClick = { vm.playTrack(tr, tracks); openPlayer() },
                        onMenu = { menuTrack = tr },
                    )
                }
            }
        }
        menuTrack?.let { tr ->
            androidx.compose.runtime.key(tr.id) { TrackMenuHost(vm = vm, track = tr, playlistId = null, onDismiss = { menuTrack = null }) }
        }
    }
}

@Composable
private fun LaunchedBack(goBack: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { goBack() }
}
