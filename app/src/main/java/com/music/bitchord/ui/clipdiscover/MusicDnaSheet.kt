package com.music.bitchord.ui.clipdiscover

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.taste.CandidateSource
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.TimeSlot
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.theme.AccentRed
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Transparent "My Music DNA" panel (D1): shows what BitChord's on-device
 * [TasteBrain] has learned — acoustic texture (BPM/energy/vocal), top artists
 * & genres, circadian listening vibe, Thompson Sampling source conversion rates,
 * cached playlist DNAs, and muted-artist / reset controls.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MusicDnaSheet(
    onDismiss: () -> Unit,
) {
    val haptics = rememberHaptics()
    val revision by TasteBrain.revision.collectAsStateWithLifecycle()
    val snapshot = remember(revision) { TasteBrain.engine.snapshot() }
    val nowMs = remember(revision) { System.currentTimeMillis() }
    var confirmReset by remember { mutableStateOf(false) }

    val topArtists = remember(snapshot, nowMs) {
        snapshot.artistAffinities.entries
            .asSequence()
            .filter { it.key !in snapshot.mutedArtists }
            .map { it.key to it.value.decayedAt(nowMs) }
            .filter { it.second > 0.5 }
            .sortedByDescending { it.second }
            .take(8)
            .toList()
    }
    val topGenres = remember(snapshot, nowMs) {
        snapshot.genreAffinities.entries
            .asSequence()
            .map { it.key to it.value.decayedAt(nowMs) }
            .filter { it.second > 0.3 }
            .sortedByDescending { it.second }
            .take(10)
            .toList()
    }
    val mutedArtists = remember(snapshot) { snapshot.mutedArtists.sorted() }
    val playlistDnas = remember(snapshot) {
        snapshot.playlistDnas.values.sortedByDescending { it.trackCount }.take(6)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AccentRed.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = AccentRed,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.clip_discover_dna_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(R.string.clip_discover_dna_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 1. Acoustic Profile Card
            val acoustic = snapshot.acousticTaste
            DnaCard(
                title = stringResource(R.string.clip_discover_dna_acoustic),
                icon = Icons.Rounded.GraphicEq,
            ) {
                if (acoustic == null || acoustic.sampleCount == 0) {
                    Text(
                        text = stringResource(R.string.clip_discover_dna_acoustic_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AcousticMetricPill(
                            label = "BPM",
                            value = "${acoustic.bpmMean.roundToInt()}",
                            modifier = Modifier.weight(1f),
                        )
                        AcousticMetricPill(
                            label = stringResource(R.string.clip_discover_dna_energy),
                            value = "${(acoustic.energyMean.coerceIn(0.0, 1.0) * 100).roundToInt()}%",
                            modifier = Modifier.weight(1f),
                        )
                        AcousticMetricPill(
                            label = stringResource(R.string.clip_discover_dna_vocal),
                            value = "${(acoustic.vocalMean.coerceIn(0.0, 1.0) * 100).roundToInt()}%",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (acoustic.dominantKeys.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                R.string.clip_discover_dna_keys,
                                acoustic.dominantKeys.joinToString(" · "),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 2. Top Learned Artists & Genres
            if (topArtists.isNotEmpty() || topGenres.isNotEmpty()) {
                DnaCard(
                    title = stringResource(R.string.clip_discover_dna_taste_profile),
                    icon = Icons.Rounded.AutoAwesome,
                ) {
                    if (topGenres.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            topGenres.forEach { (genre, _) ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(AccentRed.copy(alpha = 0.14f))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = genre.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AccentRed,
                                    )
                                }
                            }
                        }
                    }
                    if (topArtists.isNotEmpty()) {
                        if (topGenres.isNotEmpty()) Spacer(Modifier.height(10.dp))
                        val maxScore = topArtists.first().second.coerceAtLeast(1.0)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            topArtists.take(5).forEach { (artist, score) ->
                                val frac = (score / maxScore).toFloat().coerceIn(0.08f, 1f)
                                DnaProgressRow(
                                    label = artist.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                                    fraction = frac,
                                    trailing = "+${score.roundToInt()}",
                                )
                            }
                        }
                    }
                }
            }

            // 3. Circadian Time-of-Day Taste (A6)
            val slotSummary = remember(snapshot, nowMs) {
                TimeSlot.entries.mapNotNull { slot ->
                    val topArtist = snapshot.slotArtists[slot].orEmpty()
                        .entries
                        .filter { it.key !in snapshot.mutedArtists }
                        .map { it.key to it.value.decayedAt(nowMs) }
                        .filter { it.second > 0.8 }
                        .maxByOrNull { it.second }
                        ?.first
                    topArtist?.let { slot to it }
                }
            }
            if (slotSummary.isNotEmpty()) {
                DnaCard(
                    title = stringResource(R.string.clip_discover_dna_time_slots),
                    icon = Icons.Rounded.Schedule,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        slotSummary.forEach { (slot, artist) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(timeSlotNameRes(slot)),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = artist.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 4. Thompson Sampling Source Hit Rates (A7)
            DnaCard(
                title = stringResource(R.string.clip_discover_dna_sources),
                icon = Icons.Rounded.QueueMusic,
            ) {
                val arms = remember(snapshot) {
                    listOf(
                        CandidateSource.YTM_MIX,
                        CandidateSource.YTM_RADIO,
                        CandidateSource.SIMILAR_ARTISTS_2HOP,
                        CandidateSource.DEEZER_RELATED,
                        CandidateSource.DEEP_CUTS,
                        CandidateSource.PLAYLIST_RADIO,
                        CandidateSource.TRENDING,
                    ).map { src ->
                        val arm = snapshot.banditArms[src]
                        src to (arm?.mean() ?: 0.35)
                    }.sortedByDescending { it.second }
                }
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    arms.forEach { (src, mean) ->
                        DnaProgressRow(
                            label = stringResource(sourceLabelRes(src)),
                            fraction = mean.toFloat().coerceIn(0.08f, 1f),
                            trailing = "${(mean * 100).roundToInt()}%",
                        )
                    }
                }
            }

            // 5. Cached Playlist DNAs (A2)
            if (playlistDnas.isNotEmpty()) {
                DnaCard(
                    title = stringResource(R.string.clip_discover_dna_playlists),
                    icon = Icons.Rounded.QueueMusic,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        playlistDnas.forEach { dna ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = dna.playlistTitle,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val tags = dna.genreWeights.keys.take(3).joinToString(" · ")
                                    if (tags.isNotEmpty()) {
                                        Text(
                                            text = tags,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                dna.acoustic?.let { acc ->
                                    Text(
                                        text = "${acc.bpmMean.roundToInt()} BPM",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AccentRed,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 6. Muted Artists Management
            if (mutedArtists.isNotEmpty()) {
                DnaCard(
                    title = stringResource(R.string.clip_discover_dna_muted_artists),
                    icon = Icons.Rounded.Close,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        mutedArtists.forEach { artist ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(percent = 50))
                                    .clickable {
                                        haptics.play(Haptic.Select)
                                        TasteBrain.unmuteArtist(artist)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = artist.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.clip_discover_dna_unmute),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

            // 7. Reset Taste Profile button (2-step confirm)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (confirmReset) AccentRed.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable {
                        if (confirmReset) {
                            haptics.play(Haptic.ToggleOff)
                            TasteBrain.resetProfile()
                            confirmReset = false
                        } else {
                            haptics.play(Haptic.Tap)
                            confirmReset = true
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = if (confirmReset) AccentRed else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (confirmReset) R.string.clip_discover_dna_reset_confirm
                        else R.string.clip_discover_dna_reset,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (confirmReset) AccentRed else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DnaCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
            .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = AccentRed,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.W700),
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        content()
    }
}

@Composable
private fun AcousticMetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.W700),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DnaProgressRow(
    label: String,
    fraction: Float,
    trailing: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(AccentRed),
            )
        }
    }
}

private fun timeSlotNameRes(slot: TimeSlot): Int = when (slot) {
    TimeSlot.MORNING -> R.string.clip_discover_slot_morning
    TimeSlot.DAY -> R.string.clip_discover_slot_day
    TimeSlot.EVENING -> R.string.clip_discover_slot_evening
    TimeSlot.NIGHT -> R.string.clip_discover_slot_night
}

private fun sourceLabelRes(source: CandidateSource): Int = when (source) {
    CandidateSource.YTM_MIX -> R.string.clip_discover_src_mix
    CandidateSource.YTM_RADIO -> R.string.clip_discover_src_radio
    CandidateSource.SIMILAR_ARTISTS_2HOP -> R.string.clip_discover_src_two_hop
    CandidateSource.DEEZER_RELATED -> R.string.clip_discover_src_deezer
    CandidateSource.DEEP_CUTS -> R.string.clip_discover_src_deep_cuts
    CandidateSource.PLAYLIST_RADIO -> R.string.clip_discover_src_playlist
    CandidateSource.TRENDING -> R.string.clip_discover_src_trending
    CandidateSource.MOOD_STATION -> R.string.clip_discover_src_mood
}
