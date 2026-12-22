package com.music.bitchord.ui.clipdiscover

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotInterested
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.bitchord.data.lyrics.LyricLine
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.bookmarks.TrackBookmarksStore
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.ui.smartplaylist.HighlightShareDialogHost
import com.music.bitchord.ui.smartplaylist.HighlightShareTarget
import dev.chrisbanes.haze.HazeState
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.taste.DiscoveryMode
import com.music.bitchord.data.taste.PlaylistMatch
import com.music.bitchord.data.taste.RankedRecommendation
import com.music.bitchord.data.taste.RecommendationReason
import com.music.bitchord.data.taste.TimeSlot
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.PillSegmentedControl
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.ui.components.ShimmerBox
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.replay.year.BestPartStart
import com.music.bitchord.ui.replay.year.Heatmap
import com.music.bitchord.ui.replay.year.HighlightInfo
import com.music.bitchord.ui.theme.AccentRed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale

private val QUICK_MOODS = listOf(
    TopPickMood.ENERGY,
    TopPickMood.FEEL_GOOD,
    TopPickMood.RELAX,
    TopPickMood.LOVE,
    TopPickMood.HEARTBREAK,
    TopPickMood.FEELING_BLUE,
    TopPickMood.FOCUS,
    TopPickMood.PARTY,
    TopPickMood.AFTER_HOURS,
    TopPickMood.FITNESS,
)

private val ADDED_GREEN = Color(0xFF30D158)

