package com.music.bitchord.ui.clipdiscover

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.navigation.AppRoute

/**
 * Self-contained route host for [AppRoute.ClipDiscover], kept out of
 * MainActivity's main composable body (which is already near the JVM method
 * bytecode ceiling).
 */
@Composable
fun ClipDiscoverRouteHost(
    route: AppRoute.ClipDiscover,
    routeKey: Long,
    viewModel: MainViewModel,
    contentPadding: PaddingValues,
    listState: LazyListState = rememberLazyListState(),
    onPauseMainPlayer: () -> Unit,
    onPlayFullSong: (Song) -> Unit,
    onOpenPlaylistPicker: (Song) -> Unit,
    onSignIn: () -> Unit,
    onShowNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val signedIn by viewModel.signedIn.collectAsStateWithLifecycle()
    val homeState by viewModel.home.collectAsStateWithLifecycle()
    val likeOverrides by LikeState.overrides.collectAsStateWithLifecycle()

    LaunchedEffect(signedIn) {
        if (signedIn && playlists.isEmpty()) {
            viewModel.loadPlaylists()
        }
    }

    val controller = remember(routeKey) {
        ClipDiscoverController(
            context = context,
            scope = scope,
            homeShelvesProvider = { (homeState as? UiState.Success)?.data.orEmpty() },
            initialPlaylistId = route.targetPlaylistId,
            initialPlaylistTitle = route.targetPlaylistTitle,
            initialSeedSongs = route.seedSongs,
            onPauseMainPlayer = onPauseMainPlayer,
            onAddSongToPlaylist = { playlist, song, onResult ->
                viewModel.addToPlaylists(listOf(playlist), song, onResult)
            },
            onNotice = onShowNotice,
            addedMessage = { title -> context.getString(R.string.clip_discover_added_to_named, title) },
            alreadyThereMessage = { context.getString(R.string.song_already_in_playlist) },
            failedMessage = { context.getString(R.string.failed) },
            dismissedMessage = { context.getString(R.string.clip_discover_dismissed_notice) },
            mutedArtistMessage = { artist -> context.getString(R.string.clip_discover_muted_artist_notice, artist) },
        )
    }

    LaunchedEffect(playlists) {
        controller.syncPlaylists(playlists)
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller.stopPreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.dispose()
        }
    }

    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val playback by controller.playback.collectAsStateWithLifecycle()
    val highlights by controller.highlights.collectAsStateWithLifecycle()
    val lyricsMap by controller.lyrics.collectAsStateWithLifecycle()

    ClipDiscoverScreen(
        uiState = uiState,
        playback = playback,
        highlights = highlights,
        lyricsMap = lyricsMap,
        playlists = playlists,
        playlistsLoading = playlistsLoading,
        signedIn = signedIn,
        likeOverrides = likeOverrides,
        contentPadding = contentPadding,
        listState = listState,
        onSearchQueryChange = controller::onSearchQueryChange,
        onSearchSubmit = controller::submitSearch,
        onSelectTab = controller::selectTab,
        onSelectMood = controller::selectMood,
        onSelectDiscoveryMode = controller::selectDiscoveryMode,
        onRefresh = controller::refresh,
        onToggleAutoAdvance = controller::toggleAutoAdvance,
        onCycleClipDuration = controller::cycleClipDuration,
        onReelsPageSettled = controller::onReelsPageSettled,
        onSelectTargetPlaylist = { controller.selectTargetPlaylist(it) },
        onTrackTap = controller::onTrackTap,
        onSeekFraction = controller::seekWindowFraction,
        onQuickAdd = { song -> controller.quickAddToTarget(song) },
        onQuickAddSuggestedPlaylist = { song, match -> controller.quickAddToMatch(song, match) },
        onOpenMultiPlaylistPicker = { song ->
            controller.stopPreview()
            onOpenPlaylistPicker(song)
        },
        onPlayFullSong = { song ->
            controller.onPromoteToFullPlay(song)
            onPlayFullSong(song)
        },
        onToggleLike = { song, becameLiked ->
            viewModel.toggleLike(song.videoId)
            controller.onLikedSong(song, becameLiked)
        },
        onDismissSong = controller::dismissSong,
        onMuteArtist = controller::muteArtist,
        onOpenArtist = { song ->
            song.artistId?.let { id ->
                controller.stopPreview()
                viewModel.openDetail(
                    browseId = id,
                    title = song.artist,
                    subtitle = "",
                    thumbnailUrl = song.thumbnailUrl,
                    type = BrowseType.ARTIST,
                )
            }
        },
        onSignIn = onSignIn,
        onVisibleRowsChanged = controller::onVisibleRowsChanged,
        modifier = modifier,
    )
}
