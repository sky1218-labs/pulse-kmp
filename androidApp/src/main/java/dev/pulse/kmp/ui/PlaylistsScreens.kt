package dev.pulse.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.data.Favorites
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackSearch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Merge a reorder/sort of the resolvable tracks back into the persisted id
 * list. Unresolved (stale) ids keep their relative slots instead of being
 * permanently deleted by a drag or sort they were never shown in.
 */
internal fun mergePlaylistTrackIds(
    persistedIds: List<String>,
    reorderedResolvedIds: List<String>,
    resolvedIds: Set<String>,
): List<String> {
    val resolvedQueue = ArrayDeque(reorderedResolvedIds)
    val merged = mutableListOf<String>()
    for (id in persistedIds) {
        if (id !in resolvedIds) {
            merged.add(id)
        } else if (resolvedQueue.isNotEmpty()) {
            merged.add(resolvedQueue.removeFirst())
        }
        // A resolved id missing from the reorder was removed on purpose: drop its slot.
    }
    // Ids added while reordering have no persisted slot yet; append them.
    merged.addAll(resolvedQueue)
    return merged
}

@Composable
fun PlaylistsScreen(viewModel: AppViewModel, onNavigateBack: () -> Unit, onOpenPlaylist: (String) -> Unit, onOpenFavorites: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var isSortDialogVisible by remember { mutableStateOf(false) }
    val sortKey = settings.playlistSortKey
    val sortDirection = settings.playlistSortDir
    var isCreateDialogVisible by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var playlistToRename by remember { mutableStateOf<Playlist?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var menuPlaylist by remember { mutableStateOf<Playlist?>(null) }

    val visiblePlaylists = remember(playlists, query, sortKey, sortDirection) {
        val filtered = if (query.isBlank()) playlists
            else playlists.filter { TrackSearch.matchesName(it.name, query) }
        PlaylistSort.sort(filtered, sortKey, sortDirection)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(PulseTokens.Space2), verticalAlignment = Alignment.CenterVertically) {
                PulseIconButton(onClick = { onNavigateBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = viewModel.translate("back")) }
                Text(viewModel.translate("playlist"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            PulseTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = viewModel.translate("searchHint"),
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                showClear = true,
                clearLabel = viewModel.translate("clear"),
                modifier = Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4),
            )
            Row(Modifier.padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    viewModel.translate("playlistsCount", playlists.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PulseTextButton(onClick = { isSortDialogVisible = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = null)
                    Spacer(Modifier.width(PulseTokens.Space1))
                    Text(viewModel.translate("playlistSort" + sortKey.replaceFirstChar { it.uppercase() }))
                    Text(if (sortDirection == "asc") " ↑" else " ↓")
                }
            }
            // Favorites card is pinned first; playlist covers use the first track.
            val tracksById = remember(tracks) { tracks.associateBy { it.id } }
            val favoriteCount = remember(tracks) {
                Favorites.favoriteTracks(tracks).size
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = PulseTokens.Space4,
                    end = PulseTokens.Space4,
                    top = PulseTokens.Space2,
                    bottom = PulseTokens.FabClearance,
                ),
                horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3),
                verticalArrangement = Arrangement.spacedBy(PulseTokens.Space4),
            ) {
                item(key = "__favorites__") {
                    val interaction = remember { MutableInteractionSource() }
                    Column(
                        Modifier
                            .pressScale(interaction, pressedScale = 0.98f)
                            .pulseClickable(interactionSource = interaction, indication = null) { onOpenFavorites() },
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
                                contentDescription = viewModel.translate("favorites"),
                                tint = PulseTokens.Accent,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                        Spacer(Modifier.height(PulseTokens.Space2))
                        PlaylistCardText(viewModel.translate("favorites"), viewModel.translate("songsCount", favoriteCount))
                    }
                }
                if (playlists.isNotEmpty() && visiblePlaylists.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        PlaylistGridEmptyMessage(viewModel.translate("noResults"), viewModel.translate("noResultsFor", query.trim()))
                    }
                }
                if (playlists.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        PlaylistGridEmptyMessage(
                            viewModel.translate("playlistsEmpty"),
                            viewModel.translate("playlistsEmptyHint"),
                            actionLabel = viewModel.translate("createPlaylist"),
                            onAction = { newPlaylistName = ""; isCreateDialogVisible = true },
                        )
                    }
                }
                items(visiblePlaylists.size, key = { visiblePlaylists[it].id }) { index ->
                        val playlist = visiblePlaylists[index]
                        val coverTrack = playlist.trackIds.firstNotNullOfOrNull { tracksById[it] }
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            Modifier
                                .testTag("playlist_row")
                                .pressScale(interaction, pressedScale = 0.98f)
                                .pulseClickable(interactionSource = interaction, indication = null) { onOpenPlaylist(playlist.id) },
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
                                        onClick = { menuPlaylist = playlist },
                                        modifier = Modifier
                                            .padding(PulseTokens.Space1)
                                            .clip(CircleShape)
                                            .background(pulsePalette.bg.copy(alpha = 0.55f)),
                                    ) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = viewModel.translate("menu"), tint = pulsePalette.text)
                                    }
                                    DropdownMenu(
                                        expanded = menuPlaylist == playlist,
                                        onDismissRequest = { haptics.tap(); menuPlaylist = null },
                                        containerColor = pulsePalette.elevated,
                                    ) {
                                        PulseDropdownMenuItem(
                                            text = { Text(viewModel.translate("rename"), color = pulsePalette.text) },
                                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null, tint = pulsePalette.textSecondary) },
                                            onClick = { renameDraft = playlist.name; playlistToRename = playlist; menuPlaylist = null },
                                        )
                                        PulseDropdownMenuItem(
                                            text = { Text(viewModel.translate("deletePlaylist"), color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                            onClick = { playlistToDelete = playlist; menuPlaylist = null },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(PulseTokens.Space2))
                            // Count resolvable tracks only, matching the detail screen.
                            PlaylistCardText(
                                playlist.name,
                                viewModel.translate("songsCount", playlist.trackIds.count { it in tracksById }),
                            )
                        }
                    }
                }
        }
        PulseFab(
            onClick = { newPlaylistName = ""; isCreateDialogVisible = true },
            modifier = Modifier.align(Alignment.BottomEnd)
                .testTag("playlists_create")
                .padding(end = PulseTokens.Space4, bottom = PulseTokens.MiniPlayerClearance + PulseTokens.Space2),
        ) { Icon(Icons.Filled.Add, contentDescription = viewModel.translate("createPlaylist")) }
    }

    if (isSortDialogVisible) {
        PulseSortDialog(
            viewModel = viewModel,
            title = viewModel.translate("sortBy"),
            options = PlaylistSort.KEYS.map {
                it to viewModel.translate("playlistSort" + it.replaceFirstChar { c -> c.uppercase() })
            },
            selectedKey = sortKey,
            isAscending = sortDirection == "asc",
            shouldShowDirectionButtons = true,
            onSelect = { key ->
                if (key == sortKey) {
                    viewModel.updateSettings { it.copy(playlistSortDir = if (sortDirection == "asc") "desc" else "asc") }
                } else {
                    viewModel.updateSettings {
                        it.copy(playlistSortKey = key, playlistSortDir = PlaylistSort.defaultDirection(key))
                    }
                }
                isSortDialogVisible = false
            },
            onDirection = { isAscending ->
                viewModel.updateSettings { it.copy(playlistSortDir = if (isAscending) "asc" else "desc") }
            },
            onDismiss = { isSortDialogVisible = false },
        )
    }

    if (isCreateDialogVisible) {
        PlaylistNameDialog(
            viewModel = viewModel,
            title = viewModel.translate("createPlaylist"),
            value = newPlaylistName,
            confirmLabel = viewModel.translate("create"),
            onValueChange = { newPlaylistName = it },
            onConfirm = { viewModel.createPlaylist(newPlaylistName.trim()); isCreateDialogVisible = false },
            onDismiss = { isCreateDialogVisible = false },
        )
    }
    playlistToRename?.let { playlist ->
        PlaylistNameDialog(
            viewModel = viewModel,
            title = viewModel.translate("rename"),
            value = renameDraft,
            confirmLabel = viewModel.translate("confirm"),
            onValueChange = { renameDraft = it },
            onConfirm = { viewModel.renamePlaylist(playlist.id, renameDraft.trim()); playlistToRename = null },
            onDismiss = { playlistToRename = null },
        )
    }
    playlistToDelete?.let { playlist ->
        AlertDialog(
            onDismissRequest = { haptics.tap(); playlistToDelete = null },
            title = { Text(viewModel.translate("deletePlaylist")) },
            text = { Text(viewModel.translate("deletePlaylistConfirm")) },
            confirmButton = {
                PulseTextButton(kind = HapticKind.REJECT, onClick = { viewModel.deletePlaylist(playlist.id); playlistToDelete = null }) { Text(viewModel.translate("delete")) }
            },
            dismissButton = { PulseTextButton(onClick = { playlistToDelete = null }) { Text(viewModel.translate("cancel")) } },
        )
    }
}