/**
 * Instagram-Notes-inspired music discovery & highlight preview screen backed
 * by the full A1–A8 BitChord Taste Brain.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipDiscoverScreen(
    uiState: ClipDiscoverUiState,
    playback: PreviewPlaybackState,
    highlights: Map<String, HighlightInfo>,
    lyricsMap: Map<String, List<LyricLine>>,
    playlists: List<UserPlaylist>,
    playlistsLoading: Boolean,
    signedIn: Boolean,
    likeOverrides: Map<String, LikeStatus>,
    contentPadding: PaddingValues,
    listState: LazyListState = rememberLazyListState(),
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectTab: (ClipDiscoverTab) -> Unit,
    onSelectMood: (TopPickMood) -> Unit,
    onSelectDiscoveryMode: (DiscoveryMode) -> Unit,
    onRefresh: () -> Unit,
    onToggleAutoAdvance: () -> Unit,
    onCycleClipDuration: () -> Unit,
    onReelsPageSettled: (Int, Song) -> Unit,
    onSelectTargetPlaylist: (UserPlaylist?) -> Unit,
    onTrackTap: (Song) -> Unit,
    onSeekFraction: (Float) -> Unit,
    onQuickAdd: (Song) -> Unit,
    onQuickAddSuggestedPlaylist: (Song, PlaylistMatch) -> Unit,
    onOpenMultiPlaylistPicker: (Song) -> Unit,
    onPlayFullSong: (Song) -> Unit,
    onToggleLike: (Song, Boolean) -> Unit,
    onDismissSong: (Song) -> Unit,
    onMuteArtist: (Song) -> Unit,
    onOpenArtist: (Song) -> Unit,
    onSignIn: () -> Unit,
    onVisibleRowsChanged: (List<Song>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    val pullState = rememberPullToRefreshState()
    var showTargetSheet by remember { mutableStateOf(false) }
    var showDnaSheet by remember { mutableStateOf(false) }
    var reelsOpen by remember { mutableStateOf(false) }
    var reelsInitialIndex by remember { mutableStateOf(0) }
    var shareTarget by remember { mutableStateOf<HighlightShareTarget?>(null) }
    val shareHaze = remember { HazeState() }
    val context = androidx.compose.ui.platform.LocalContext.current

    val activeSongs = uiState.displayedSongs

    // Background-prefetch YouTube Most Replayed heatmaps for visible + upcoming rows.
    LaunchedEffect(listState, activeSongs) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            visible.lastOrNull()?.index ?: 0
        }
            .map { lastIdx ->
                val start = (lastIdx - 4).coerceAtLeast(0)
                val end = (lastIdx + 8).coerceAtMost(activeSongs.size)
                if (start < end) activeSongs.subList(start, end) else emptyList()
            }
            .distinctUntilChanged()
            .collect { upcoming -> onVisibleRowsChanged(upcoming) }
    }

    val availableTabs = remember(uiState.targetPlaylist, uiState.hasPlaylistSeeds) {
        buildList {
            add(ClipDiscoverTab.FOR_YOU)
            add(ClipDiscoverTab.TRENDING)
            add(ClipDiscoverTab.MOOD)
            if (uiState.targetPlaylist != null && uiState.hasPlaylistSeeds) {
                add(ClipDiscoverTab.FOR_PLAYLIST)
            }
        }
    }
    val tabLabels = availableTabs.map { tab ->
        when (tab) {
            ClipDiscoverTab.FOR_YOU -> stringResource(R.string.clip_discover_tab_for_you)
            ClipDiscoverTab.TRENDING -> stringResource(R.string.clip_discover_tab_trending)
            ClipDiscoverTab.MOOD -> stringResource(R.string.clip_discover_tab_mood)
            ClipDiscoverTab.FOR_PLAYLIST -> stringResource(R.string.clip_discover_tab_playlist)
        }
    }
    val selectedTabIndex = availableTabs.indexOf(uiState.selectedTab).coerceAtLeast(0)

    PullToRefresh(
        refreshing = uiState.refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
        ) {
            // Inline search field
            item(key = "clip_search") {
                SearchField(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchQueryChange,
                    onSubmit = onSearchSubmit,
                    placeholder = stringResource(R.string.clip_discover_search_hint),
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                )
            }

            // Target playlist pill + Reels / DNA / Clip Duration / Auto-Next / Refresh controls
            item(key = "clip_controls") {
                TargetPlaylistAndControlsBar(
                    targetPlaylist = uiState.targetPlaylist,
                    signedIn = signedIn,
                    autoAdvance = uiState.autoAdvance,
                    clipDurationMs = uiState.clipDurationMs,
                    canOpenReels = uiState.displayedItems.isNotEmpty(),
                    onOpenTargetPicker = {
                        haptics.play(Haptic.Tap)
                        if (signedIn) showTargetSheet = true else onSignIn()
                    },
                    onOpenReels = {
                        haptics.play(Haptic.Expand)
                        val activeId = playback.activeVideoId
                        val startIdx = activeId?.let { id ->
                            uiState.displayedItems.indexOfFirst { it.song.videoId == id }
                        }?.takeIf { it >= 0 } ?: 0
                        reelsInitialIndex = startIdx
                        reelsOpen = true
                    },
                    onOpenDna = {
                        haptics.play(Haptic.Tap)
                        showDnaSheet = true
                    },
                    onCycleClipDuration = {
                        haptics.play(Haptic.Select)
                        onCycleClipDuration()
                    },
                    onToggleAutoAdvance = {
                        haptics.play(if (uiState.autoAdvance) Haptic.ToggleOff else Haptic.ToggleOn)
                        onToggleAutoAdvance()
                    },
                    onRefresh = {
                        haptics.play(Haptic.Tap)
                        onRefresh()
                    },
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                )
            }

            // Category tabs + A7 Exploration Mode selector (hidden while actively searching)
            if (!uiState.isSearching) {
                item(key = "clip_tabs") {
                    PillSegmentedControl(
                        options = tabLabels,
                        selectedIndex = selectedTabIndex,
                        onSelect = { idx ->
                            availableTabs.getOrNull(idx)?.let(onSelectTab)
                        },
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                    )
                }

                // A7: Precise <-> Balanced <-> Explore dial
                item(key = "clip_discovery_mode") {
                    DiscoveryModeRow(
                        selectedMode = uiState.discoveryMode,
                        onSelect = { mode ->
                            haptics.play(Haptic.Select)
                            onSelectDiscoveryMode(mode)
                        },
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
                    )
                }

                // Mood quick chips when Mood tab is active
                if (uiState.selectedTab == ClipDiscoverTab.MOOD) {
                    item(key = "clip_moods") {
                        MoodChipRow(
                            selectedMood = uiState.selectedMood,
                            onSelect = { mood ->
                                haptics.play(Haptic.Select)
                                onSelectMood(mood)
                            },
                            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                        )
                    }
                }
            }

            val currentState = if (uiState.isSearching) {
                uiState.searchState ?: UiState.Loading
            } else {
                uiState.feedState
            }

            when (currentState) {
                UiState.Loading -> {
                    item(key = "clip_skeleton") {
                        ClipDiscoverSkeletonList()
                    }
                }
                is UiState.Error -> {
                    item(key = "clip_error") {
                        MessageState(
                            message = currentState.message,
                            actionLabel = stringResource(R.string.retry),
                            onAction = onRefresh,
                        )
                    }
                }
                is UiState.Success -> {
                    val recommendations = currentState.data
                    if (recommendations.isEmpty()) {
                        item(key = "clip_empty") {
                            MessageState(
                                message = stringResource(
                                    if (uiState.isSearching) R.string.clip_discover_no_search_results
                                    else R.string.clip_discover_empty,
                                ),
                                actionLabel = stringResource(R.string.retry),
                                onAction = onRefresh,
                            )
                        }
                    } else {
                        items(
                            items = recommendations,
                            key = { it.song.videoId },
                        ) { rec ->
                            val song = rec.song
                            val isActive = playback.activeVideoId == song.videoId
                            val isAdded = song.videoId in uiState.inTargetPlaylistIds
                            val isAdding = song.videoId in uiState.addingVideoIds
                            val highlight = highlights[song.videoId]
                            val songLyrics = lyricsMap[song.videoId]
                            val isLiked = likeOverrides[song.videoId] == LikeStatus.LIKE

                            ClipTrackRow(
                                recommendation = rec,
                                isSearching = uiState.isSearching,
                                isActive = isActive,
                                playback = if (isActive) playback else null,
                                highlight = highlight,
                                lyrics = if (isActive) songLyrics else null,
                                isAdded = isAdded,
                                isAdding = isAdding,
                                isLiked = isLiked,
                                signedIn = signedIn,
                                hasTargetPlaylist = uiState.targetPlaylist != null,
                                onTap = {
                                    haptics.play(if (isActive && playback.isPlaying) Haptic.Pause else Haptic.Resume)
                                    onTrackTap(song)
                                },
                                onSeekFraction = onSeekFraction,
                                onQuickAdd = {
                                    haptics.play(Haptic.Select)
                                    if (uiState.targetPlaylist != null) {
                                        onQuickAdd(song)
                                    } else if (signedIn) {
                                        onOpenMultiPlaylistPicker(song)
                                    } else {
                                        onSignIn()
                                    }
                                },
                                onQuickAddSuggested = { match ->
                                    haptics.play(Haptic.Select)
                                    if (signedIn) onQuickAddSuggestedPlaylist(song, match) else onSignIn()
                                },
                                onLongPressAdd = {
                                    haptics.play(Haptic.Tap)
                                    if (signedIn) onOpenMultiPlaylistPicker(song) else onSignIn()
                                },
                                onPlayFull = {
                                    haptics.play(Haptic.Resume)
                                    onPlayFullSong(song)
                                },
                                onOpenMultiPicker = {
                                    if (signedIn) onOpenMultiPlaylistPicker(song) else onSignIn()
                                },
                                onToggleLike = {
                                    haptics.play(Haptic.Select)
                                    onToggleLike(song, !isLiked)
                                },
                                onDismiss = {
                                    haptics.play(Haptic.ToggleOff)
                                    onDismissSong(song)
                                },
                                onMuteArtist = {
                                    haptics.play(Haptic.ToggleOff)
                                    onMuteArtist(song)
                                },
                                onOpenArtist = { onOpenArtist(song) },
                                onShareHighlight = {
                                    val startMs = if (isActive) playback.clipStartMs else highlight?.start?.startMs
                                    shareTarget = HighlightShareTarget(
                                        song = song,
                                        customStartMs = startMs,
                                        cachedLyrics = songLyrics,
                                    )
                                },
                                onSaveDropBookmark = {
                                    val ts = if (isActive) playback.clipStartMs + playback.elapsedMs else (highlight?.start?.startMs ?: 0L)
                                    TrackBookmarksStore.add(
                                        song = song,
                                        timestampMs = ts,
                                        note = context.getString(R.string.bookmark_preset_drop),
                                    )
                                    android.widget.Toast.makeText(
                                        context,
                                        context.getString(
                                            R.string.track_bookmark_saved_toast,
                                            TrackBookmarksStore.formatTimestamp(ts),
                                        ),
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        }

                        // Refresh footer at bottom of feed
                        if (!uiState.isSearching) {
                            item(key = "clip_more_footer") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = PAGE_GUTTER, vertical = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(percent = 50))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(percent = 50))
                                            .clickable {
                                                haptics.play(Haptic.Tap)
                                                onRefresh()
                                            }
                                            .padding(horizontal = 18.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.clip_discover_load_fresh),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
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

    if (showTargetSheet) {
        TargetPlaylistPickerSheet(
            playlists = playlists,
            loading = playlistsLoading,
            selected = uiState.targetPlaylist,
            onSelect = { picked ->
                haptics.play(Haptic.Select)
                onSelectTargetPlaylist(picked)
                showTargetSheet = false
            },
            onDismiss = { showTargetSheet = false },
        )
    }

    if (showDnaSheet) {
        MusicDnaSheet(
            onDismiss = { showDnaSheet = false },
        )
    }

    if (reelsOpen) {
        Dialog(
            onDismissRequest = { reelsOpen = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            ClipReelsOverlay(
                items = uiState.displayedItems,
                initialIndex = reelsInitialIndex,
                playback = playback,
                highlights = highlights,
                lyricsMap = lyricsMap,
                targetPlaylist = uiState.targetPlaylist,
                inTargetPlaylistIds = uiState.inTargetPlaylistIds,
                addingVideoIds = uiState.addingVideoIds,
                likeOverrides = likeOverrides,
                autoAdvance = uiState.autoAdvance,
                clipDurationMs = uiState.clipDurationMs,
                signedIn = signedIn,
                onClose = { reelsOpen = false },
                onPageSettled = onReelsPageSettled,
                onTogglePlayPause = onTrackTap,
                onSeekFraction = onSeekFraction,
                onQuickAdd = onQuickAdd,
                onQuickAddSuggested = onQuickAddSuggestedPlaylist,
                onOpenMultiPicker = { song ->
                    reelsOpen = false
                    onOpenMultiPlaylistPicker(song)
                },
                onDismissSong = onDismissSong,
                onPlayFullSong = { song ->
                    reelsOpen = false
                    onPlayFullSong(song)
                },
                onToggleLike = onToggleLike,
                onOpenTargetPicker = {
                    if (signedIn) showTargetSheet = true else {
                        reelsOpen = false
                        onSignIn()
                    }
                },
                onToggleAutoAdvance = onToggleAutoAdvance,
                onCycleClipDuration = onCycleClipDuration,
                onShareHighlight = { song, startMs ->
                    reelsOpen = false
                    shareTarget = HighlightShareTarget(
                        song = song,
                        customStartMs = startMs,
                        cachedLyrics = lyricsMap[song.videoId],
                    )
                },
            )
        }
    }

    shareTarget?.let { target ->
        HighlightShareDialogHost(
            target = target,
            hazeState = shareHaze,
            onDismiss = { shareTarget = null },
        )
    }
}

/** A7: Compact 3-mode Exploration <-> Precision dial. */
@Composable
private fun DiscoveryModeRow(
    selectedMode: DiscoveryMode,
    onSelect: (DiscoveryMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DiscoveryModeChip(
            label = stringResource(R.string.clip_discover_mode_precise),
            icon = Icons.Rounded.TrackChanges,
            selected = selectedMode == DiscoveryMode.PRECISE,
            shape = pillShape,
            onClick = { onSelect(DiscoveryMode.PRECISE) },
            modifier = Modifier.weight(1f),
        )
        DiscoveryModeChip(
            label = stringResource(R.string.clip_discover_mode_balanced),
            icon = Icons.Rounded.Tune,
            selected = selectedMode == DiscoveryMode.BALANCED,
            shape = pillShape,
            onClick = { onSelect(DiscoveryMode.BALANCED) },
            modifier = Modifier.weight(1f),
        )
        DiscoveryModeChip(
            label = stringResource(R.string.clip_discover_mode_explore),
            icon = Icons.Rounded.Explore,
            selected = selectedMode == DiscoveryMode.EXPLORE,
            shape = pillShape,
            onClick = { onSelect(DiscoveryMode.EXPLORE) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DiscoveryModeChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg by animateColorAsState(
        targetValue = if (selected) AccentRed.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        label = "modeChipBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) AccentRed.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline,
        label = "modeChipBorder",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) AccentRed else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "modeChipFg",
    )
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(bg)
            .border(0.6.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Sticky bar showing the pinned target playlist pill plus Reels, DNA, Clip Duration, Auto-Next, and Refresh toggles. */
@Composable
private fun TargetPlaylistAndControlsBar(
    targetPlaylist: UserPlaylist?,
    signedIn: Boolean,
    autoAdvance: Boolean,
    clipDurationMs: Long,
    canOpenReels: Boolean,
    onOpenTargetPicker: () -> Unit,
    onOpenReels: () -> Unit,
    onOpenDna: () -> Unit,
    onCycleClipDuration: () -> Unit,
    onToggleAutoAdvance: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(percent = 50)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Target playlist selector pill
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(pillShape)
                    .background(
                        if (targetPlaylist != null) MaterialTheme.colorScheme.surfaceVariant
                        else AccentRed.copy(alpha = 0.14f),
                    )
                    .border(
                        width = 0.5.dp,
                        color = if (targetPlaylist != null) MaterialTheme.colorScheme.outline else AccentRed.copy(alpha = 0.45f),
                        shape = pillShape,
                    )
                    .clickable(onClick = onOpenTargetPicker)
                    .padding(start = 10.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (targetPlaylist?.thumbnailUrl != null) {
                    AsyncImage(
                        model = targetPlaylist.thumbnailUrl.artworkAt(ROW_ART_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(5.dp)),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = if (targetPlaylist != null) MaterialTheme.colorScheme.onSurface else AccentRed,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = when {
                        targetPlaylist != null -> stringResource(R.string.clip_discover_target_selected, targetPlaylist.title)
                        signedIn -> stringResource(R.string.clip_discover_choose_target)
                        else -> stringResource(R.string.clip_discover_signin_to_add)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (targetPlaylist != null) MaterialTheme.colorScheme.onSurface else AccentRed,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            // Refresh button
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.clip_discover_refresh),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Quick Tools Row: Reels Fullscreen (U1) · Music DNA (D1) · 15s/20s/30s (U3) · Auto-Next
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // U1: Fullscreen Reels Mode launch button
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(pillShape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                AccentRed.copy(alpha = if (canOpenReels) 0.90f else 0.35f),
                                Color(0xFF8E54E9).copy(alpha = if (canOpenReels) 0.90f else 0.35f),
                            ),
                        ),
                    )
                    .clickable(enabled = canOpenReels, onClick = onOpenReels)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ViewCarousel,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.clip_discover_reels_button),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.W700),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // D1: My Music DNA button
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, pillShape)
                    .clickable(onClick = onOpenDna)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = AccentRed,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = stringResource(R.string.clip_discover_dna_short),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            // U3: Clip Length toggle (15s / 20s / 30s)
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, pillShape)
                    .clickable(onClick = onCycleClipDuration)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${clipDurationMs / 1000L}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            // Auto-Advance toggle pill
            val autoBg by animateColorAsState(
                targetValue = if (autoAdvance) AccentRed else MaterialTheme.colorScheme.surfaceVariant,
                label = "autoAdvanceBg",
            )
            val autoFg by animateColorAsState(
                targetValue = if (autoAdvance) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "autoAdvanceFg",
            )
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(pillShape)
                    .background(autoBg)
                    .border(0.5.dp, if (autoAdvance) AccentRed else MaterialTheme.colorScheme.outline, pillShape)
                    .clickable(onClick = onToggleAutoAdvance)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.clip_discover_auto_next),
                    tint = autoFg,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.clip_discover_auto_short),
                    style = MaterialTheme.typography.labelMedium,
                    color = autoFg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun MoodChipRow(
    selectedMood: TopPickMood,
    onSelect: (TopPickMood) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(QUICK_MOODS, key = { it.name }) { mood ->
            val selected = mood == selectedMood
            val tint = moodAccentColor(mood)
            val pillShape = RoundedCornerShape(percent = 50)
            Box(
                modifier = Modifier
                    .clip(pillShape)
                    .background(
                        if (selected) tint else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .border(
                        width = 0.5.dp,
                        color = if (selected) tint else MaterialTheme.colorScheme.outline,
                        shape = pillShape,
                    )
                    .clickable { onSelect(mood) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = stringResource(moodLabelRes(mood)),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** One previewable song row with circular progress artwork, transparent reason tag (A8), 1-tap add, and mini heatmap scrubber. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipTrackRow(
    recommendation: RankedRecommendation,
    isSearching: Boolean,
    isActive: Boolean,
    playback: PreviewPlaybackState?,
    highlight: HighlightInfo?,
    lyrics: List<LyricLine>?,
    isAdded: Boolean,
    isAdding: Boolean,
    isLiked: Boolean,
    signedIn: Boolean,
    hasTargetPlaylist: Boolean,
    onTap: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onQuickAdd: () -> Unit,
    onQuickAddSuggested: (PlaylistMatch) -> Unit,
    onLongPressAdd: () -> Unit,
    onPlayFull: () -> Unit,
    onOpenMultiPicker: () -> Unit,
    onToggleLike: () -> Unit,
    onDismiss: () -> Unit,
    onMuteArtist: () -> Unit,
    onOpenArtist: () -> Unit,
    onShareHighlight: () -> Unit,
    onSaveDropBookmark: () -> Unit,
) {
    val song = recommendation.song
    var menuOpen by remember { mutableStateOf(false) }
    val cardShape = RoundedCornerShape(14.dp)
    val containerColor by animateColorAsState(
        targetValue = if (isActive) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(180),
        label = "rowContainer",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(cardShape)
            .background(containerColor)
            .then(
                if (isActive) Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline, cardShape)
                else Modifier,
            )
            .clickable(onClick = onTap)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Album artwork + circular highlight progress ring
            Box(
                modifier = Modifier.size(54.dp),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = song.artworkAt(ROW_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .thumbnailBorder(RoundedCornerShape(10.dp)),
                )
                if (isActive && playback != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.50f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (playback.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(26.dp),
                                strokeWidth = 2.5.dp,
                                color = Color.White,
                            )
                        } else {
                            CircularClipProgressRing(
                                progress = playback.progress,
                                isPlaying = playback.isPlaying,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            // Song title, artist, and transparent reason / highlight badge (A8)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) AccentRed else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val reasonText = if (!isSearching) clipReasonLabel(recommendation.reason) else null
                val highlightText = if (highlight != null && highlight.start.source != BestPartStart.Source.FALLBACK) {
                    stringResource(
                        if (highlight.start.source == BestPartStart.Source.HEATMAP) {
                            R.string.clip_discover_badge_most_replayed
                        } else {
                            R.string.clip_discover_badge_chorus
                        },
                        formatMillis(highlight.start.startMs),
                    )
                } else {
                    null
                }
                val combinedMeta = listOfNotNull(reasonText, highlightText).joinToString(" · ")
                if (combinedMeta.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val hotIcon = (highlight?.start?.source == BestPartStart.Source.HEATMAP) ||
                            recommendation.reason is RecommendationReason.StrongHook ||
                            recommendation.reason is RecommendationReason.PlaylistFit
                        Icon(
                            imageVector = if (hotIcon) Icons.Rounded.LocalFireDepartment else Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = if (hotIcon) AccentRed.copy(alpha = 0.88f) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = combinedMeta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.width(6.dp))

            // 1-tap Add to Target Playlist button (long press opens multi-playlist picker)
            val addBg by animateColorAsState(
                targetValue = if (isAdded) ADDED_GREEN else MaterialTheme.colorScheme.surfaceVariant,
                label = "addBtnBg",
            )
            val addFg by animateColorAsState(
                targetValue = if (isAdded) Color.White else MaterialTheme.colorScheme.onSurface,
                label = "addBtnFg",
            )
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(addBg)
                    .border(
                        width = 0.5.dp,
                        color = if (isAdded) ADDED_GREEN else MaterialTheme.colorScheme.outline,
                        shape = CircleShape,
                    )
                    .combinedClickable(
                        onClick = onQuickAdd,
                        onLongClick = onLongPressAdd,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    isAdding -> CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    else -> AnimatedContent(
                        targetState = isAdded,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        label = "addCheckIcon",
                    ) { added ->
                        Icon(
                            imageVector = if (added) Icons.Rounded.Check else Icons.Rounded.Add,
                            contentDescription = stringResource(
                                if (added) R.string.clip_discover_added_cd else R.string.clip_discover_add_cd,
                            ),
                            tint = addFg,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Overflow actions menu
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.clip_discover_more_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clip_discover_play_full)) },
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onPlayFull()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_to_playlist)) },
                        leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onOpenMultiPicker()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (isLiked) R.string.clip_discover_unlike else R.string.clip_discover_like,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = null,
                                tint = if (isLiked) AccentRed else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onToggleLike()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_highlight_video)) },
                        leadingIcon = { Icon(Icons.Rounded.Movie, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onShareHighlight()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clip_discover_save_drop)) },
                        leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onSaveDropBookmark()
                        },
                    )
                    if (!song.artistId.isNullOrBlank()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.open_artist)) },
                            leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onOpenArtist()
                            },
                        )
                    }
                    if (!isSearching) {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clip_discover_dismiss)) },
                            leadingIcon = { Icon(Icons.Rounded.NotInterested, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onDismiss()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clip_discover_mute_artist)) },
                            leadingIcon = { Icon(Icons.Rounded.Block, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onMuteArtist()
                            },
                        )
                    }
                }
            }
        }

        // Expandable mini YouTube Most Replayed heatmap scrubber + quick actions for active preview
        AnimatedVisibility(
            visible = isActive && playback != null,
            enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            if (playback != null) {
                val trackDur = playback.trackDurationMs.takeIf { it > 0L }
                    ?: highlight?.durationMs?.takeIf { it > 0L }
                    ?: song.durationMillis()
                ExpandableHeatmapScrubber(
                    heatmap = highlight?.heatmap,
                    lyrics = lyrics,
                    clipStartMs = playback.clipStartMs,
                    clipDurationMs = playback.clipDurationMs,
                    elapsedMs = playback.elapsedMs,
                    trackDurationMs = trackDur,
                    error = playback.error,
                    showDismiss = !isSearching,
                    suggestedMatch = recommendation.suggestedPlaylist.takeIf { signedIn && !hasTargetPlaylist },
                    onSeekFraction = onSeekFraction,
                    onPlayFull = onPlayFull,
                    onDismiss = onDismiss,
                    onQuickAddSuggested = onQuickAddSuggested,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
internal fun clipReasonLabel(reason: RecommendationReason): String = when (reason) {
    is RecommendationReason.PlaylistFit -> stringResource(
        R.string.clip_discover_reason_playlist_fit,
        reason.playlistTitle,
        reason.matchPercent,
    )
    RecommendationReason.StrongHook -> stringResource(R.string.clip_discover_reason_strong_hook)
    is RecommendationReason.SimilarToArtist -> stringResource(
        R.string.clip_discover_reason_similar_artist,
        reason.artistName,
    )
    is RecommendationReason.CrossPlatformGem -> stringResource(
        R.string.clip_discover_reason_cross_platform,
        reason.artistName,
    )
    is RecommendationReason.DeepCut -> stringResource(
        R.string.clip_discover_reason_deep_cut,
        reason.artistName,
    )
    is RecommendationReason.TimeOfDayVibe -> stringResource(
        when (reason.slot) {
            TimeSlot.MORNING -> R.string.clip_discover_reason_time_morning
            TimeSlot.DAY -> R.string.clip_discover_reason_time_day
            TimeSlot.EVENING -> R.string.clip_discover_reason_time_evening
            TimeSlot.NIGHT -> R.string.clip_discover_reason_time_night
        },
    )
    RecommendationReason.SessionAdapted -> stringResource(R.string.clip_discover_reason_session)
    RecommendationReason.TrendingMatch -> stringResource(R.string.clip_discover_reason_trending)
    RecommendationReason.FreshDiscovery -> stringResource(R.string.clip_discover_reason_fresh)
}

@Composable
private fun CircularClipProgressRing(
    progress: Float,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 80),
        label = "ringProgress",
    )
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 2.6.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = Color.White.copy(alpha = 0.28f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = AccentRed,
                startAngle = -90f,
                sweepAngle = 360f * animatedProgress,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Interactive mini YouTube Most Replayed sparkline curve with live 2-line synced lyrics (U2). */
@Composable
private fun ExpandableHeatmapScrubber(
    heatmap: Heatmap?,
    lyrics: List<LyricLine>?,
    clipStartMs: Long,
    clipDurationMs: Long,
    elapsedMs: Long,
    trackDurationMs: Long,
    error: String?,
    showDismiss: Boolean,
    suggestedMatch: PlaylistMatch?,
    onSeekFraction: (Float) -> Unit,
    onPlayFull: () -> Unit,
    onDismiss: () -> Unit,
    onQuickAddSuggested: (PlaylistMatch) -> Unit,
    modifier: Modifier = Modifier,
) {
    val positionMs = clipStartMs + elapsedMs
    val lyricSnippet = remember(lyrics, positionMs / 150L) {
        lyrics?.let { ClipLyricMatcher.snippetAt(it, positionMs) }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (error != null) {
            Text(
                text = stringResource(R.string.clip_discover_preview_error),
                style = MaterialTheme.typography.labelSmall,
                color = AccentRed,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        // U2: Live 2-line synced lyrics snippet above the heatmap bar
        if (lyricSnippet != null) {
            AnimatedContent(
                targetState = lyricSnippet,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "rowSyncedLyrics",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) { active ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = active.currentLine,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!active.nextLine.isNullOrBlank()) {
                        Text(
                            text = active.nextLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        ClipHeatmapBar(
            heatmap = heatmap,
            clipStartMs = clipStartMs,
            clipDurationMs = clipDurationMs,
            elapsedMs = elapsedMs,
            trackDurationMs = trackDurationMs,
            darkSurface = false,
            onSeekFraction = onSeekFraction,
        )

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${formatMillis(clipStartMs)} – ${formatMillis(clipStartMs + clipDurationMs)}" +
                    if (trackDurationMs > 0L) "  /  ${formatMillis(trackDurationMs)}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showDismiss) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(percent = 50))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NotInterested,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = stringResource(R.string.clip_discover_dismiss),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(percent = 50))
                        .clickable(onClick = onPlayFull)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.clip_discover_play_full),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        // A2: One-tap smart playlist match pill when no target playlist is manually pinned
        if (suggestedMatch != null) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(AccentRed.copy(alpha = 0.14f))
                    .border(0.5.dp, AccentRed.copy(alpha = 0.45f), RoundedCornerShape(percent = 50))
                    .clickable { onQuickAddSuggested(suggestedMatch) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlaylistAdd,
                    contentDescription = null,
                    tint = AccentRed,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(
                        R.string.clip_discover_suggest_playlist_chip,
                        suggestedMatch.playlistTitle,
                        suggestedMatch.matchPercent,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = AccentRed,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Shared interactive Most-Replayed heatmap scrubber bar used in both List and Reels modes. */
@Composable
internal fun ClipHeatmapBar(
    heatmap: Heatmap?,
    clipStartMs: Long,
    clipDurationMs: Long,
    elapsedMs: Long,
    trackDurationMs: Long,
    darkSurface: Boolean,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bars = remember(heatmap) { resampleHeatmap(heatmap, BAR_COUNT) }
    val light = !darkSurface && MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val inactiveBarColor = when {
        darkSurface -> Color.White.copy(alpha = 0.24f)
        light -> Color.Black.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.20f)
    }
    val windowBarColor = AccentRed.copy(alpha = 0.48f)
    val playedBarColor = AccentRed
    val cursorColor = if (light) Color.Black else Color.White

    val safeDuration = trackDurationMs.coerceAtLeast(clipStartMs + clipDurationMs).coerceAtLeast(1L)
    val windowStartFrac = (clipStartMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val windowEndFrac = ((clipStartMs + clipDurationMs).toFloat() / safeDuration).coerceIn(windowStartFrac, 1f)
    val playheadFrac = ((clipStartMs + elapsedMs).toFloat() / safeDuration).coerceIn(windowStartFrac, windowEndFrac)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    darkSurface -> Color.White.copy(alpha = 0.10f)
                    light -> Color.Black.copy(alpha = 0.04f)
                    else -> Color.White.copy(alpha = 0.05f)
                },
            )
            .pointerInput(trackDurationMs) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(trackDurationMs) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val count = bars.size
            val gap = 2.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.5.dp.toPx())
            val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

            for (i in 0 until count) {
                val frac = i.toFloat() / (count - 1).coerceAtLeast(1)
                val amplitude = bars[i].coerceIn(0.18f, 1f)
                val h = size.height * amplitude
                val x = i * (barWidth + gap)
                val y = size.height - h
                val color = when {
                    frac in windowStartFrac..playheadFrac -> playedBarColor
                    frac in windowStartFrac..windowEndFrac -> windowBarColor
                    else -> inactiveBarColor
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, h),
                    cornerRadius = corner,
                )
            }

            val cursorX = (playheadFrac * size.width).coerceIn(0f, size.width)
            drawLine(
                color = cursorColor,
                start = Offset(cursorX, 0f),
                end = Offset(cursorX, size.height),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Compact modal sheet to pin which playlist the 1-tap '+' button targets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetPlaylistPickerSheet(
    playlists: List<UserPlaylist>,
    loading: Boolean,
    selected: UserPlaylist?,
    onSelect: (UserPlaylist?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.clip_discover_target_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Text(
                text = stringResource(R.string.clip_discover_target_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
            )
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

            when {
                loading && playlists.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
                playlists.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.clip_discover_no_playlists),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp),
                    ) {
                        if (selected != null) {
                            item(key = "clear_target") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelect(null) }
                                        .padding(horizontal = 20.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.clip_discover_ask_every_time),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        items(playlists, key = { it.playlistId }) { playlist ->
                            val isSelected = selected?.playlistId == playlist.playlistId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(playlist) }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AsyncImage(
                                    model = playlist.thumbnailUrl.artworkAt(ROW_ART_PX),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (playlist.subtitle.isNotBlank()) {
                                        Text(
                                            text = playlist.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = AccentRed,
                                        modifier = Modifier.size(22.dp),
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

/** Featured hero entry card placed at the top of BitChord's Explore screen. */
@Composable
fun ClipDiscoverPromoCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val shape = RoundedCornerShape(16.dp)
    val gradient = if (light) {
        Brush.horizontalGradient(
            listOf(
                Color(0xFFFA2D48).copy(alpha = 0.14f),
                Color(0xFF7D6CE6).copy(alpha = 0.12f),
            ),
        )
    } else {
        Brush.horizontalGradient(
            listOf(
                Color(0xFFFA2D48).copy(alpha = 0.24f),
                Color(0xFF7D6CE6).copy(alpha = 0.20f),
            ),
        )
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = 14.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .background(gradient)
            .border(0.75.dp, MaterialTheme.colorScheme.outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(listOf(AccentRed, Color(0xFF8E54E9))),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = AccentRed,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.clip_discover_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.W700),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(R.string.clip_discover_promo_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ClipDiscoverSkeletonList() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(8) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(0.68f)
                            .height(15.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(0.42f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                }
                Spacer(Modifier.width(12.dp))
                ShimmerBox(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape),
                )
            }
        }
    }
}

private const val BAR_COUNT = 44

private fun resampleHeatmap(heatmap: Heatmap?, bars: Int): FloatArray {
    val src = heatmap?.intensity
    if (src.isNullOrEmpty()) {
        return FloatArray(bars) { i ->
            val t = i.toFloat() / (bars - 1).coerceAtLeast(1)
            (0.32f + 0.28f * kotlin.math.sin(t * Math.PI).toFloat()).coerceIn(0.2f, 0.7f)
        }
    }
    return FloatArray(bars) { i ->
        val from = (i * src.size) / bars
        val to = (((i + 1) * src.size) / bars).coerceAtLeast(from + 1).coerceAtMost(src.size)
        var max = 0f
        for (j in from until to) {
            if (src[j] > max) max = src[j]
        }
        0.18f + max.coerceIn(0f, 1f) * 0.82f
    }
}

private fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun moodLabelRes(mood: TopPickMood): Int = when (mood) {
    TopPickMood.ENERGY -> R.string.clip_discover_mood_energy
    TopPickMood.FEEL_GOOD -> R.string.clip_discover_mood_feel_good
    TopPickMood.RELAX -> R.string.clip_discover_mood_relax
    TopPickMood.LOVE -> R.string.clip_discover_mood_love
    TopPickMood.HEARTBREAK -> R.string.clip_discover_mood_heartbreak
    TopPickMood.FEELING_BLUE -> R.string.clip_discover_mood_sad
    TopPickMood.FOCUS -> R.string.clip_discover_mood_focus
    TopPickMood.PARTY -> R.string.clip_discover_mood_party
    TopPickMood.AFTER_HOURS -> R.string.clip_discover_mood_night
    TopPickMood.FITNESS -> R.string.clip_discover_mood_workout
    else -> R.string.clip_discover_mood_energy
}

private fun moodAccentColor(mood: TopPickMood): Color = when (mood) {
    TopPickMood.ENERGY -> Color(0xFF1EBD38)
    TopPickMood.FEEL_GOOD -> Color(0xFFD99400)
    TopPickMood.RELAX -> Color(0xFF1F93D6)
    TopPickMood.LOVE -> Color(0xFFE63E91)
    TopPickMood.HEARTBREAK -> Color(0xFFDF321E)
    TopPickMood.FEELING_BLUE -> Color(0xFF3951C6)
    TopPickMood.FOCUS -> Color(0xFFD97200)
    TopPickMood.PARTY -> Color(0xFFB62472)
    TopPickMood.AFTER_HOURS -> Color(0xFF5D3EC1)
    TopPickMood.FITNESS -> Color(0xFF6B9611)
    else -> AccentRed
}
