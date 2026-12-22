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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.playlist.CamelotKey
import com.music.bitchord.data.playlist.DjFlowMode
import com.music.bitchord.data.playlist.DjOrderResult
import com.music.bitchord.data.playlist.DuplicateReason
import com.music.bitchord.data.playlist.MissingLinkGap
import com.music.bitchord.data.playlist.MissingLinkReport
import com.music.bitchord.data.playlist.PlaylistCurator
import com.music.bitchord.data.playlist.PlaylistHealthReport
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.taste.PlaylistDnaBuilder
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.TasteSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Target playlist opened inside [PlaylistStudioSheet]. */
data class PlaylistStudioTarget(
    val browseId: String,
    val title: String,
    val songs: List<Song>,
) {
    val playlistId: String get() = browseId.removePrefix("VL")
}

private enum class StudioTab { DJ_FLOW, CLEANER, MISSING_LINK }

/**
 * Unified "Smart Playlist Studio" bottom sheet combining:
 * - P1: DJ Flow auto-sorting (Warm-up -> Peak -> Cooldown, Rising Tempo, Harmonic Camelot)
 * - P3: Playlist Cleaner & Official Audio Upgrader
 * - P4: Missing-Link Gap Diagnosis & Bridge Track Suggestions
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistStudioSheet(
    target: PlaylistStudioTarget,
    onDismiss: () -> Unit,
    onSaveDjOrder: (playlist: UserPlaylist, original: List<Song>, reordered: List<Song>, onDone: (Boolean) -> Unit) -> Unit,
    onPlayOrdered: (songs: List<Song>, title: String) -> Unit,
    onAddSongToPlaylist: (song: Song, onDone: (Boolean) -> Unit) -> Unit,
    onReloadPlaylist: () -> Unit,
    onShowNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedTab by remember { mutableStateOf(StudioTab.DJ_FLOW) }

    // Canonical playlist entries loaded from YouTube (contain setVideoId for safe reorder/remove).
    var entries by remember(target.browseId) { mutableStateOf<List<Song>>(target.songs) }
    var entriesLoaded by remember(target.browseId) { mutableStateOf(false) }
    var loadingEntries by remember(target.browseId) { mutableStateOf(true) }

    LaunchedEffect(target.browseId) {
        loadingEntries = true
        val fetched = withContext(Dispatchers.IO) {
            val list = YtMusicRepository.playlistEntries(target.browseId).getOrNull()
            val toWarm = list ?: target.songs
            toWarm.forEach { TasteBrain.loadAnalysisBlocking(it.videoId) }
            list
        }
        if (!fetched.isNullOrEmpty()) {
            entries = fetched
            entriesLoaded = true
        }
        loadingEntries = false
    }

    // P1 state
    var djMode by remember { mutableStateOf(DjFlowMode.WARMUP_PEAK_COOLDOWN) }
    var djSaving by remember { mutableStateOf(false) }
    val djResult: DjOrderResult = remember(entries, djMode, loadingEntries) {
        PlaylistCurator.orderForDjFlow(entries, djMode, TasteBrain::analysisFor)
    }

    // P3 state
    var healthReport by remember(target.browseId) { mutableStateOf<PlaylistHealthReport?>(null) }
    var healthScanning by remember { mutableStateOf(false) }
    var healthApplying by remember { mutableStateOf(false) }
    val selectedRemovals = remember(target.browseId) { mutableStateMapOf<String, Boolean>() }
    val selectedUpgrades = remember(target.browseId) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(selectedTab, entries, entriesLoaded) {
        if (selectedTab == StudioTab.CLEANER && healthReport == null && !healthScanning && !loadingEntries) {
            healthScanning = true
            val report = PlaylistCurator.scanHealthFull(entries)
            healthReport = report
            selectedRemovals.clear()
            selectedUpgrades.clear()
            report.duplicates.forEach { selectedRemovals[it.duplicate.setVideoId ?: it.duplicate.videoId] = true }
            report.brokenEntries.forEach { selectedRemovals[it.song.setVideoId ?: it.song.videoId] = true }
            report.videoUpgrades.forEach { selectedUpgrades[it.original.setVideoId ?: it.original.videoId] = true }
            healthScanning = false
        }
    }

    // P4 state
    var missingReport by remember(target.browseId) { mutableStateOf<MissingLinkReport?>(null) }
    var missingLoading by remember { mutableStateOf(false) }
    var missingRefreshNonce by remember { mutableIntStateOf(0) }
    val addedMissingIds = remember(target.browseId) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(selectedTab, missingRefreshNonce) {
        if (selectedTab == StudioTab.MISSING_LINK && (missingReport == null || missingRefreshNonce > 0) && !missingLoading) {
            missingLoading = true
            missingReport = PlaylistCurator.findMissingLinkTracks(
                playlistId = target.playlistId,
                playlistTitle = target.title,
                songs = entries,
                analysisOf = TasteBrain::loadAnalysisBlocking,
                genresOf = { artist -> runCatching { ArtistFacts.genresFor(artist) }.getOrDefault(emptyList()) },
            )
            missingLoading = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.playlist_studio_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = target.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 3 Studio Tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioTabPill(
                    label = stringResource(R.string.playlist_studio_tab_dj),
                    icon = Icons.Rounded.GraphicEq,
                    selected = selectedTab == StudioTab.DJ_FLOW,
                    onClick = { selectedTab = StudioTab.DJ_FLOW },
                    modifier = Modifier.weight(1f),
                )
                StudioTabPill(
                    label = stringResource(R.string.playlist_studio_tab_cleaner),
                    icon = Icons.Rounded.CleaningServices,
                    selected = selectedTab == StudioTab.CLEANER,
                    onClick = { selectedTab = StudioTab.CLEANER },
                    modifier = Modifier.weight(1f),
                )
                StudioTabPill(
                    label = stringResource(R.string.playlist_studio_tab_missing),
                    icon = Icons.Rounded.QueueMusic,
                    selected = selectedTab == StudioTab.MISSING_LINK,
                    onClick = { selectedTab = StudioTab.MISSING_LINK },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(12.dp))

            when (selectedTab) {
                StudioTab.DJ_FLOW -> DjFlowTabContent(
                    result = djResult,
                    selectedMode = djMode,
                    onSelectMode = { djMode = it },
                    loading = loadingEntries,
                    saving = djSaving,
                    canSaveToYoutube = entriesLoaded && entries.all { !it.setVideoId.isNullOrBlank() },
                    onPlayNow = {
                        onPlayOrdered(djResult.ordered, target.title)
                        onDismiss()
                    },
                    onSaveOrder = {
                        djSaving = true
                        val userPlaylist = UserPlaylist(
                            playlistId = target.playlistId,
                            title = target.title,
                            subtitle = "",
                            thumbnailUrl = null,
                        )
                        onSaveDjOrder(userPlaylist, entries, djResult.ordered) { ok ->
                            djSaving = false
                            if (ok) {
                                entries = djResult.ordered
                                onShowNotice(context.getString(R.string.playlist_reordered))
                                onDismiss()
                            } else {
                                onShowNotice(context.getString(R.string.reorder_failed))
                            }
                        }
                    },
                )

                StudioTab.CLEANER -> CleanerTabContent(
                    report = healthReport,
                    scanning = healthScanning || loadingEntries,
                    applying = healthApplying,
                    selectedRemovals = selectedRemovals,
                    selectedUpgrades = selectedUpgrades,
                    onToggleRemoval = { key -> selectedRemovals[key] = !(selectedRemovals[key] ?: false) },
                    onToggleUpgrade = { key -> selectedUpgrades[key] = !(selectedUpgrades[key] ?: false) },
                    onApply = {
                        val rep = healthReport ?: return@CleanerTabContent
                        healthApplying = true
                        scope.launch {
                            val toRemovePairs = ArrayList<Pair<String, String>>()
                            rep.duplicates.forEach { d ->
                                val key = d.duplicate.setVideoId ?: d.duplicate.videoId
                                if (selectedRemovals[key] == true && !d.duplicate.setVideoId.isNullOrBlank()) {
                                    toRemovePairs += d.duplicate.setVideoId!! to d.duplicate.videoId
                                }
                            }
                            rep.brokenEntries.forEach { b ->
                                val key = b.song.setVideoId ?: b.song.videoId
                                if (selectedRemovals[key] == true && !b.song.setVideoId.isNullOrBlank()) {
                                    toRemovePairs += b.song.setVideoId!! to b.song.videoId
                                }
                            }
                            val upgradesToApply = rep.videoUpgrades.filter { u ->
                                val key = u.original.setVideoId ?: u.original.videoId
                                selectedUpgrades[key] == true && !u.original.setVideoId.isNullOrBlank()
                            }

                            var fixedCount = 0
                            withContext(Dispatchers.IO) {
                                if (upgradesToApply.isNotEmpty()) {
                                    val addIds = upgradesToApply.map { it.replacement.videoId }
                                    if (YtMusicRepository.addToPlaylist(target.playlistId, addIds).isSuccess) {
                                        upgradesToApply.forEach { u ->
                                            toRemovePairs += u.original.setVideoId!! to u.original.videoId
                                            fixedCount++
                                        }
                                    }
                                }
                                if (toRemovePairs.isNotEmpty()) {
                                    if (YtMusicRepository.removeFromPlaylist(target.playlistId, toRemovePairs).isSuccess) {
                                        fixedCount += toRemovePairs.size - upgradesToApply.size
                                    }
                                }
                            }
                            healthApplying = false
                            onReloadPlaylist()
                            onShowNotice(context.getString(R.string.playlist_cleaner_done, fixedCount.coerceAtLeast(1)))
                            onDismiss()
                        }
                    },
                )

                StudioTab.MISSING_LINK -> MissingLinkTabContent(
                    report = missingReport,
                    loading = missingLoading,
                    addedIds = addedMissingIds,
                    onRefresh = { missingRefreshNonce++ },
                    onPlayTrack = { song ->
                        onPlayOrdered(listOf(song), target.title)
                    },
                    onAddTrack = { song ->
                        if (addedMissingIds[song.videoId] == true) return@MissingLinkTabContent
                        onAddSongToPlaylist(song) { ok ->
                            if (ok) {
                                addedMissingIds[song.videoId] = true
                                TasteBrain.record(song, TasteSignal.ADD_TO_PLAYLIST)
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun StudioTabPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DjFlowTabContent(
    result: DjOrderResult,
    selectedMode: DjFlowMode,
    onSelectMode: (DjFlowMode) -> Unit,
    loading: Boolean,
    saving: Boolean,
    canSaveToYoutube: Boolean,
    onPlayNow: () -> Unit,
    onSaveOrder: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // 3 DJ Flow mode chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                DjFlowMode.WARMUP_PEAK_COOLDOWN to R.string.dj_mode_arc,
                DjFlowMode.RISING_TEMPO to R.string.dj_mode_rising,
                DjFlowMode.HARMONIC_CAMELOT to R.string.dj_mode_harmonic,
            ).forEach { (mode, resId) ->
                val active = mode == selectedMode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        )
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(resId),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Summary stats card
        val summaryLine = buildString {
            append(stringResource(R.string.dj_stats_analyzed, result.analyzedCount, result.ordered.size))
            result.averageBpm?.let { append(" · ~$it BPM") }
            if (result.harmonicTransitions > 0) {
                append(" · ")
                append(stringResource(R.string.dj_stats_harmonic, result.harmonicTransitions, result.totalTransitions))
            }
        }
        Text(
            text = summaryLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        if (loading) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                itemsIndexed(result.ordered, key = { idx, s -> "${s.setVideoId ?: s.videoId}_$idx" }) { idx, song ->
                    val acoustic = remember(song.videoId) {
                        PlaylistDnaBuilder.extractAcoustic(TasteBrain.analysisFor(song.videoId))
                    }
                    val camelot = remember(acoustic?.key) { CamelotKey.parse(acoustic?.key) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyMedium,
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
                        if (acoustic != null && acoustic.bpm > 0.0) {
                            Text(
                                text = buildString {
                                    append("${acoustic.bpm.roundToInt()} BPM")
                                    camelot?.let { append(" · ${it.code()}") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPlayNow,
                enabled = result.ordered.isNotEmpty() && !saving,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.dj_play_ordered), maxLines = 1)
            }
            Button(
                onClick = onSaveOrder,
                enabled = canSaveToYoutube && result.changedPositions > 0 && !saving,
                modifier = Modifier.weight(1f),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(stringResource(R.string.dj_save_order), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun CleanerTabContent(
    report: PlaylistHealthReport?,
    scanning: Boolean,
    applying: Boolean,
    selectedRemovals: Map<String, Boolean>,
    selectedUpgrades: Map<String, Boolean>,
    onToggleRemoval: (String) -> Unit,
    onToggleUpgrade: (String) -> Unit,
    onApply: () -> Unit,
) {
    if (scanning || report == null) {
        Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.playlist_cleaner_scanning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    if (report.totalIssues == 0) {
        Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.playlist_cleaner_clean),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        return
    }

    val chosenCount = selectedRemovals.values.count { it } + selectedUpgrades.values.count { it }

    Column(modifier = Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (report.duplicates.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.playlist_cleaner_duplicates, report.duplicates.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(report.duplicates) { dup ->
                    val key = dup.duplicate.setVideoId ?: dup.duplicate.videoId
                    CleanerRow(
                        title = dup.duplicate.title,
                        subtitle = if (dup.reason == DuplicateReason.EXACT_ID) {
                            stringResource(R.string.playlist_cleaner_dup_exact)
                        } else {
                            stringResource(R.string.playlist_cleaner_dup_match, dup.kept.title)
                        },
                        checked = selectedRemovals[key] == true,
                        onToggle = { onToggleRemoval(key) },
                    )
                }
            }

            if (report.videoUpgrades.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.playlist_cleaner_upgrades, report.videoUpgrades.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(report.videoUpgrades) { up ->
                    val key = up.original.setVideoId ?: up.original.videoId
                    CleanerRow(
                        title = up.original.title,
                        subtitle = stringResource(R.string.playlist_cleaner_upgrade_to, up.replacement.title),
                        checked = selectedUpgrades[key] == true,
                        onToggle = { onToggleUpgrade(key) },
                    )
                }
            }

            if (report.brokenEntries.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.playlist_cleaner_broken, report.brokenEntries.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(report.brokenEntries) { broken ->
                    val key = broken.song.setVideoId ?: broken.song.videoId
                    CleanerRow(
                        title = broken.song.title.ifBlank { broken.song.videoId },
                        subtitle = stringResource(R.string.playlist_cleaner_broken_sub),
                        checked = selectedRemovals[key] == true,
                        onToggle = { onToggleRemoval(key) },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onApply,
            enabled = chosenCount > 0 && !applying,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (applying) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(stringResource(R.string.playlist_cleaner_apply, chosenCount))
            }
        }
    }
}

@Composable
private fun CleanerRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MissingLinkTabContent(
    report: MissingLinkReport?,
    loading: Boolean,
    addedIds: Map<String, Boolean>,
    onRefresh: () -> Unit,
    onPlayTrack: (Song) -> Unit,
    onAddTrack: (Song) -> Unit,
) {
    if (loading || report == null) {
        Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.missing_link_analyzing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val diagnosisText = when (report.analysis.gap) {
        MissingLinkGap.MID_TEMPO_BRIDGE -> stringResource(R.string.missing_link_gap_mid_tempo)
        MissingLinkGap.HIGH_ENERGY_PEAK -> stringResource(R.string.missing_link_gap_high_energy)
        MissingLinkGap.CHILL_BREATHER -> stringResource(R.string.missing_link_gap_chill)
        MissingLinkGap.ARTIST_VARIETY -> stringResource(R.string.missing_link_gap_variety)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .padding(12.dp),
        ) {
            Text(
                text = diagnosisText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (report.analysis.topGenres.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = report.analysis.topGenres.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 270.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(report.suggestions, key = { it.videoId }) { song ->
                val added = addedIds[song.videoId] == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .clickable { onPlayTrack(song) }
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(
                        model = song.thumbnailUrl?.artworkAt(ROW_ART_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            song.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            song.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onAddTrack(song) },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (added) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            ),
                    ) {
                        Icon(
                            imageVector = if (added) Icons.Rounded.Check else Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.add_to_playlist),
                            tint = if (added) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.missing_link_refresh))
        }
    }
}
