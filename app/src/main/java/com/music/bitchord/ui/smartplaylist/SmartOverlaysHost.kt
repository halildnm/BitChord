package com.music.bitchord.ui.smartplaylist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.playlist.SmartPlaylistKind
import com.music.bitchord.ui.bookmarks.TrackBookmarkSheet
import com.music.bitchord.ui.bookmarks.TrackBookmarkTarget
import com.music.bitchord.ui.player.AndroidLyricsShareSheet
import com.music.bitchord.ui.player.HighlightShareBuilder
import com.music.bitchord.ui.player.LyricsShareRequest
import com.music.bitchord.widget.QuickLaunchDeepLink
import dev.chrisbanes.haze.HazeState

/** Pending 15-second Highlight Share Video job (D2). */
data class HighlightShareTarget(
    val song: Song,
    val customStartMs: Long? = null,
    val cachedLyrics: List<LyricLine>? = null,
)

/**
 * Standalone overlay host kept outside [BitChordApp] so MainActivity stays well
 * under the 64 KB JVM bytecode ceiling.
 *
 * Hosts:
 * - QuickDiscoverWidget deep links (D4)
 * - PlaylistStudioSheet (P1, P3, P4)
 * - TrackBookmarkSheet (D3)
 * - 15-second Highlight Video Share sheet (D2)
 */
@Composable
fun SmartOverlaysHost(
    hazeState: HazeState,
    studioTarget: PlaylistStudioTarget?,
    bookmarkTarget: TrackBookmarkTarget?,
    highlightShareTarget: HighlightShareTarget?,
    onDismissStudio: () -> Unit,
    onDismissBookmark: () -> Unit,
    onDismissHighlightShare: () -> Unit,
    onOpenHighlightShare: (HighlightShareTarget) -> Unit,
    onSaveDjOrder: (UserPlaylist, List<Song>, List<Song>, (Boolean) -> Unit) -> Unit,
    onPlayOrdered: (List<Song>, String) -> Unit,
    onAddSongToTargetPlaylist: (PlaylistStudioTarget, Song, (Boolean) -> Unit) -> Unit,
    onReloadPlaylist: (String) -> Unit,
    onSeekCurrentTrack: (Long) -> Unit,
    onQuickLaunchClipDiscover: () -> Unit,
    onQuickLaunchNightMode: () -> Unit,
    onShowNotice: (String) -> Unit,
    aiSongTarget: Song? = null,
    showAiSettings: Boolean = false,
    onDismissAiSong: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {},
    onDismissAiSettings: () -> Unit = {},
) {
    // D4: Home-screen widget deep-link consumer
    val pendingLaunch by QuickLaunchDeepLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLaunch) {
        when (pendingLaunch) {
            QuickLaunchDeepLink.Target.CLIP_DISCOVER -> {
                QuickLaunchDeepLink.clear()
                onQuickLaunchClipDiscover()
            }
            QuickLaunchDeepLink.Target.NIGHT_MODE -> {
                QuickLaunchDeepLink.clear()
                onQuickLaunchNightMode()
            }
            null -> Unit
        }
    }

    // P1 + P3 + P4: Playlist Studio
    studioTarget?.let { target ->
        PlaylistStudioSheet(
            target = target,
            onDismiss = onDismissStudio,
            onSaveDjOrder = onSaveDjOrder,
            onPlayOrdered = onPlayOrdered,
            onAddSongToPlaylist = { song, cb -> onAddSongToTargetPlaylist(target, song, cb) },
            onReloadPlaylist = { onReloadPlaylist(target.browseId) },
            onShowNotice = onShowNotice,
        )
    }

    // D3: Track Drop / Memory Bookmarks
    bookmarkTarget?.let { target ->
        TrackBookmarkSheet(
            target = target,
            onDismiss = onDismissBookmark,
            onSeekTo = onSeekCurrentTrack,
            onShareHighlightFrom = { song, ms ->
                onOpenHighlightShare(HighlightShareTarget(song = song, customStartMs = ms))
            },
        )
    }

    // D2: 15-second Highlight Video Share
    highlightShareTarget?.let { target ->
        HighlightShareDialogHost(
            target = target,
            hazeState = hazeState,
            onDismiss = onDismissHighlightShare,
        )
    }

    // AI Song Summary bottom sheet
    aiSongTarget?.let { song ->
        com.music.bitchord.ui.ai.SongAiReportSheet(
            song = song,
            onOpenSettings = {
                onDismissAiSong()
                onOpenAiSettings()
            },
            onDismiss = onDismissAiSong,
        )
    }

    // AI Settings sheet (Gemini API key, model & cache)
    if (showAiSettings) {
        com.music.bitchord.ui.ai.AiSettingsSheet(
            onDismiss = onDismissAiSettings,
        )
    }
}

/**
 * Reusable dialog host that resolves the 15s highlight + synced lyrics and
 * presents BitChord's native [AndroidLyricsShareSheet] (usable from both
 * MainActivity and ClipDiscoverScreen).
 */
@Composable
fun HighlightShareDialogHost(
    target: HighlightShareTarget,
    hazeState: HazeState,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var request by remember(target) { mutableStateOf<LyricsShareRequest?>(null) }

    LaunchedEffect(target) {
        request = HighlightShareBuilder.buildRequest(
            context = context,
            song = target.song,
            customStartMs = target.customStartMs,
            cachedLyrics = target.cachedLyrics,
        )
    }

    val ready = request
    if (ready != null) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(Modifier.fillMaxSize()) {
                AndroidLyricsShareSheet(
                    hazeState = hazeState,
                    request = ready,
                    onDismiss = onDismiss,
                )
            }
        }
    } else {
        Dialog(onDismissRequest = onDismiss) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.highlight_video_preparing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
