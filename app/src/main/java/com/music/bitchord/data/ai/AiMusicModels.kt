package com.music.bitchord.data.ai

import kotlinx.serialization.Serializable

/** Which engine produced a cached or freshly generated music report. */
@Serializable
enum class AiReportSource {
    GEMINI,
    FALLBACK,
}

/** Supported Google Gemini models selectable in BitChord AI settings (all Free-tier compatible). */
@Serializable
enum class GeminiModel(
    val id: String,
    val displayName: String,
    val defaultThinkingLevel: String,
) {
    FLASH_3_5_LITE("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "MINIMAL"),
    HELIUM("gemini-helium", "Gemini Helium", "LOW"),
    FLASH_3_8("gemini-3.8-flash", "Gemini 3.8 Flash", "LOW"),
    FLASH_3_6("gemini-3.6-flash", "Gemini 3.6 Flash", "LOW"),
    ;

    companion object {
        val DEFAULT: GeminiModel = FLASH_3_5_LITE

        /**
         * Resolves a saved model ID, automatically migrating retired/deprecated
         * Gemini 2.0 / 2.5 IDs to [DEFAULT] (`gemini-3.5-flash-lite`).
         */
        fun fromId(id: String?): GeminiModel {
            val cleaned = id?.trim().orEmpty()
            return entries.firstOrNull { it.id == cleaned } ?: DEFAULT
        }

        fun displayNameFor(id: String?): String {
            val cleaned = id?.trim().orEmpty()
            if (cleaned.isEmpty()) return DEFAULT.displayName
            return entries.firstOrNull { it.id == cleaned }?.displayName ?: cleaned
        }

        /** Selected model first, followed by active free-tier peers for 404/503/429 failover. */
        fun fallbackOrder(preferred: GeminiModel): List<GeminiModel> =
            (listOf(preferred) + entries).distinct()
    }
}

/** Structured AI report describing a song's genre, story, significance, and musical craft. */
@Serializable
data class SongAiReport(
    val cacheKey: String,
    val videoId: String,
    val title: String,
    val artist: String,
    val languageTag: String,
    val generatedAtMs: Long,
    val source: AiReportSource,
    val modelId: String? = null,
    val primaryGenre: String,
    val subgenres: List<String> = emptyList(),
    val era: String? = null,
    val moodTags: List<String> = emptyList(),
    val overview: String,
    val significance: String,
    val musicalAnalysis: String,
    val lyricalThemes: String? = null,
    val similarVibe: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
)

/** Structured AI report describing an artist's genre identity, history, influence, and milestones. */
@Serializable
data class ArtistAiReport(
    val cacheKey: String,
    val browseId: String,
    val artistName: String,
    val languageTag: String,
    val generatedAtMs: Long,
    val source: AiReportSource,
    val modelId: String? = null,
    val primaryGenre: String,
    val subgenres: List<String> = emptyList(),
    val origin: String? = null,
    val activeYears: String? = null,
    val overview: String,
    val significance: String,
    val musicalStyle: String,
    val keyMilestones: List<String> = emptyList(),
    val funFacts: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
)

/** Artist page metadata passed from the artist profile UI into grounding and synthesis. */
data class ArtistReportContext(
    val browseId: String,
    val name: String,
    val youtubeBio: String? = null,
    val subscriberCount: String? = null,
    val monthlyListeners: String? = null,
    val topSongs: List<String> = emptyList(),
    val albums: List<String> = emptyList(),
)

/** Progress stages surfaced while generating a report. */
enum class AiLoadingStage {
    GROUNDING,
    SYNTHESIZING,
}

/** Where the currently active Gemini API key came from. */
enum class AiKeyOrigin {
    USER_CUSTOM,
    BUILD_CONFIG,
    NONE,
}

/** Result of testing a Gemini API key and model combination. */
sealed interface AiConnectionTestResult {
    data object Success : AiConnectionTestResult
    data class Failure(
        val reason: String,
        val httpCode: Int? = null,
    ) : AiConnectionTestResult
}
