package com.music.bitchord.data.ai

import android.content.Context
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class GenerationOutcome<T>(
    val report: T,
    val warningMessage: String? = null,
)

/**
 * Single orchestrator for BitChord's AI song summaries and artist profile
 * reports: checks cache first, deduplicates concurrent in-flight requests,
 * gathers free open-source grounding facts, invokes Gemini when a key is
 * available, and falls back gracefully to [FallbackReportBuilder] otherwise.
 */
object AiMusicReportRepository {
    private const val TAG = "BitChordAiRepo"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightSongs = ConcurrentHashMap<String, Deferred<GenerationOutcome<SongAiReport>>>()
    private val inFlightArtists = ConcurrentHashMap<String, Deferred<GenerationOutcome<ArtistAiReport>>>()

    val cacheRevision: StateFlow<Int> get() = AiReportCache.revision

    fun init(context: Context) {
        AiReportCache.init(context)
    }

    fun resolveAppLanguageTag(): String {
        val appTag = runCatching {
            AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
        }.getOrNull()
        return appTag?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().toLanguageTag().ifBlank { "en" }
    }

    fun cachedSongReport(
        song: Song,
        languageTag: String = resolveAppLanguageTag(),
    ): SongAiReport? = AiReportCache.getSong(AiReportCacheEngine.songKey(song, languageTag))

    fun cachedArtistReport(
        context: ArtistReportContext,
        languageTag: String = resolveAppLanguageTag(),
    ): ArtistAiReport? = AiReportCache.getArtist(
        AiReportCacheEngine.artistKey(context.browseId, context.name, languageTag),
    )

    suspend fun generateSongReport(
        song: Song,
        lyrics: List<LyricLine>? = null,
        forceRefresh: Boolean = false,
        languageTag: String = resolveAppLanguageTag(),
        onStage: (AiLoadingStage) -> Unit = {},
    ): GenerationOutcome<SongAiReport> {
        val cacheKey = AiReportCacheEngine.songKey(song, languageTag)
        if (!forceRefresh) {
            AiReportCache.getSong(cacheKey)?.let { cached ->
                return GenerationOutcome(report = cached)
            }
        }

        val existing = inFlightSongs[cacheKey]
        if (existing != null && existing.isActive) {
            return existing.await()
        }

        val deferred = scope.async {
            onStage(AiLoadingStage.GROUNDING)
            val facts = MusicKnowledgeGrounding.collectForSong(song, lyrics, languageTag)
            val apiKey = AiKeyStore.effectiveApiKey()
            val model = AiKeyStore.selectedModel.value

            if (apiKey.isNotBlank()) {
                onStage(AiLoadingStage.SYNTHESIZING)
                val geminiOutcome = runCatching {
                    GeminiAiClient.generateSongReport(
                        apiKey = apiKey,
                        model = model,
                        cacheKey = cacheKey,
                        facts = facts,
                        languageTag = languageTag,
                    )
                }
                return@async geminiOutcome.fold(
                    onSuccess = { report ->
                        AiReportCache.putSong(report)
                        GenerationOutcome(report = report)
                    },
                    onFailure = { err ->
                        Log.w(TAG, "Gemini song report failed for ${song.title}, using fallback", err)
                        val fallback = FallbackReportBuilder.buildSongReport(cacheKey, facts, languageTag)
                        AiReportCache.putSong(fallback)
                        val warning = formatWarning(err, languageTag)
                        GenerationOutcome(report = fallback, warningMessage = warning)
                    },
                )
            }

            val fallback = FallbackReportBuilder.buildSongReport(cacheKey, facts, languageTag)
            AiReportCache.putSong(fallback)
            GenerationOutcome(report = fallback)
        }

        inFlightSongs[cacheKey] = deferred
        return try {
            deferred.await()
        } finally {
            inFlightSongs.remove(cacheKey, deferred)
        }
    }

    suspend fun generateArtistReport(
        context: ArtistReportContext,
        forceRefresh: Boolean = false,
        languageTag: String = resolveAppLanguageTag(),
        onStage: (AiLoadingStage) -> Unit = {},
    ): GenerationOutcome<ArtistAiReport> {
        val cacheKey = AiReportCacheEngine.artistKey(context.browseId, context.name, languageTag)
        if (!forceRefresh) {
            AiReportCache.getArtist(cacheKey)?.let { cached ->
                return GenerationOutcome(report = cached)
            }
        }

        val existing = inFlightArtists[cacheKey]
        if (existing != null && existing.isActive) {
            return existing.await()
        }

        val deferred = scope.async {
            onStage(AiLoadingStage.GROUNDING)
            val facts = MusicKnowledgeGrounding.collectForArtist(context, languageTag)
            val apiKey = AiKeyStore.effectiveApiKey()
            val model = AiKeyStore.selectedModel.value

            if (apiKey.isNotBlank()) {
                onStage(AiLoadingStage.SYNTHESIZING)
                val geminiOutcome = runCatching {
                    GeminiAiClient.generateArtistReport(
                        apiKey = apiKey,
                        model = model,
                        cacheKey = cacheKey,
                        facts = facts,
                        languageTag = languageTag,
                    )
                }
                return@async geminiOutcome.fold(
                    onSuccess = { report ->
                        AiReportCache.putArtist(report)
                        GenerationOutcome(report = report)
                    },
                    onFailure = { err ->
                        Log.w(TAG, "Gemini artist report failed for ${context.name}, using fallback", err)
                        val fallback = FallbackReportBuilder.buildArtistReport(cacheKey, facts, languageTag)
                        AiReportCache.putArtist(fallback)
                        val warning = formatWarning(err, languageTag)
                        GenerationOutcome(report = fallback, warningMessage = warning)
                    },
                )
            }

            val fallback = FallbackReportBuilder.buildArtistReport(cacheKey, facts, languageTag)
            AiReportCache.putArtist(fallback)
            GenerationOutcome(report = fallback)
        }

        inFlightArtists[cacheKey] = deferred
        return try {
            deferred.await()
        } finally {
            inFlightArtists.remove(cacheKey, deferred)
        }
    }

    private fun formatWarning(error: Throwable, languageTag: String): String {
        val tr = languageTag.trim().lowercase(Locale.ROOT).startsWith("tr")
        val code = (error as? GeminiApiException)?.httpCode
        return when (code) {
            400, 401, 403 -> if (tr) {
                "Gemini API anahtarı geçersiz veya yetkisiz. Açık kaynak özeti gösteriliyor."
            } else {
                "Gemini API key appears invalid or unauthorized. Showing open-source summary."
            }
            429 -> if (tr) {
                "Gemini kotası geçici olarak doldu. Açık kaynak özeti gösteriliyor."
            } else {
                "Gemini quota limit reached temporarily. Showing open-source summary."
            }
            else -> if (tr) {
                "Gemini yanıt veremedi; açık kaynak özeti gösteriliyor."
            } else {
                "Gemini was unavailable; showing open-source summary."
            }
        }
    }
}
