package com.music.bitchord.ui.ai

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.ai.AiKeyStore
import com.music.bitchord.data.ai.AiLoadingStage
import com.music.bitchord.data.ai.AiMusicReportRepository
import com.music.bitchord.data.ai.ArtistAiReport
import com.music.bitchord.data.ai.ArtistReportContext
import com.music.bitchord.ui.theme.ArtworkPalette
import kotlinx.coroutines.launch

/**
 * Inline AI Artist Report card embedded directly inside the artist profile page.
 * Shows a compact on-demand "Generate Report" prompt until requested, then
 * renders the full expanded report inline right on the profile (cached locally).
 */
@Composable
fun ArtistAiReportCard(
    context: ArtistReportContext,
    nameSettled: Boolean,
    palette: ArtworkPalette,
    onOpenAiSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!nameSettled || context.name.isBlank()) return

    val scope = rememberCoroutineScope()
    val colors = artworkPaletteReportColors(palette)
    val cacheRev by AiMusicReportRepository.cacheRevision.collectAsStateWithLifecycle()
    val keyRev by AiKeyStore.revision.collectAsStateWithLifecycle()
    val hasGeminiKey = remember(keyRev) { AiKeyStore.hasAnyKey() }
    val languageTag = remember(cacheRev) { AiMusicReportRepository.resolveAppLanguageTag() }

    val cached = remember(context.browseId, context.name, languageTag, cacheRev) {
        AiMusicReportRepository.cachedArtistReport(context, languageTag)
    }

    var report by remember(context.browseId, context.name, languageTag) {
        mutableStateOf<ArtistAiReport?>(cached)
    }
    var warning by remember(context.browseId, context.name, languageTag) {
        mutableStateOf<String?>(null)
    }
    var loading by remember(context.browseId, context.name, languageTag) {
        mutableStateOf(false)
    }
    var stage by remember(context.browseId, context.name, languageTag) {
        mutableStateOf(AiLoadingStage.GROUNDING)
    }
    // Expanded by default so once generated or cached, the full report is directly visible on the profile.
    var expanded by remember(context.browseId, context.name) { mutableStateOf(true) }

    LaunchedEffect(cached) {
        if (cached != null && !loading) {
            report = cached
        }
    }

    val generate: (Boolean) -> Unit = { force ->
        if (!loading) {
            loading = true
            expanded = true
            stage = AiLoadingStage.GROUNDING
            warning = null
            scope.launch {
                val outcome = AiMusicReportRepository.generateArtistReport(
                    context = context,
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

    val activeReport = report ?: cached

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.cardBackground)
            .border(0.75.dp, colors.cardBorder, RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.ai_artist_report_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.primaryText,
                )
                if (activeReport == null && !loading) {
                    Text(
                        text = stringResource(R.string.ai_artist_report_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                    )
                }
            }
            IconButton(
                onClick = onOpenAiSettings,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.ai_settings_title),
                    tint = colors.secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (activeReport != null) {
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = stringResource(if (expanded) R.string.less else R.string.more),
                        tint = colors.primaryText,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        when {
            loading && activeReport == null -> {
                AiLoadingStateCard(stage = stage, colors = colors)
            }
            activeReport != null && expanded -> {
                ArtistAiReportBody(
                    report = activeReport,
                    colors = colors,
                    warningMessage = warning,
                    hasGeminiKey = hasGeminiKey,
                    refreshing = loading,
                    onRefresh = { generate(true) },
                    onOpenSettings = onOpenAiSettings,
                )
            }
            activeReport == null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(100.dp))
                            .background(colors.buttonBackground)
                            .clickable { generate(false) }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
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
                            text = stringResource(R.string.ai_action_generate_report),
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
