package com.music.bitchord.ui.ai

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.ai.AiLoadingStage
import com.music.bitchord.data.ai.AiReportSource
import com.music.bitchord.data.ai.ArtistAiReport
import com.music.bitchord.data.ai.GeminiModel
import com.music.bitchord.data.ai.SongAiReport
import com.music.bitchord.ui.theme.AccentRed
import com.music.bitchord.ui.theme.ArtworkPalette

/** Color tokens letting the same report sections adapt to Player glass, Artist palette, or M3 sheets. */
data class AiReportSurfaceColors(
    val cardBackground: Color,
    val cardBorder: Color,
    val calloutBackground: Color,
    val calloutBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val accent: Color,
    val chipBackground: Color,
    val chipText: Color,
    val buttonBackground: Color,
    val buttonText: Color,
)

@Composable
fun playerGlassReportColors(): AiReportSurfaceColors = AiReportSurfaceColors(
    cardBackground = Color.White.copy(alpha = 0.11f),
    cardBorder = Color.White.copy(alpha = 0.16f),
    calloutBackground = Color.White.copy(alpha = 0.16f),
    calloutBorder = Color.White.copy(alpha = 0.34f),
    primaryText = Color.White,
    secondaryText = Color.White.copy(alpha = 0.74f),
    accent = Color.White,
    chipBackground = Color.White.copy(alpha = 0.16f),
    chipText = Color.White,
    buttonBackground = Color.White.copy(alpha = 0.92f),
    buttonText = Color.Black,
)

@Composable
fun artworkPaletteReportColors(palette: ArtworkPalette): AiReportSurfaceColors = AiReportSurfaceColors(
    cardBackground = palette.elevated.copy(alpha = 0.72f),
    cardBorder = palette.onBackground.copy(alpha = 0.12f),
    calloutBackground = palette.accent.copy(alpha = 0.16f),
    calloutBorder = palette.accent.copy(alpha = 0.38f),
    primaryText = palette.onBackground,
    secondaryText = palette.onBackgroundVariant,
    accent = palette.accent,
    chipBackground = palette.onBackground.copy(alpha = 0.10f),
    chipText = palette.onBackground,
    buttonBackground = palette.accent,
    buttonText = if (palette.accent.red * 0.299f + palette.accent.green * 0.587f + palette.accent.blue * 0.114f > 0.55f) {
        Color.Black
    } else {
        Color.White
    },
)

@Composable
fun sheetReportColors(): AiReportSurfaceColors = AiReportSurfaceColors(
    cardBackground = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    cardBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
    calloutBackground = AccentRed.copy(alpha = 0.12f),
    calloutBorder = AccentRed.copy(alpha = 0.35f),
    primaryText = MaterialTheme.colorScheme.onSurface,
    secondaryText = MaterialTheme.colorScheme.onSurfaceVariant,
    accent = AccentRed,
    chipBackground = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
    chipText = MaterialTheme.colorScheme.onSurface,
    buttonBackground = MaterialTheme.colorScheme.primary,
    buttonText = MaterialTheme.colorScheme.onPrimary,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongAiReportBody(
    report: SongAiReport,
    colors: AiReportSurfaceColors,
    warningMessage: String?,
    hasGeminiKey: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AiGenreBadgesRow(
            primaryGenre = report.primaryGenre,
            subgenres = report.subgenres,
            extraChips = listOfNotNull(report.era) + report.moodTags,
            colors = colors,
        )

        AiReportSectionBlock(
            icon = Icons.Rounded.MenuBook,
            title = stringResource(R.string.ai_section_overview),
            body = report.overview,
            colors = colors,
        )

        AiSignificanceCallout(
            title = stringResource(R.string.ai_section_song_significance),
            body = report.significance,
            colors = colors,
        )

        if (report.musicalAnalysis.isNotBlank()) {
            AiReportSectionBlock(
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.ai_section_musical_analysis),
                body = report.musicalAnalysis,
                colors = colors,
            )
        }

        report.lyricalThemes?.takeIf { it.isNotBlank() }?.let { themes ->
            AiReportSectionBlock(
                icon = Icons.Rounded.MusicNote,
                title = stringResource(R.string.ai_section_lyrical_themes),
                body = themes,
                colors = colors,
            )
        }

        if (report.similarVibe.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .border(0.75.dp, colors.cardBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.ai_section_similar_vibe),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryText,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    report.similarVibe.forEach { vibe ->
                        Text(
                            text = vibe,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.chipText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(100.dp))
                                .background(colors.chipBackground)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        AiReportFooterBar(
            source = report.source,
            modelId = report.modelId,
            sources = report.sources,
            warningMessage = warningMessage,
            hasGeminiKey = hasGeminiKey,
            refreshing = refreshing,
            onRefresh = onRefresh,
            onOpenSettings = onOpenSettings,
            colors = colors,
        )
    }
}

@Composable
fun ArtistAiReportBody(
    report: ArtistAiReport,
    colors: AiReportSurfaceColors,
    warningMessage: String?,
    hasGeminiKey: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AiGenreBadgesRow(
            primaryGenre = report.primaryGenre,
            subgenres = report.subgenres,
            extraChips = listOfNotNull(report.origin, report.activeYears),
            colors = colors,
        )

        AiReportSectionBlock(
            icon = Icons.Rounded.MenuBook,
            title = stringResource(R.string.ai_section_artist_overview),
            body = report.overview,
            colors = colors,
        )

        AiSignificanceCallout(
            title = stringResource(R.string.ai_section_artist_significance),
            body = report.significance,
            colors = colors,
        )

        if (report.musicalStyle.isNotBlank()) {
            AiReportSectionBlock(
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.ai_section_musical_style),
                body = report.musicalStyle,
                colors = colors,
            )
        }

        if (report.keyMilestones.isNotEmpty()) {
            AiBulletListBlock(
                icon = Icons.Rounded.Timeline,
                title = stringResource(R.string.ai_section_milestones),
                items = report.keyMilestones,
                colors = colors,
            )
        }

        if (report.funFacts.isNotEmpty()) {
            AiBulletListBlock(
                icon = Icons.Rounded.Lightbulb,
                title = stringResource(R.string.ai_section_fun_facts),
                items = report.funFacts,
                colors = colors,
            )
        }

        AiReportFooterBar(
            source = report.source,
            modelId = report.modelId,
            sources = report.sources,
            warningMessage = warningMessage,
            hasGeminiKey = hasGeminiKey,
            refreshing = refreshing,
            onRefresh = onRefresh,
            onOpenSettings = onOpenSettings,
            colors = colors,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiGenreBadgesRow(
    primaryGenre: String,
    subgenres: List<String>,
    extraChips: List<String>,
    colors: AiReportSurfaceColors,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = primaryGenre,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colors.buttonText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(100.dp))
                .background(colors.buttonBackground)
                .padding(horizontal = 11.dp, vertical = 5.dp),
        )
        (subgenres + extraChips)
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals(primaryGenre, ignoreCase = true) }
            .distinctBy { it.lowercase() }
            .take(7)
            .forEach { chip ->
                Text(
                    text = chip,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.chipText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(100.dp))
                        .background(colors.chipBackground)
                        .border(0.5.dp, colors.cardBorder, RoundedCornerShape(100.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
    }
}

@Composable
fun AiSignificanceCallout(
    title: String,
    body: String,
    colors: AiReportSurfaceColors,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.calloutBackground)
            .border(1.dp, colors.calloutBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.primaryText,
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
            color = colors.primaryText.copy(alpha = 0.94f),
        )
    }
}