@Composable
fun PlaylistDetailScreen(viewModel: AppViewModel, playlistId: String, onNavigateBack: () -> Unit, onOpenPlayer: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val allTracks by viewModel.tracks.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val currentPlayback by viewModel.currentPlaying.collectAsStateWithLifecycle()
    val isPlayingNow by viewModel.isPlayingNow.collectAsStateWithLifecycle()
    val playlist = playlists.find { it.id == playlistId }
    if (playlist == null) {
        NavigateBackOnLaunch(onNavigateBack)
        return
    }
    val tracksById = remember(allTracks) { allTracks.associateBy { it.id } }
    val tracks = remember(playlist.trackIds, tracksById) { playlist.trackIds.mapNotNull { tracksById[it] } }
    var isTrackSortDialogVisible by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TrackListHeader(
            viewModel = viewModel,
            title = playlist.name,
            trackCount = tracks.size,
            isPlayEnabled = tracks.isNotEmpty(),
            onNavigateBack = onNavigateBack,
            onPlay = { if (tracks.isNotEmpty()) { viewModel.playTrack(tracks.first(), tracks); onOpenPlayer() } },
            sortContentDescription = viewModel.translate("sortPlaylistTracks"),
            onSortClick = { isTrackSortDialogVisible = true },
        )
        var menuTrack by remember { mutableStateOf<Track?>(null) }
        var reorderedTracks by remember(playlist.id) { mutableStateOf(tracks) }
        val lazyListState = rememberLazyListState()
        val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
            // Local only while dragging; persisting per step re-saves the library each row.
            reorderedTracks = reorderedTracks.toMutableList().apply { add(to.index, removeAt(from.index)) }
        }
        LaunchedEffect(playlist.trackIds, tracks) {
            if (!reorderState.isAnyItemDragging) reorderedTracks = tracks
        }
        // Leaving mid-drag must not lose the local order, so commit on dispose.
        // Merging keeps stale ids the detail list never showed.
        val reorderedIdsState = rememberUpdatedState(reorderedTracks.map { it.id })
        val persistedIdsState = rememberUpdatedState(playlist.trackIds)
        val resolvedIdsState = rememberUpdatedState(tracksById.keys)
        DisposableEffect(playlist.id) {
            onDispose {
                val mergedIds = mergePlaylistTrackIds(
                    persistedIdsState.value,
                    reorderedIdsState.value,
                    resolvedIdsState.value,
                )
                if (mergedIds != persistedIdsState.value) {
                    viewModel.setPlaylistTrackIds(playlist.id, mergedIds)
                }
            }
        }
        if (tracks.isEmpty()) {
            EmptyTrackList(Icons.Filled.QueueMusic, viewModel.translate("playlistDetailEmpty"), viewModel.translate("playlistDetailEmptyHint"))
        } else {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = lazyListState,
            contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
        ) {
            items(reorderedTracks, key = { it.id }) { track ->
                ReorderableItem(reorderState, key = track.id) { isDragging ->
                    var wasDraggingItem by remember { mutableStateOf(false) }
                    LaunchedEffect(isDragging) {
                        if (isDragging && !wasDraggingItem) haptics.dragStart()
                        if (!isDragging && wasDraggingItem) {
                            haptics.dragEnd()
                            viewModel.setPlaylistTrackIds(
                                playlist.id,
                                mergePlaylistTrackIds(
                                    playlist.trackIds,
                                    reorderedTracks.map { it.id },
                                    tracksById.keys,
                                ),
                            )
                        }
                        wasDraggingItem = isDragging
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
                                track = track,
                                isCurrent = currentPlayback.first == track.id,
                                isPlaying = isPlayingNow && currentPlayback.first == track.id,
                                menuLabel = viewModel.translate("menu"),
                                nowPlayingLabel = viewModel.translate("nowPlaying"),
                                onClick = { viewModel.playTrack(track, reorderedTracks); onOpenPlayer() },
                                onMenu = { menuTrack = track },
                            )
                        }
                        Icon(
                            Icons.Filled.DragHandle,
                            contentDescription = viewModel.translate("dragToReorder"),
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
        menuTrack?.let { track ->
            key(track.id) { TrackMenuHost(viewModel = viewModel, track = track, playlistId = playlist.id, onDismiss = { menuTrack = null }) }
        }
    }

    if (isTrackSortDialogVisible) {
        // One-shot reorder of the manual order; nothing re-sorts afterwards.
        PulseSortDialog(
            viewModel = viewModel,
            title = viewModel.translate("sortPlaylistTracks"),
            options = SortTracks.KEYS.map {
                it to viewModel.translate("sort" + it.replaceFirstChar { c -> c.uppercase() })
            },
            selectedKey = "",
            isAscending = settings.playlistTrackSortDir == "asc",
            shouldShowDirectionButtons = true,
            onSelect = { key ->
                val sortDirection = settings.playlistTrackSortDir
                val sortedTracks = SortTracks.sort(tracks, key, sortDirection)
                viewModel.setPlaylistTrackIds(
                    playlist.id,
                    mergePlaylistTrackIds(playlist.trackIds, sortedTracks.map { it.id }, tracksById.keys),
                )
                isTrackSortDialogVisible = false
                viewModel.showToast(viewModel.translate("sortApplied"))
            },
            onDirection = { isAscending ->
                viewModel.updateSettings { it.copy(playlistTrackSortDir = if (isAscending) "asc" else "desc") }
            },
            onDismiss = { isTrackSortDialogVisible = false },
        )
    }
}

/** Favorites: every hearted track, reached from the pinned Playlists card. */
@Composable
fun FavoritesScreen(viewModel: AppViewModel, onNavigateBack: () -> Unit, onOpenPlayer: () -> Unit) {
    val allTracks by viewModel.tracks.collectAsStateWithLifecycle()
    val currentPlayback by viewModel.currentPlaying.collectAsStateWithLifecycle()
    val isPlayingNow by viewModel.isPlayingNow.collectAsStateWithLifecycle()
    val tracks = remember(allTracks) { Favorites.favoriteTracks(allTracks) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }

    Column(Modifier.fillMaxSize()) {
        TrackListHeader(
            viewModel = viewModel,
            title = viewModel.translate("favorites"),
            trackCount = tracks.size,
            isPlayEnabled = tracks.isNotEmpty(),
            onNavigateBack = onNavigateBack,
            onPlay = { if (tracks.isNotEmpty()) { viewModel.playTrack(tracks.first(), tracks); onOpenPlayer() } },
        )
        if (tracks.isEmpty()) {
            EmptyTrackList(Icons.Filled.Favorite, viewModel.translate("favoritesEmpty"), viewModel.translate("favoritesEmptyHint"))
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = PulseTokens.MiniPlayerClearance),
            ) {
                items(tracks, key = { it.id }) { track ->
                    TrackRow(
                        track = track,
                        isCurrent = currentPlayback.first == track.id,
                        isPlaying = isPlayingNow && currentPlayback.first == track.id,
                        menuLabel = viewModel.translate("menu"),
                        nowPlayingLabel = viewModel.translate("nowPlaying"),
                        modifier = Modifier.animateItem(),
                        onClick = { viewModel.playTrack(track, tracks); onOpenPlayer() },
                        onMenu = { menuTrack = track },
                    )
                }
            }
        }
        menuTrack?.let { track ->
            key(track.id) { TrackMenuHost(viewModel = viewModel, track = track, playlistId = null, onDismiss = { menuTrack = null }) }
        }
    }
}

