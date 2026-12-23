package com.music.bitchord.data.ai

import kotlinx.serialization.Serializable

/** Which engine produced a cached or freshly generated music report. */
@Serializable
enum class AiReportSource {
    GEMINI,
    FALLBACK,
}

/** Supported Google Gemini models selectable in BitChord AI settings. */
@Serializable
enum class GeminiModel(
    val id: String,
    val displayName: String,
) {
    FLASH_2_5("gemini-2.5-flash", "Gemini 2.5 Flash"),
    FLASH_2_5_LITE("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite"),
    FLASH_2_0("gemini-2.0-flash", "Gemini 2.0 Flash"),
    ;

    companion object {
        fun fromId(id: String?): GeminiModel =
            entries.firstOrNull { it.id == id?.trim() } ?: FLASH_2_5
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
