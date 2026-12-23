package com.music.bitchord.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.ai.AiKeyStore
import com.music.bitchord.data.ai.AiLoadingStage
import com.music.bitchord.data.ai.AiMusicReportRepository
import com.music.bitchord.data.ai.SongAiReport
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import kotlinx.coroutines.launch

/** Bottom sheet displaying a comprehensive AI report for any song opened via menus or Song Info. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongAiReportSheet(
    song: Song,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val colors = sheetReportColors()

    val cacheRev by AiMusicReportRepository.cacheRevision.collectAsStateWithLifecycle()
    val keyRev by AiKeyStore.revision.collectAsStateWithLifecycle()
    val hasGeminiKey = remember(keyRev) { AiKeyStore.hasAnyKey() }
    val languageTag = remember(cacheRev) { AiMusicReportRepository.resolveAppLanguageTag() }

    val cached = remember(song.videoId, song.title, song.artist, languageTag, cacheRev) {
        AiMusicReportRepository.cachedSongReport(song, languageTag)
    }

    var report by remember(song.videoId, languageTag) { mutableStateOf<SongAiReport?>(cached) }
    var warning by remember(song.videoId, languageTag) { mutableStateOf<String?>(null) }
    var loading by remember(song.videoId, languageTag) { mutableStateOf(false) }
    var stage by remember(song.videoId, languageTag) { mutableStateOf(AiLoadingStage.GROUNDING) }

    val generate: (Boolean) -> Unit = { force ->
        if (!loading) {
            loading = true
            stage = AiLoadingStage.GROUNDING
            warning = null
            scope.launch {
                val outcome = AiMusicReportRepository.generateSongReport(
                    song = song,
                    forceRefresh = force,
                    languageTag = languageTag,
                    onStage = { stage = it },
                )
                report = outcome.report
                warning = outcome.warningMessage
                loading = false
            }
        }
    }

    LaunchedEffect(song.videoId, languageTag) {
        if (cached == null) {
            generate(false)
        } else {
            report = cached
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header with track art, title, settings and close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = song.thumbnailUrl?.artworkAt(ROW_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.ai_song_summary_title),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                        )
                    }
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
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
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = stringResource(R.string.ai_settings_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            val current = report ?: cached
            when {
                loading && current == null -> AiLoadingStateCard(stage = stage, colors = colors)
                current != null -> SongAiReportBody(
                    report = current,
                    colors = colors,
                    warningMessage = warning,
                    hasGeminiKey = hasGeminiKey,
                    refreshing = loading,
                    onRefresh = { generate(true) },
                    onOpenSettings = onOpenSettings,
                )
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}
