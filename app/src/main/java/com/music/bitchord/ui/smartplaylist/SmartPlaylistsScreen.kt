package com.music.bitchord.ui.smartplaylist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.playlist.SmartPlaylistEngine
import com.music.bitchord.data.playlist.SmartPlaylistKind
import com.music.bitchord.data.playlist.SmartPlaylistResult
import com.music.bitchord.ui.MainViewModel

/**
 * Dynamic Auto-Updating Smart Playlists screen (P2):
 * Never Skipped · Forgotten Gems · Night Mode · Morning Energy.
 */
@Composable
fun SmartPlaylistsRouteHost(
    initialKind: SmartPlaylistKind?,
    viewModel: MainViewModel,
    contentPadding: PaddingValues,
    onPlaySongs: (songs: List<Song>, startIndex: Int, title: String) -> Unit,
    onShowNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    var selectedKind by remember(initialKind) { mutableStateOf(initialKind ?: SmartPlaylistKind.NEVER_SKIPPED) }
    var results by remember { mutableStateOf<List<SmartPlaylistResult>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(refreshNonce) {
        loading = true
        results = SmartPlaylistEngine.buildAllLive()
        loading = false
    }

    val activeResult = results.firstOrNull { it.kind == selectedKind }
    val activeSongs = activeResult?.songs.orEmpty()
    val activeTitle = smartPlaylistTitle(selectedKind)

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 4 Smart Playlist cards
            item(key = "smart_cards") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(SmartPlaylistKind.entries, key = { it.name }) { kind ->
                        val count = results.firstOrNull { it.kind == kind }?.songs?.size ?: 0
                        SmartPlaylistCard(
                            kind = kind,
                            count = count,
                            selected = kind == selectedKind,
                            onClick = { selectedKind = kind },
                        )
                    }
                }
            }

            // Active playlist header & actions
            item(key = "smart_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTitle,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Text(
                                text = smartPlaylistSubtitle(selectedKind),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { refreshNonce++ }) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.refresh),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onPlaySongs(activeSongs, 0, activeTitle) },
                            enabled = activeSongs.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.play), maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onPlaySongs(activeSongs.shuffled(), 0, activeTitle) },
                            enabled = activeSongs.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.shuffle), maxLines = 1)
                        }
                        IconButton(
                            enabled = activeSongs.isNotEmpty() && !saving,
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                            ),
                            onClick = {
                                saving = true
                                viewModel.createPlaylistWithVideoIds(
                                    title = activeTitle,
                                    privacy = PlaylistPrivacy.PRIVATE,
                                    videoIds = activeSongs.map { it.videoId },
                                    songs = activeSongs,
                                ) { _, createdTitle, _ ->
                                    saving = false
                                    onShowNotice(context.getString(R.string.smart_playlist_saved, createdTitle))
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BookmarkAdd,
                                contentDescription = stringResource(R.string.smart_playlist_save_copy),
                            )
                        }
                    }
                }
            }

            if (loading) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp))
                    }
                }
            } else if (activeSongs.isEmpty()) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.smart_playlist_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                itemsIndexed(activeSongs, key = { idx, s -> "${selectedKind.name}_${s.videoId}_$idx" }) { idx, song ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))
                            .clickable { onPlaySongs(activeSongs, idx, activeTitle) }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = song.thumbnailUrl?.artworkAt(ROW_ART_PX),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        song.durationText?.takeIf { it.isNotBlank() }?.let { dur ->
                            Text(
                                text = dur,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartPlaylistCard(
    kind: SmartPlaylistKind,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val (colors, icon) = smartPlaylistStyle(kind)
    Box(
        modifier = Modifier
            .width(156.dp)
            .height(106.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(colors))
            .border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.2f),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
            Column {
                Text(
                    text = smartPlaylistTitle(kind),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.smart_playlist_track_count, count),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.82f),
                )
            }
        }
    }
}

private fun smartPlaylistStyle(kind: SmartPlaylistKind): Pair<List<Color>, ImageVector> = when (kind) {
    SmartPlaylistKind.NEVER_SKIPPED -> listOf(Color(0xFF8E24AA), Color(0xFFE91E63)) to Icons.Rounded.Favorite
    SmartPlaylistKind.FORGOTTEN_GEMS -> listOf(Color(0xFF00695C), Color(0xFF26A69A)) to Icons.Rounded.AutoAwesome
    SmartPlaylistKind.NIGHT_MODE -> listOf(Color(0xFF1A237E), Color(0xFF3949AB)) to Icons.Rounded.Bedtime
    SmartPlaylistKind.MORNING_ENERGY -> listOf(Color(0xFFEF6C00), Color(0xFFFFA726)) to Icons.Rounded.WbSunny
}

@Composable
fun smartPlaylistTitle(kind: SmartPlaylistKind): String = when (kind) {
    SmartPlaylistKind.NEVER_SKIPPED -> stringResource(R.string.smart_playlist_never_skipped)
    SmartPlaylistKind.FORGOTTEN_GEMS -> stringResource(R.string.smart_playlist_forgotten_gems)
    SmartPlaylistKind.NIGHT_MODE -> stringResource(R.string.smart_playlist_night_mode)
    SmartPlaylistKind.MORNING_ENERGY -> stringResource(R.string.smart_playlist_morning_energy)
}

@Composable
private fun smartPlaylistSubtitle(kind: SmartPlaylistKind): String = when (kind) {
    SmartPlaylistKind.NEVER_SKIPPED -> stringResource(R.string.smart_playlist_never_skipped_desc)
    SmartPlaylistKind.FORGOTTEN_GEMS -> stringResource(R.string.smart_playlist_forgotten_gems_desc)
    SmartPlaylistKind.NIGHT_MODE -> stringResource(R.string.smart_playlist_night_mode_desc)
    SmartPlaylistKind.MORNING_ENERGY -> stringResource(R.string.smart_playlist_morning_energy_desc)
}
