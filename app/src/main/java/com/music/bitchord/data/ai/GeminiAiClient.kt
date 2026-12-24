package com.music.bitchord.data.ai

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class GeminiApiException(
    val httpCode: Int?,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Lightweight REST client for Google Gemini `generateContent` using OkHttp and
 * strict JSON structured outputs. Sends the API key strictly in the
 * `x-goog-api-key` header (never in query URLs).
 */
object GeminiAiClient {
    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client by lazy {
        Http.transportClient.newBuilder()
            .callTimeout(45, TimeUnit.SECONDS)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    private data class RawGenerationResult(
        val text: String,
        val modelId: String,
        val finishReason: String?,
    )

    suspend fun generateSongReport(
        apiKey: String,
        model: GeminiModel,
        cacheKey: String,
        facts: SongGroundingFacts,
        languageTag: String,
    ): SongAiReport = withContext(Dispatchers.IO) {
        val outputLanguage = displayLanguageName(languageTag)
        val systemInstruction = """
            You are an expert music historian, critic, and analyst inside the BitChord music app.
            Write the entire JSON report strictly in $outputLanguage using natural, engaging, accurate prose.
            Ground your facts in the provided metadata, credits, MusicBrainz, and Wikipedia extracts.
            Do NOT fabricate exact release dates, chart positions, awards, or producer names if unsure or absent from context.
            Clearly explain:
            1) Exact genre, subgenres, era, and mood tags.
            2) A rich, thorough overview & story behind the song.
            3) Why the song is SIGNIFICANT in the artist's discography, its genre, or music culture/history.
            4) Musical arrangement, production style, instrumentation, and atmosphere.
            5) Lyrical themes (if relevant/known or hinted by the excerpt; empty string if purely instrumental/unknown).
            6) 3-5 similar vibe artists or tracks as concise strings.
        """.trimIndent()

        val userPrompt = buildSongPrompt(facts, outputLanguage)
        val result = executeWithFailover(
            apiKey = apiKey,
            preferredModel = model,
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            schema = songResponseSchema(),
        )
        parseSongReportJson(
            rawText = result.text,
            cacheKey = cacheKey,
            facts = facts,
            languageTag = languageTag,
            modelId = result.modelId,
        )
    }

    suspend fun generateArtistReport(
        apiKey: String,
        model: GeminiModel,
        cacheKey: String,
        facts: ArtistGroundingFacts,
        languageTag: String,
    ): ArtistAiReport = withContext(Dispatchers.IO) {
        val outputLanguage = displayLanguageName(languageTag)
        val systemInstruction = """
            You are an expert music historian, critic, and biographer inside the BitChord music app.
            Write the entire JSON report strictly in $outputLanguage using natural, engaging, accurate prose.
            Ground your facts in the provided YouTube Music bio, discography, MusicBrainz, and Wikipedia extracts.
            Do NOT fabricate exact dates, awards, or member names if unsure or absent from context.
            Clearly explain:
            1) Primary genre, subgenres, origin city/country, and active years.
            2) A comprehensive overview and career arc.
            3) Why this artist is SIGNIFICANT and influential in music history or their scene.
            4) Signature musical style, vocal/instrumental traits, and recurring themes.
            5) 3-5 key career milestones / standout releases.
            6) 2-4 verified interesting facts or listening notes.
        """.trimIndent()

        val userPrompt = buildArtistPrompt(facts, outputLanguage)
        val result = executeWithFailover(
            apiKey = apiKey,
            preferredModel = model,
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            schema = artistResponseSchema(),
        )
        parseArtistReportJson(
            rawText = result.text,
            cacheKey = cacheKey,
            facts = facts,
            languageTag = languageTag,
            modelId = result.modelId,
        )
    }

    /**
     * Lightweight real `generateContent` check to validate both the API key and
     * actual generation access for the selected model (metadata GET alone can
     * return 200 on retired/restricted models).
     */
    suspend fun testConnection(apiKey: String, model: GeminiModel): AiConnectionTestResult =
        withContext(Dispatchers.IO) {
            val cleaned = apiKey.trim()
            if (cleaned.isEmpty()) {
                return@withContext AiConnectionTestResult.Failure("API key is empty")
            }
            val payload = buildJsonObject {
                putJsonArray("contents") {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                add(buildJsonObject { put("text", "Reply with OK") })
                            }
                        },
                    )
                }
                putJsonObject("generationConfig") {
                    put("maxOutputTokens", 64)
                    putJsonObject("thinkingConfig") {
                        put("thinkingLevel", model.defaultThinkingLevel)
                    }
                }
            }
            val request = Request.Builder()
                .url("$BASE_URL/${model.id}:generateContent")
                .header("x-goog-api-key", cleaned)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            runCatching {
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        AiConnectionTestResult.Success
                    } else {
                        AiConnectionTestResult.Failure(
                            reason = extractGeminiErrorMessage(body) ?: "HTTP $code",
                            httpCode = code,
                        )
                    }
                }
            }.getOrElse { err ->
                AiConnectionTestResult.Failure(err.message ?: err.javaClass.simpleName)
            }
        }

    private fun executeWithFailover(
        apiKey: String,
        preferredModel: GeminiModel,
        systemInstruction: String,
        userPrompt: String,
        schema: JsonObject,
    ): RawGenerationResult {
        val candidates = GeminiModel.fallbackOrder(preferredModel)
        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                return executeSingleModel(
                    apiKey = apiKey,
                    model = candidate,
                    systemInstruction = systemInstruction,
                    userPrompt = userPrompt,
                    schema = schema,
                    includeThinkingConfig = true,
                )
            } catch (err: GeminiApiException) {
                lastError = err
                // Defensive retry once without thinkingConfig if a model returns a non-key 400.
                if (err.httpCode == 400 && err.message?.contains("API key", ignoreCase = true) != true) {
                    try {
                        return executeSingleModel(
                            apiKey = apiKey,
                            model = candidate,
                            systemInstruction = systemInstruction,
                            userPrompt = userPrompt,
                            schema = schema,
                            includeThinkingConfig = false,
                        )
                    } catch (retryErr: GeminiApiException) {
                        lastError = retryErr
                    }
                }
                // Fail fast on invalid/unauthorized keys; fail over across free-tier peers on 404/429/5xx.
                val retryableAcrossModels = err.httpCode in setOf(404, 429, 500, 502, 503, 504)
                if (!retryableAcrossModels) {
                    throw err
                }
            }
        }
        throw lastError ?: GeminiApiException(null, "All Gemini models failed")
    }

    private fun executeSingleModel(
        apiKey: String,
        model: GeminiModel,
        systemInstruction: String,
        userPrompt: String,
        schema: JsonObject,
        includeThinkingConfig: Boolean,
    ): RawGenerationResult {
        val payload = buildRequestPayload(
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            schema = schema,
            thinkingLevel = if (includeThinkingConfig) model.defaultThinkingLevel else null,
        )
        val request = Request.Builder()
            .url("$BASE_URL/${model.id}:generateContent")
            .header("x-goog-api-key", apiKey.trim())
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractGeminiErrorMessage(body) ?: "HTTP ${response.code}"
                throw GeminiApiException(response.code, detail)
            }
            val finishReason = extractFinishReason(body)
            val text = extractCandidateText(body)
                ?: throw GeminiApiException(
                    response.code,
                    "Empty response from Gemini${finishReason?.let { " ($it)" }.orEmpty()}",
                )
            return RawGenerationResult(text = text, modelId = model.id, finishReason = finishReason)
        }
    }

    internal fun extractCandidateText(responseBody: String): String? {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return null
        val parts = root["candidates"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?: return null
        // Skip internal reasoning parts ("thought": true) on thinking-capable models.
        val text = parts.mapNotNull { it as? JsonObject }
            .filter { it["thought"]?.jsonPrimitive?.contentOrNull != "true" }
            .mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
            .joinToString("")
            .trim()
        return text.takeIf { it.isNotBlank() }
    }

    internal fun extractFinishReason(responseBody: String): String? =
        runCatching {
            json.parseToJsonElement(responseBody).jsonObject["candidates"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("finishReason")?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

    internal fun extractGeminiErrorMessage(responseBody: String): String? =
        runCatching {
            json.parseToJsonElement(responseBody).jsonObject["error"]
                ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

    internal fun stripCodeFences(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.substringAfter('\n', text)
            if (text.endsWith("```")) {
                text = text.dropLast(3)
            }
            text = text.trim()
        }
        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        return if (firstBrace >= 0 && lastBrace > firstBrace) {
            text.substring(firstBrace, lastBrace + 1)
        } else {
            text
        }
    }

    internal fun parseSongReportJson(
        rawText: String,
        cacheKey: String,
        facts: SongGroundingFacts,
        languageTag: String,
        modelId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): SongAiReport {
        val obj = runCatching {
            json.parseToJsonElement(stripCodeFences(rawText)).jsonObject
        }.getOrElse { err ->
            throw GeminiApiException(null, "Malformed Gemini JSON for song report", err)
        }

        val overview = obj.str("overview").orEmpty()
        val significance = obj.str("significance").orEmpty()
        if (overview.isBlank() && significance.isBlank()) {
            throw GeminiApiException(null, "Incomplete Gemini song report")
        }

        val primaryGenre = obj.str("primaryGenre")
            ?: facts.artistGenres.firstOrNull()
            ?: facts.recordingInfo?.tags?.firstOrNull()
            ?: "Music"

        return SongAiReport(
            cacheKey = cacheKey,
            videoId = facts.song.videoId,
            title = facts.song.title,
            artist = facts.song.artist,
            languageTag = languageTag,
            generatedAtMs = nowMs,
            source = AiReportSource.GEMINI,
            modelId = modelId,
            primaryGenre = primaryGenre,
            subgenres = obj.strList("subgenres").ifEmpty { facts.artistGenres.drop(1) }.take(4),
            era = obj.str("era") ?: facts.releaseDate?.take(4),
            moodTags = obj.strList("moodTags").take(5),
            overview = overview.ifBlank { significance },
            significance = significance.ifBlank { overview },
            musicalAnalysis = obj.str("musicalAnalysis").orEmpty(),
            lyricalThemes = obj.str("lyricalThemes"),
            similarVibe = obj.strList("similarVibe").take(6),
            sources = (facts.sourceLabels() + listOf("Gemini")).distinct(),
        )
    }

    internal fun parseArtistReportJson(
        rawText: String,
        cacheKey: String,
        facts: ArtistGroundingFacts,
        languageTag: String,
        modelId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ArtistAiReport {
        val obj = runCatching {
            json.parseToJsonElement(stripCodeFences(rawText)).jsonObject
        }.getOrElse { err ->
            throw GeminiApiException(null, "Malformed Gemini JSON for artist report", err)
        }

        val overview = obj.str("overview").orEmpty()
        val significance = obj.str("significance").orEmpty()
        if (overview.isBlank() && significance.isBlank()) {
            throw GeminiApiException(null, "Incomplete Gemini artist report")
        }

        val primaryGenre = obj.str("primaryGenre")
            ?: facts.cachedGenres.firstOrNull()
            ?: facts.artistInfo?.genres?.firstOrNull()
            ?: "Music"

        return ArtistAiReport(
            cacheKey = cacheKey,
            browseId = facts.context.browseId,
            artistName = facts.context.name,
            languageTag = languageTag,
            generatedAtMs = nowMs,
            source = AiReportSource.GEMINI,
            modelId = modelId,
            primaryGenre = primaryGenre,
            subgenres = obj.strList("subgenres")
                .ifEmpty { (facts.cachedGenres + facts.artistInfo?.genres.orEmpty()).distinct().drop(1) }
                .take(4),
            origin = obj.str("origin") ?: facts.artistInfo?.countryOrArea,
            activeYears = obj.str("activeYears") ?: facts.artistInfo?.activeYears,
            overview = overview.ifBlank { significance },
            significance = significance.ifBlank { overview },
            musicalStyle = obj.str("musicalStyle").orEmpty(),
            keyMilestones = obj.strList("keyMilestones").take(6),
            funFacts = obj.strList("funFacts").take(5),
            sources = (facts.sourceLabels() + listOf("Gemini")).distinct(),
        )
    }

    private fun buildSongPrompt(facts: SongGroundingFacts, languageName: String): String = buildString {
        appendLine("Output language: $languageName")
        appendLine("Song title: ${facts.song.title}")
        appendLine("Artist: ${facts.song.artist}")
        facts.album?.let { appendLine("Album: $it") }
        facts.releaseDate?.let { appendLine("Release date/year: $it") }
        facts.views?.let { appendLine("YouTube views: $it") }
        facts.likes?.let { appendLine("YouTube likes: $it") }
        facts.bpm?.let { appendLine("Estimated BPM: $it") }
        facts.musicKey?.let { appendLine("Detected musical key: $it") }
        if (facts.artistGenres.isNotEmpty()) {
            appendLine("MusicBrainz artist genres: ${facts.artistGenres.joinToString(", ")}")
        }
        facts.recordingInfo?.tags?.takeIf { it.isNotEmpty() }?.let {
            appendLine("MusicBrainz recording tags: ${it.joinToString(", ")}")
        }
        if (facts.credits.isNotEmpty()) {
            appendLine("Credits:")
            facts.credits.take(8).forEach { appendLine("- ${it.role}: ${it.text}") }
        }
        facts.wikipediaSong?.let {
            appendLine("Wikipedia (song - ${it.pageTitle}, ${it.langCode}): ${it.extract}")
        }
        facts.wikipediaArtist?.let {
            appendLine("Wikipedia (artist - ${it.pageTitle}, ${it.langCode}): ${it.extract.take(900)}")
        }
        facts.lyricsExcerpt?.let {
            appendLine("Short lyrics excerpt for theme analysis (do not quote extensively): $it")
        }
    }

    private fun buildArtistPrompt(facts: ArtistGroundingFacts, languageName: String): String = buildString {
        val ctx = facts.context
        appendLine("Output language: $languageName")
        appendLine("Artist name: ${ctx.name}")
        facts.artistInfo?.type?.let { appendLine("Type: $it") }
        facts.artistInfo?.countryOrArea?.let { appendLine("Origin/Area: $it") }
        facts.artistInfo?.activeYears?.let { appendLine("Active years: $it") }
        facts.artistInfo?.disambiguation?.let { appendLine("Disambiguation: $it") }
        ctx.subscriberCount?.let { appendLine("YouTube subscribers: $it") }
        ctx.monthlyListeners?.let { appendLine("Monthly listeners: $it") }
        val genres = (facts.cachedGenres + facts.artistInfo?.genres.orEmpty()).distinct()
        if (genres.isNotEmpty()) {
            appendLine("MusicBrainz genres/tags: ${genres.joinToString(", ")}")
        }
        if (ctx.topSongs.isNotEmpty()) {
            appendLine("Top songs: ${ctx.topSongs.joinToString(", ")}")
        }
        if (ctx.albums.isNotEmpty()) {
            appendLine("Selected releases/albums: ${ctx.albums.joinToString(", ")}")
        }
        ctx.youtubeBio?.takeIf { it.isNotBlank() }?.let {
            appendLine("YouTube Music bio: ${it.take(1200)}")
        }
        facts.wikipedia?.let {
            appendLine("Wikipedia (${it.pageTitle}, ${it.langCode}): ${it.extract}")
        }
    }

    internal fun buildRequestPayload(
        systemInstruction: String,
        userPrompt: String,
        schema: JsonObject,
        thinkingLevel: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("systemInstruction") {
            putJsonArray("parts") {
                add(buildJsonObject { put("text", systemInstruction) })
            }
        }
        putJsonArray("contents") {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", userPrompt) })
                    }
                },
            )
        }
        putJsonObject("generationConfig") {
            put("maxOutputTokens", 8192)
            put("responseMimeType", "application/json")
            put("responseSchema", schema)
            if (!thinkingLevel.isNullOrBlank()) {
                putJsonObject("thinkingConfig") {
                    put("thinkingLevel", thinkingLevel)
                }
            }
        }
    }

    private fun songResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            put("primaryGenre", stringSchema("Main musical genre label"))
            put("subgenres", stringArraySchema("Up to 3-4 subgenres or microgenres"))
            put("era", stringSchema("Release year or decade/era, e.g. 2000s / 2004"))
            put("moodTags", stringArraySchema("3-5 concise mood/atmosphere tags"))
            put("overview", stringSchema("Comprehensive 2-paragraph summary and context of the song"))
            put("significance", stringSchema("Detailed explanation of why the song is important culturally, historically, or in the artist's catalog"))
            put("musicalAnalysis", stringSchema("Production, instrumentation, vocal delivery, tempo, and sonic character"))
            put("lyricalThemes", stringSchema("Themes and emotional arc of the lyrics; empty string if unknown or instrumental"))
            put("similarVibe", stringArraySchema("3-5 similar artists or tracks"))
        }
        putJsonArray("required") {
            add(JsonPrimitive("primaryGenre"))
            add(JsonPrimitive("subgenres"))
            add(JsonPrimitive("moodTags"))
            add(JsonPrimitive("overview"))
            add(JsonPrimitive("significance"))
            add(JsonPrimitive("musicalAnalysis"))
            add(JsonPrimitive("similarVibe"))
        }
    }

    private fun artistResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            put("primaryGenre", stringSchema("Primary genre of the artist"))
            put("subgenres", stringArraySchema("Up to 3-4 related subgenres"))
            put("origin", stringSchema("Origin city/country"))
            put("activeYears", stringSchema("Active years range, e.g. 1998–present"))
            put("overview", stringSchema("Comprehensive 2-paragraph biography and career arc"))
            put("significance", stringSchema("Detailed explanation of the artist's importance, influence, and legacy"))
            put("musicalStyle", stringSchema("Signature sound, vocal/instrumental traits, and lyrical approach"))
            put("keyMilestones", stringArraySchema("3-5 major career milestones or defining releases"))
            put("funFacts", stringArraySchema("2-4 verified interesting facts or listening notes"))
        }
        putJsonArray("required") {
            add(JsonPrimitive("primaryGenre"))
            add(JsonPrimitive("subgenres"))
            add(JsonPrimitive("overview"))
            add(JsonPrimitive("significance"))
            add(JsonPrimitive("musicalStyle"))
            add(JsonPrimitive("keyMilestones"))
            add(JsonPrimitive("funFacts"))
        }
    }

    private fun stringSchema(description: String): JsonObject = buildJsonObject {
        put("type", "STRING")
        put("description", description)
    }

    private fun stringArraySchema(description: String): JsonObject = buildJsonObject {
        put("type", "ARRAY")
        put("description", description)
        putJsonObject("items") { put("type", "STRING") }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

    private fun JsonObject.strList(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        }?.distinct().orEmpty()

    private fun displayLanguageName(languageTag: String): String {
        val locale = Locale.forLanguageTag(languageTag.ifBlank { "en" })
        return locale.getDisplayName(Locale.ENGLISH).ifBlank { "English" }
    }
}