@Composable
private fun NavigateBackOnLaunch(onNavigateBack: () -> Unit) {
    LaunchedEffect(Unit) { onNavigateBack() }
}

@Composable
private fun PlaylistCardText(title: String, subtitle: String) {
    Text(
        title,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.SemiBold,
        color = pulsePalette.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = pulsePalette.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PlaylistGridEmptyMessage(
    title: String,
    hint: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = PulseTokens.Space4),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(PulseTokens.Space2))
        Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(PulseTokens.Space4))
            PulseButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun PlaylistNameDialog(
    viewModel: AppViewModel,
    title: String,
    value: String,
    confirmLabel: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberPulseHaptics()
    Dialog(onDismissRequest = { haptics.tap(); onDismiss() }) {
        PulseDialogSurface {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = pulsePalette.text,
            )
            Spacer(Modifier.height(PulseTokens.Space4))
            PulseTextField(
                value = value,
                onValueChange = onValueChange,
                label = viewModel.translate("playlistName"),
                placeholder = viewModel.translate("playlistName"),
                autoFocus = true,
                clearLabel = viewModel.translate("clear"),
                onImeAction = { if (value.isNotBlank()) onConfirm() },
            )
            Spacer(Modifier.height(PulseTokens.Space5))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PulseTextButton(onClick = onDismiss) { Text(viewModel.translate("cancel")) }
                Spacer(Modifier.width(PulseTokens.Space2))
                PulseButton(
                    kind = HapticKind.CONFIRM,
                    enabled = value.isNotBlank(),
                    onClick = onConfirm,
                ) { Text(confirmLabel) }
            }
        }
    }
}

@Composable
private fun TrackListHeader(
    viewModel: AppViewModel,
    title: String,
    trackCount: Int,
    isPlayEnabled: Boolean,
    onNavigateBack: () -> Unit,
    onPlay: () -> Unit,
    sortContentDescription: String? = null,
    onSortClick: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(PulseTokens.Space2), verticalAlignment = Alignment.CenterVertically) {
        PulseIconButton(onClick = onNavigateBack) {
            Icon(Icons.Filled.ArrowBack, contentDescription = viewModel.translate("back"))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                viewModel.translate("songsCount", trackCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onSortClick != null) {
            PulseIconButton(onClick = onSortClick) {
                Icon(Icons.Filled.Sort, contentDescription = sortContentDescription)
            }
        }
        PulseButton(enabled = isPlayEnabled, onClick = onPlay) {
            Text(viewModel.translate("nowPlaying"))
        }
    }
}

@Composable
private fun ColumnScope.EmptyTrackList(icon: ImageVector, title: String, hint: String) {
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                icon,
                contentDescription = null,
                tint = pulsePalette.textMuted,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(PulseTokens.Space3))
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(PulseTokens.Space2))
            Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