@Composable
fun AiReportSectionBlock(
    icon: ImageVector,
    title: String,
    body: String,
    colors: AiReportSurfaceColors,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.cardBackground)
            .border(0.75.dp, colors.cardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
            color = colors.primaryText.copy(alpha = 0.90f),
        )
    }
}

@Composable
fun AiBulletListBlock(
    icon: ImageVector,
    title: String,
    items: List<String>,
    colors: AiReportSurfaceColors,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.cardBackground)
            .border(0.75.dp, colors.cardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
            )
        }
        items.forEach { line ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                )
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                    color = colors.primaryText.copy(alpha = 0.90f),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun AiLoadingStateCard(
    stage: AiLoadingStage,
    colors: AiReportSurfaceColors,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.cardBackground)
            .border(0.75.dp, colors.cardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(26.dp),
            strokeWidth = 2.5.dp,
            color = colors.accent,
        )
        Text(
            text = stringResource(
                when (stage) {
                    AiLoadingStage.GROUNDING -> R.string.ai_loading_grounding
                    AiLoadingStage.SYNTHESIZING -> R.string.ai_loading_synthesizing
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colors.primaryText,
        )
    }
}

@Composable
fun AiReportFooterBar(
    source: AiReportSource,
    modelId: String?,
    sources: List<String>,
    warningMessage: String?,
    hasGeminiKey: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    colors: AiReportSurfaceColors,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!warningMessage.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.cardBackground)
                    .border(0.75.dp, colors.calloutBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = warningMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primaryText,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (source == AiReportSource.GEMINI) {
                        val modelLabel = GeminiModel.fromId(modelId).displayName
                        stringResource(R.string.ai_badge_gemini, modelLabel)
                    } else {
                        stringResource(R.string.ai_badge_fallback)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText.copy(alpha = 0.88f),
                )
                if (sources.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.ai_sources_label, sources.joinToString(" · ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(100.dp))
                    .background(colors.chipBackground)
                    .border(0.5.dp, colors.cardBorder, RoundedCornerShape(100.dp))
                    .clickable(enabled = !refreshing, onClick = onRefresh)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.75.dp,
                        color = colors.primaryText,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.ai_action_refresh),
                        tint = colors.primaryText,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = stringResource(
                        if (source == AiReportSource.FALLBACK && hasGeminiKey) {
                            R.string.ai_action_enrich_gemini
                        } else {
                            R.string.ai_action_refresh
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText,
                    maxLines = 1,
                )
            }
        }

        if (source == AiReportSource.FALLBACK && !hasGeminiKey) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.calloutBackground)
                    .border(0.75.dp, colors.calloutBorder, RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(17.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_add_key_prompt_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryText,
                    )
                    Text(
                        text = stringResource(R.string.ai_add_key_prompt_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                    )
                }
            }
        }
    }
}
