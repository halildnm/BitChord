package com.music.bitchord.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.ai.AiKeyStore
import com.music.bitchord.data.ai.AiLoadingStage
import com.music.bitchord.data.ai.AiMusicReportRepository
import com.music.bitchord.data.ai.SongAiReport
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.launch

/**
 * Dedicated Now Playing AI Summary tab/pane rendered over the blurred artwork
 * backdrop alongside Lyrics and Queue.
 *
 * Quota policy:
 * - Tapping the AI tab for the current song immediately shows the cached report
 *   or starts generating it once.
 * - If the listener skips to a different track while this tab stays open and
 *   that track is not cached, a one-tap "Generate Summary" card is shown rather
 *   than automatically spending Gemini quota on every skipped track.
 */
@Composable
fun PlayerSongAiPane(
    song: Song,
    lyrics: List<LyricLine>?,
    active: Boolean,
    onScrollingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val colors = playerGlassReportColors()

    val cacheRev by AiMusicReportRepository.cacheRevision.collectAsStateWithLifecycle()
    val keyRev by AiKeyStore.revision.collectAsStateWithLifecycle()
    val hasGeminiKey = remember(keyRev) { AiKeyStore.hasAnyKey() }
    val languageTag = remember(cacheRev) { AiMusicReportRepository.resolveAppLanguageTag() }

    val cachedReport = remember(song.videoId, song.title, song.artist, languageTag, cacheRev) {
        AiMusicReportRepository.cachedSongReport(song, languageTag)
    }

    var report by remember(song.videoId, languageTag) { mutableStateOf<SongAiReport?>(cachedReport) }
    var warning by remember(song.videoId, languageTag) { mutableStateOf<String?>(null) }
    var loading by remember(song.videoId, languageTag) { mutableStateOf(false) }
    var stage by remember(song.videoId, languageTag) { mutableStateOf(AiLoadingStage.GROUNDING) }
    var showSettings by remember { mutableStateOf(false) }
    var refreshNonce by remember(song.videoId) { mutableIntStateOf(0) }

    // Remember which track the user explicitly opened this tab on so skipped tracks don't auto-call Gemini.
    val initialOpenedSongId = remember { song.videoId }

    LaunchedEffect(cachedReport) {
        if (cachedReport != null && !loading) {
            report = cachedReport
        }
    }

    LaunchedEffect(scrollState.isScrollInProgress) {
        onScrollingChange(scrollState.isScrollInProgress)
    }

    val triggerGeneration: (Boolean) -> Unit = { force ->
        if (!loading) {
            loading = true
            stage = AiLoadingStage.GROUNDING
            warning = null
            scope.launch {
                val outcome = AiMusicReportRepository.generateSongReport(
                    song = song,
                    lyrics = lyrics,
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

    LaunchedEffect(active, song.videoId, cachedReport == null, refreshNonce) {
        if (active && cachedReport == null && report == null && !loading && song.videoId == initialOpenedSongId && refreshNonce == 0) {
            refreshNonce = 1
            triggerGeneration(false)
        }
    }

    // Hosted locally so the settings sheet renders above NowPlayingScreen's own window.
    if (showSettings) {
        AiSettingsSheet(onDismiss = { showSettings = false })
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Compact header inside the pane
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = stringResource(R.string.ai_song_summary_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.primaryText,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { showSettings = true },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.ai_settings_title),
                    tint = colors.secondaryText,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        val currentReport = report ?: cachedReport
        when {
            loading && currentReport == null -> {
                AiLoadingStateCard(stage = stage, colors = colors)
            }
            currentReport != null -> {
                SongAiReportBody(
                    report = currentReport,
                    colors = colors,
                    warningMessage = warning,
                    hasGeminiKey = hasGeminiKey,
                    refreshing = loading,
                    onRefresh = { triggerGeneration(true) },
                    onOpenSettings = { showSettings = true },
                )
            }
            else -> {
                // Shown when user skipped to a new uncached song while keeping the AI tab open.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.cardBackground)
                        .border(0.75.dp, colors.cardBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = stringResource(R.string.ai_song_summary_prompt_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryText,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.ai_song_summary_prompt_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(100.dp))
                            .background(colors.buttonBackground)
                            .clickable { triggerGeneration(false) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = colors.buttonText,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.ai_action_generate_summary),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.buttonText,
                        )
                    }
                }
            }
        }
    }
}
