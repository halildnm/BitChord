package com.music.bitchord.ui.clipdiscover

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NotInterested
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PLAYER_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.taste.PlaylistMatch
import com.music.bitchord.data.taste.RankedRecommendation
import com.music.bitchord.data.taste.RecommendationReason
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.player.CanvasArtworkPlayer
import com.music.bitchord.ui.player.MeshGradientBackground
import com.music.bitchord.ui.player.rememberArtworkColors
import com.music.bitchord.ui.replay.year.HighlightInfo
import com.music.bitchord.ui.theme.AccentRed
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val REELS_ADDED_GREEN = Color(0xFF30D158)

/**
 * Fullscreen Instagram-Reels / TikTok style highlight swipe discovery overlay (U1).
 *
 * - Vertical swipe: move cleanly to next/previous track with near-zero latency
 *   thanks to [ClipPreviewPlayer.primeNext].
 * - Horizontal swipe right: 1-tap add to target playlist (+10 taste signal).
 * - Horizontal swipe left: dismiss track (-15 negative signal & live rerank).
 * - Center overlay: animated artwork / looping Canvas + live 2-line synced lyrics (U2).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipReelsOverlay(
    items: List<RankedRecommendation>,
    initialIndex: Int,
    playback: PreviewPlaybackState,
    highlights: Map<String, HighlightInfo>,
    lyricsMap: Map<String, List<LyricLine>>,
    targetPlaylist: UserPlaylist?,
    inTargetPlaylistIds: Set<String>,
    addingVideoIds: Set<String>,
    likeOverrides: Map<String, LikeStatus>,
    autoAdvance: Boolean,
    clipDurationMs: Long,
    signedIn: Boolean,
    onClose: () -> Unit,
    onPageSettled: (index: Int, song: Song) -> Unit,
    onTogglePlayPause: (Song) -> Unit,
    onSeekFraction: (Float) -> Unit,
    onQuickAdd: (Song) -> Unit,
    onQuickAddSuggested: (Song, PlaylistMatch) -> Unit,
    onOpenMultiPicker: (Song) -> Unit,
    onDismissSong: (Song) -> Unit,
    onPlayFullSong: (Song) -> Unit,
    onToggleLike: (Song, Boolean) -> Unit,
    onOpenTargetPicker: () -> Unit,
    onToggleAutoAdvance: () -> Unit,
    onCycleClipDuration: () -> Unit,
    onShareHighlight: (Song, Long?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)

    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val animatedCanvasEnabled by AppSettings.animatedCanvas.collectAsStateWithLifecycle()

    if (items.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.clip_discover_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.8f),
            )
        }
        return
    }

    val safeInitial = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { items.size })

    // Trigger highlight preview + pre-buffer next page whenever settled page changes.
    LaunchedEffect(pagerState.settledPage, items.size) {
        val idx = pagerState.settledPage.coerceIn(0, items.lastIndex)
        items.getOrNull(idx)?.let { rec ->
            onPageSettled(idx, rec.song)
        }
    }

    // Keep pager aligned if auto-advance moved playback onto the next track.
    LaunchedEffect(playback.activeVideoId, autoAdvance) {
        if (!autoAdvance) return@LaunchedEffect
        val activeId = playback.activeVideoId ?: return@LaunchedEffect
        val targetIdx = items.indexOfFirst { it.song.videoId == activeId }
        if (targetIdx >= 0 && targetIdx != pagerState.currentPage) {
            pagerState.animateScrollToPage(targetIdx)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        VerticalPager(
            state = pagerState,
            key = { index -> items.getOrNull(index)?.song?.videoId ?: "empty_$index" },
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { pageIndex ->
            val rec = items.getOrNull(pageIndex) ?: return@VerticalPager
            val song = rec.song
            val isCurrentPage = pagerState.currentPage == pageIndex
            val isActiveAudio = playback.activeVideoId == song.videoId
            val highlight = highlights[song.videoId]
            val songLyrics = lyricsMap[song.videoId]
            val isAdded = song.videoId in inTargetPlaylistIds
            val isAdding = song.videoId in addingVideoIds
            val isLiked = likeOverrides[song.videoId] == LikeStatus.LIKE

            ReelsTrackPage(
                rec = rec,
                isCurrentPage = isCurrentPage,
                playback = if (isActiveAudio) playback else null,
                highlight = highlight,
                lyrics = songLyrics,
                animatedCanvasEnabled = animatedCanvasEnabled,
                isAdded = isAdded,
                isAdding = isAdding,
                isLiked = isLiked,
                signedIn = signedIn,
                hasTargetPlaylist = targetPlaylist != null,
                onTapTogglePause = {
                    haptics.play(if (isActiveAudio && playback.isPlaying) Haptic.Pause else Haptic.Resume)
                    onTogglePlayPause(song)
                },
                onSeekFraction = onSeekFraction,
                onSwipeOrTapAdd = {
                    haptics.play(Haptic.Select)
                    if (targetPlaylist != null) {
                        onQuickAdd(song)
                        if (pageIndex + 1 < items.size) {
                            scope.launch { pagerState.animateScrollToPage(pageIndex + 1) }
                        }
                    } else if (signedIn) {
                        onOpenMultiPicker(song)
                    }
                },
                onLongPressAdd = {
                    haptics.play(Haptic.Tap)
                    onOpenMultiPicker(song)
                },
                onQuickAddSuggested = { match ->
                    haptics.play(Haptic.Select)
                    onQuickAddSuggested(song, match)
                },
                onSwipeOrTapDismiss = {
                    haptics.play(Haptic.ToggleOff)
                    onDismissSong(song)
                },
                onPlayFull = {
                    haptics.play(Haptic.Resume)
                    onPlayFullSong(song)
                },
                onToggleLike = {
                    haptics.play(Haptic.Select)
                    onToggleLike(song, !isLiked)
                },
                onShareHighlight = {
                    val startMs = if (isActiveAudio) playback.clipStartMs else highlight?.start?.startMs
                    onShareHighlight(song, startMs)
                },
            )
        }

        // Top floating overlay chrome (Close, Target Playlist, Clip Duration, Auto-Next)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .clickable {
                        haptics.play(Haptic.Tap)
                        onClose()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.clip_discover_reels_exit),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Compact Target Playlist pill
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(Color.Black.copy(alpha = 0.48f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(percent = 50))
                    .clickable {
                        haptics.play(Haptic.Tap)
                        onOpenTargetPicker()
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = targetPlaylist?.title ?: stringResource(R.string.clip_discover_choose_target),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Clip length selector pill (15s / 20s / 30s)
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(Color.Black.copy(alpha = 0.48f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(percent = 50))
                    .clickable {
                        haptics.play(Haptic.Select)
                        onCycleClipDuration()
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "${(clipDurationMs / 1000L)}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }

            // Auto-advance toggle
            val autoBg by animateColorAsState(
                targetValue = if (autoAdvance) AccentRed else Color.Black.copy(alpha = 0.48f),
                label = "reelsAutoBg",
            )
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(autoBg)
                    .border(0.5.dp, if (autoAdvance) AccentRed else Color.White.copy(alpha = 0.18f), CircleShape)
                    .clickable {
                        haptics.play(if (autoAdvance) Haptic.ToggleOff else Haptic.ToggleOn)
                        onToggleAutoAdvance()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.clip_discover_auto_next),
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReelsTrackPage(
    rec: RankedRecommendation,
    isCurrentPage: Boolean,
    playback: PreviewPlaybackState?,
    highlight: HighlightInfo?,
    lyrics: List<LyricLine>?,
    animatedCanvasEnabled: Boolean,
    isAdded: Boolean,
    isAdding: Boolean,
    isLiked: Boolean,
    signedIn: Boolean,
    hasTargetPlaylist: Boolean,
    onTapTogglePause: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onSwipeOrTapAdd: () -> Unit,
    onLongPressAdd: () -> Unit,
    onQuickAddSuggested: (PlaylistMatch) -> Unit,
    onSwipeOrTapDismiss: () -> Unit,
    onPlayFull: () -> Unit,
    onToggleLike: () -> Unit,
    onShareHighlight: () -> Unit,
) {
    val song = rec.song
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 108.dp.toPx() }
    val dragX = remember(song.videoId) { Animatable(0f) }

    val palette = rememberArtworkColors(song.artworkAt(CARD_ART_PX))
    var canvas by remember(song.videoId) { mutableStateOf<CanvasArtwork?>(null) }

    LaunchedEffect(song.videoId, isCurrentPage, animatedCanvasEnabled) {
        if (isCurrentPage && animatedCanvasEnabled && canvas == null) {
            canvas = runCatching { CanvasRepository.canvasFor(song) }.getOrNull()
        }
    }

    val swipeProgress = (dragX.value / swipeThresholdPx).coerceIn(-1f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(song.videoId) {
                detectTapGestures(onTap = { onTapTogglePause() })
            }
            .pointerInput(song.videoId) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            dragX.snapTo((dragX.value + dragAmount).coerceIn(-swipeThresholdPx * 1.4f, swipeThresholdPx * 1.4f))
                        }
                    },
                    onDragEnd = {
                        val current = dragX.value
                        scope.launch {
                            when {
                                current >= swipeThresholdPx -> {
                                    dragX.animateTo(swipeThresholdPx * 1.5f, tween(140))
                                    onSwipeOrTapAdd()
                                    dragX.snapTo(0f)
                                }
                                current <= -swipeThresholdPx -> {
                                    dragX.animateTo(-swipeThresholdPx * 1.5f, tween(140))
                                    onSwipeOrTapDismiss()
                                    dragX.snapTo(0f)
                                }
                                else -> {
                                    dragX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch { dragX.animateTo(0f, spring()) }
                    },
                )
            },
    ) {
        // Dynamic artwork mesh backdrop
        MeshGradientBackground(
            palette = palette,
            trackKey = song.videoId,
            modifier = Modifier.fillMaxSize(),
        )

        // Looping Apple/Spotify/Tidal Canvas motion video when available
        canvas?.let { clip ->
            if (isCurrentPage) {
                CanvasArtworkPlayer(
                    canvas = clip,
                    isPlaying = playback?.isPlaying ?: true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Readability gradient scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.50f),
                        0.38f to Color.Black.copy(alpha = 0.22f),
                        0.72f to Color.Black.copy(alpha = 0.68f),
                        1f to Color.Black.copy(alpha = 0.90f),
                    ),
                ),
        )

        // Foreground card sliding gently with horizontal swipe
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 64.dp, bottom = 20.dp, start = 20.dp, end = 20.dp)
                .offset { IntOffset((dragX.value * 0.45f).roundToInt(), 0) }
                .graphicsLayer {
                    rotationZ = swipeProgress * 4.5f
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.6f))

            // Centered Album Cover + Play/Pause State Indicator
            Box(
                modifier = Modifier
                    .size(228.dp)
                    .shadow(22.dp, RoundedCornerShape(22.dp))
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .thumbnailBorder(RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = song.artworkAt(PLAYER_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (playback != null && (playback.isLoading || !playback.isPlaying)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.36f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (playback.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(38.dp),
                                strokeWidth = 3.dp,
                                color = Color.White,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(56.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            // U2: Live 2-Line Synced Lyrics Panel
            val positionMs = playback?.let { it.clipStartMs + it.elapsedMs } ?: (highlight?.start?.startMs ?: 0L)
            val snippet = remember(lyrics, positionMs / 150L) {
                lyrics?.let { ClipLyricMatcher.snippetAt(it, positionMs) }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (snippet != null) {
                    AnimatedContent(
                        targetState = snippet,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically { it / 3 }) togetherWith
                                (fadeOut(tween(160)) + slideOutVertically { -it / 3 })
                        },
                        label = "reelsLyrics",
                    ) { active ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(
                                text = active.currentLine,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.W700,
                                    fontSize = 17.sp,
                                ),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!active.nextLine.isNullOrBlank()) {
                                Text(
                                    text = active.nextLine,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.56f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            // Reason badge (A8) + Song Title + Artist
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(percent = 50))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val hot = rec.reason is RecommendationReason.StrongHook ||
                        rec.reason is RecommendationReason.PlaylistFit
                    Icon(
                        imageVector = if (hot) Icons.Rounded.LocalFireDepartment else Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (hot) AccentRed else Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = clipReasonLabel(rec.reason),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(8.dp))

                Text(
                    text = song.title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.W800),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                // A2: Auto-suggested playlist pill if no target playlist is pinned
                val match = rec.suggestedPlaylist.takeIf { signedIn && !hasTargetPlaylist }
                if (match != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(AccentRed.copy(alpha = 0.25f))
                            .border(0.5.dp, AccentRed.copy(alpha = 0.65f), RoundedCornerShape(percent = 50))
                            .clickable { onQuickAddSuggested(match) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlaylistAdd,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string.clip_discover_suggest_playlist_chip,
                                match.playlistTitle,
                                match.matchPercent,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Interactive Mini Heatmap Scrubber (dark-surface styled)
            val trackDur = playback?.trackDurationMs?.takeIf { it > 0L }
                ?: highlight?.durationMs?.takeIf { it > 0L }
                ?: song.durationMillis()
            val clipStart = playback?.clipStartMs ?: (highlight?.start?.startMs ?: 0L)
            val clipLen = playback?.clipDurationMs ?: ClipWindowMath.DEFAULT_CLIP_DURATION_MS
            val elapsed = playback?.elapsedMs ?: 0L

            ClipHeatmapBar(
                heatmap = highlight?.heatmap,
                clipStartMs = clipStart,
                clipDurationMs = clipLen,
                elapsedMs = elapsed,
                trackDurationMs = trackDur,
                darkSurface = true,
                onSeekFraction = onSeekFraction,
            )

            Spacer(Modifier.height(16.dp))

            // Bottom Action Controls: Dismiss · Play Full · Like · Add to Playlist
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Dismiss button
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable(onClick = onSwipeOrTapDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotInterested,
                        contentDescription = stringResource(R.string.clip_discover_dismiss),
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }

                // Play Full Song pill
                Row(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Color.White.copy(alpha = 0.16f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(percent = 50))
                        .clickable(onClick = onPlayFull)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.clip_discover_play_full),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }

                // D2: 15s Highlight Video Share button
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable(onClick = onShareHighlight),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = stringResource(R.string.share_highlight_video),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }

                // Like button
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable(onClick = onToggleLike),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = stringResource(
                            if (isLiked) R.string.clip_discover_unlike else R.string.clip_discover_like,
                        ),
                        tint = if (isLiked) AccentRed else Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }

                // Primary 1-tap Add to Playlist button (long press for multi-picker)
                val addBg by animateColorAsState(
                    targetValue = if (isAdded) REELS_ADDED_GREEN else AccentRed,
                    label = "reelsAddBg",
                )
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(addBg)
                        .combinedClickable(
                            onClick = onSwipeOrTapAdd,
                            onLongClick = onLongPressAdd,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        isAdding -> CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.2.dp,
                            color = Color.White,
                        )
                        else -> Icon(
                            imageVector = if (isAdded) Icons.Rounded.Check else Icons.Rounded.Add,
                            contentDescription = stringResource(
                                if (isAdded) R.string.clip_discover_added_cd else R.string.clip_discover_add_cd,
                            ),
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.clip_discover_reels_swipe_hint),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.48f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Visual swipe stamp feedback overlays
        val absSwipe = abs(swipeProgress)
        if (absSwipe > 0.18f) {
            val isRight = swipeProgress > 0f
            Box(
                modifier = Modifier
                    .align(if (isRight) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 24.dp)
                    .alpha(((absSwipe - 0.18f) / 0.6f).coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (isRight) REELS_ADDED_GREEN else Color(0xFFD93025))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isRight) Icons.Rounded.PlaylistAdd else Icons.Rounded.NotInterested,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(
                            if (isRight) R.string.clip_discover_add_cd else R.string.clip_discover_dismiss,
                        ),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.W700),
                        color = Color.White,
                    )
                }
            }
        }
    }
}
