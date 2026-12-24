package com.music.bitchord

import com.music.bitchord.data.SongCredit
import com.music.bitchord.data.ai.AiMusicReportRepository
import com.music.bitchord.data.ai.AiReportCacheEngine
import com.music.bitchord.data.ai.AiReportCacheSnapshot
import com.music.bitchord.data.ai.AiReportSource
import com.music.bitchord.data.ai.ArtistAiReport
import com.music.bitchord.data.ai.ArtistGroundingFacts
import com.music.bitchord.data.ai.ArtistReportContext
import com.music.bitchord.data.ai.FallbackReportBuilder
import com.music.bitchord.data.ai.GeminiAiClient
import com.music.bitchord.data.ai.GeminiApiException
import com.music.bitchord.data.ai.GeminiModel
import com.music.bitchord.data.ai.MusicBrainzArtistInfo
import com.music.bitchord.data.ai.MusicBrainzRecordingInfo
import com.music.bitchord.data.ai.MusicKnowledgeGrounding
import com.music.bitchord.data.ai.SongAiReport
import com.music.bitchord.data.ai.SongGroundingFacts
import com.music.bitchord.data.ai.WikipediaExtract
import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiMusicReportTest {

    private fun sampleSong(
        videoId: String = "dQw4w9WgXcQ",
        title: String = "Gülpembe",
        artist: String = "Barış Manço",
        localUri: String? = null,
    ) = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        localUri = localUri,
    )

    private fun sampleSongReport(
        cacheKey: String,
        source: AiReportSource = AiReportSource.GEMINI,
        generatedAtMs: Long = 1000L,
        overview: String = "Overview text",
    ) = SongAiReport(
        cacheKey = cacheKey,
        videoId = "vid1",
        title = "Track",
        artist = "Artist",
        languageTag = "tr-TR",
        generatedAtMs = generatedAtMs,
        source = source,
        modelId = if (source == AiReportSource.GEMINI) "gemini-2.5-flash" else null,
        primaryGenre = "Anatolian Rock",
        subgenres = listOf("Psychedelic Rock"),
        era = "1981",
        moodTags = listOf("Nostalgic"),
        overview = overview,
        significance = "Major milestone",
        musicalAnalysis = "Warm synth and folk melody",
        lyricalThemes = "Loss and remembrance",
        similarVibe = listOf("Cem Karaca"),
        sources = listOf("Wikipedia (TR)", "Gemini"),
    )

    private fun sampleArtistReport(
        cacheKey: String,
        source: AiReportSource = AiReportSource.GEMINI,
        generatedAtMs: Long = 1000L,
        overview: String = "Artist biography",
    ) = ArtistAiReport(
        cacheKey = cacheKey,
        browseId = "UC123",
        artistName = "Barış Manço",
        languageTag = "tr-TR",
        generatedAtMs = generatedAtMs,
        source = source,
        modelId = if (source == AiReportSource.GEMINI) "gemini-2.5-flash" else null,
        primaryGenre = "Anatolian Rock",
        subgenres = listOf("Folk Rock"),
        origin = "Istanbul, Turkey",
        activeYears = "1958–1999",
        overview = overview,
        significance = "Pioneer of Anatolian rock",
        musicalStyle = "Blending Turkish folk with progressive rock",
        keyMilestones = listOf("Sarı Çizmeli Mehmet Ağa"),
        funFacts = listOf("Hosted 7'den 77'ye"),
        sources = listOf("MusicBrainz", "Gemini"),
    )

    // --- AiReportCacheEngine ---

    @Test
    fun `cache keys scope remote songs by videoId local songs by metadata and normalize languages`() {
        val remote = sampleSong(videoId = "abc123", localUri = null)
        assertEquals("song:abc123:tr", AiReportCacheEngine.songKey(remote, "tr-TR"))
        assertEquals("song:abc123:en", AiReportCacheEngine.songKey(remote, "en_US"))
        assertEquals("song:abc123:zh-tw", AiReportCacheEngine.songKey(remote, "zh-TW"))

        val local = sampleSong(videoId = "local_99", title = "  My   Song ", artist = " Some   Artist ", localUri = "content://media/1")
        assertEquals("song:some artist|my song:tr", AiReportCacheEngine.songKey(local, "tr"))

        assertEquals("artist:UC999:tr", AiReportCacheEngine.artistKey("UC999", "Tarkan", "tr-TR"))
        assertEquals("artist:tarkan:en", AiReportCacheEngine.artistKey("  ", "  Tarkan ", "en-GB"))
    }

    @Test
    fun `cache never downgrades gemini report to fallback but allows upgrade and refresh`() {
        val engine = AiReportCacheEngine()
        val key = "song:abc:tr"

        engine.putSong(sampleSongReport(key, source = AiReportSource.FALLBACK, overview = "Open source"))
        assertEquals("Open source", engine.getSong(key)?.overview)

        // Upgrade FALLBACK -> GEMINI
        engine.putSong(sampleSongReport(key, source = AiReportSource.GEMINI, overview = "Gemini v1"))
        assertEquals(AiReportSource.GEMINI, engine.getSong(key)?.source)
        assertEquals("Gemini v1", engine.getSong(key)?.overview)

        // Attempt downgrade GEMINI -> FALLBACK (must be ignored)
        engine.putSong(sampleSongReport(key, source = AiReportSource.FALLBACK, overview = "Fallback overwrite"))
        assertEquals(AiReportSource.GEMINI, engine.getSong(key)?.source)
        assertEquals("Gemini v1", engine.getSong(key)?.overview)

        // Refresh GEMINI -> GEMINI (must succeed)
        engine.putSong(sampleSongReport(key, source = AiReportSource.GEMINI, overview = "Gemini v2"))
        assertEquals("Gemini v2", engine.getSong(key)?.overview)

        val artistKey = "artist:UC1:tr"
        engine.putArtist(sampleArtistReport(artistKey, source = AiReportSource.GEMINI, overview = "Artist Gemini"))
        engine.putArtist(sampleArtistReport(artistKey, source = AiReportSource.FALLBACK, overview = "Artist Fallback"))
        assertEquals(AiReportSource.GEMINI, engine.getArtist(artistKey)?.source)
        assertEquals("Artist Gemini", engine.getArtist(artistKey)?.overview)
    }

    @Test
    fun `cache evicts oldest entries across songs and artists and survives json round trip`() {
        val engine = AiReportCacheEngine(maxEntries = 3)
        engine.putSong(sampleSongReport("s1", generatedAtMs = 100L))
        engine.putArtist(sampleArtistReport("a1", generatedAtMs = 200L))
        engine.putSong(sampleSongReport("s2", generatedAtMs = 300L))
        engine.putArtist(sampleArtistReport("a2", generatedAtMs = 400L))

        assertEquals(3, engine.totalCount())
        assertNull(engine.getSong("s1"))
        assertNotNull(engine.getArtist("a1"))
        assertNotNull(engine.getSong("s2"))
        assertNotNull(engine.getArtist("a2"))

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(AiReportCacheSnapshot.serializer(), engine.snapshot())
        val decoded = json.decodeFromString(AiReportCacheSnapshot.serializer(), encoded)
        val restored = AiReportCacheEngine(decoded)
        assertEquals(3, restored.totalCount())
        assertEquals("Anatolian Rock", restored.getSong("s2")?.primaryGenre)
        assertEquals("Istanbul, Turkey", restored.getArtist("a2")?.origin)
    }

    // --- GeminiAiClient ---

    @Test
    fun `extractCandidateText skips Gemini 2_5 thought parts`() {
        val body = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "thought": true, "text": "Internal chain of thought..." },
                      { "text": "{\"primaryGenre\":\"Rock\"," },
                      { "text": "\"overview\":\"Final answer\"}" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val extracted = GeminiAiClient.extractCandidateText(body)
        assertEquals("{\"primaryGenre\":\"Rock\",\"overview\":\"Final answer\"}", extracted)
    }

    @Test
    fun `stripCodeFences removes markdown wrappers and surrounding prose`() {
        val fenced = "Here is the JSON:\n```json\n{\"primaryGenre\":\"Jazz\"}\n```"
        assertEquals("{\"primaryGenre\":\"Jazz\"}", GeminiAiClient.stripCodeFences(fenced))
    }

    @Test
    fun `parseSongReportJson parses full payload and fills missing optionals from grounding`() {
        val facts = SongGroundingFacts(
            song = sampleSong(title = "Dönence", artist = "Barış Manço"),
            releaseDate = "1981-06-01",
            artistGenres = listOf("Anatolian Rock", "Psychedelic Rock"),
            wikipediaSong = WikipediaExtract("Dönence (şarkı)", "Önemli bir Anadolu rock şarkısı.", "tr"),
        )
        val raw = """
            ```json
            {
              "overview": "1981 çıkışlı efsanevi bir parça.",
              "significance": "Türk rock tarihinin dönüm noktalarındandır.",
              "musicalAnalysis": "Synthesizer katmanlarıyla zenginleşen düzenleme.",
              "moodTags": ["Epik", "Melankolik"],
              "similarVibe": ["Cem Karaca - Tamirci Çırağı"]
            }
            ```
        """.trimIndent()
        val report = GeminiAiClient.parseSongReportJson(raw, "song:1:tr", facts, "tr-TR", "gemini-2.5-flash", nowMs = 55L)
        assertEquals("Anatolian Rock", report.primaryGenre)
        assertEquals(listOf("Psychedelic Rock"), report.subgenres)
        assertEquals("1981", report.era)
        assertEquals(AiReportSource.GEMINI, report.source)
        assertEquals("gemini-2.5-flash", report.modelId)
        assertTrue(report.sources.contains("Wikipedia (TR)"))
        assertTrue(report.sources.contains("Gemini"))
    }

    @Test
    fun `parseArtistReportJson parses full payload and rejects empty or malformed json`() {
        val facts = ArtistGroundingFacts(
            context = ArtistReportContext(browseId = "UC42", name = "Erkin Koray"),
            artistInfo = MusicBrainzArtistInfo(
                name = "Erkin Koray",
                countryOrArea = "Istanbul, Turkey",
                activeYears = "1957–2023",
                genres = listOf("Anatolian Rock", "Hard Rock"),
            ),
        )
        val raw = """
            {
              "overview": "Anadolu rock'ın öncülerindendir.",
              "significance": "Elektro bağlama ve psikodelik rock'ı birleştirdi.",
              "musicalStyle": "Ham gitar tonları ve doğu makamları.",
              "keyMilestones": ["Elektronik Türküler"],
              "funFacts": ["Elektro bağlamanın mucidi olarak bilinir."]
            }
        """.trimIndent()
        val report = GeminiAiClient.parseArtistReportJson(raw, "artist:UC42:tr", facts, "tr-TR", "gemini-2.5-flash", nowMs = 99L)
        assertEquals("Anatolian Rock", report.primaryGenre)
        assertEquals("Istanbul, Turkey", report.origin)
        assertEquals("1957–2023", report.activeYears)
        assertEquals(1, report.keyMilestones.size)

        var threwMalformed = false
        try {
            GeminiAiClient.parseArtistReportJson("not json", "k", facts, "tr-TR", "gemini-2.5-flash")
        } catch (_: GeminiApiException) {
            threwMalformed = true
        }
        assertTrue(threwMalformed)

        var threwEmpty = false
        try {
            GeminiAiClient.parseSongReportJson(
                "{}",
                "k",
                SongGroundingFacts(sampleSong()),
                "tr-TR",
                "gemini-2.5-flash",
            )
        } catch (_: GeminiApiException) {
            threwEmpty = true
        }
        assertTrue(threwEmpty)
    }

    @Test
    fun `extractGeminiErrorMessage reads nested API error message`() {
        val body = """{"error":{"code":403,"message":"API key not valid."}}"""
        assertEquals("API key not valid.", GeminiAiClient.extractGeminiErrorMessage(body))
        assertNull(GeminiAiClient.extractGeminiErrorMessage("<html>502</html>"))
    }

    // --- MusicKnowledgeGrounding ---

    @Test
    fun `isMusicRelevantArticle accepts music articles in TR and EN and rejects unrelated hits`() {
        assertTrue(
            MusicKnowledgeGrounding.isMusicRelevantArticle(
                pageTitle = "Gülpembe (şarkı)",
                text = "Barış Manço tarafından seslendirilen ünlü bir şarkı ve albüm parçası.",
                targetTitle = "Gülpembe",
                targetArtist = "Barış Manço",
                isArtist = false,
            ),
        )
        assertTrue(
            MusicKnowledgeGrounding.isMusicRelevantArticle(
                pageTitle = "Bohemian Rhapsody",
                text = "A song by the British rock band Queen, released as a single in 1975.",
                targetTitle = "Bohemian Rhapsody",
                targetArtist = "Queen",
                isArtist = false,
            ),
        )
        assertFalse(
            MusicKnowledgeGrounding.isMusicRelevantArticle(
                pageTitle = "Paradise (film)",
                text = "Paradise is a 1982 romantic adventure film directed by Stuart Gillard.",
                targetTitle = "Paradise",
                targetArtist = "Coldplay",
                isArtist = false,
            ),
        )
        assertTrue(
            MusicKnowledgeGrounding.isMusicRelevantArticle(
                pageTitle = "Duman",
                text = "Duman, 1999'da İstanbul'da kurulan Türk rock müzik grubudur.",
                targetTitle = "Duman",
                targetArtist = "Duman",
                isArtist = true,
            ),
        )
        assertFalse(
            MusicKnowledgeGrounding.isMusicRelevantArticle(
                pageTitle = "Duman",
                text = "Duman, katı veya sıvı parçacıkların gaz içinde asılı kalmasıdır.",
                targetTitle = "Duman",
                targetArtist = "Duman",
                isArtist = true,
            ),
        )
    }

    @Test
    fun `parseMusicBrainzArtist and recording extract normalized metadata and drop noisy tags`() {
        val artistJson = """
            {
              "artists": [
                {
                  "name": "Mor ve Ötesi",
                  "type": "Group",
                  "begin-area": { "name": "Istanbul" },
                  "area": { "name": "Turkey" },
                  "life-span": { "begin": "1995-01-01", "ended": false },
                  "tags": [
                    { "name": "seen live", "count": 99 },
                    { "name": "alternative rock", "count": 40 },
                    { "name": "turkish rock", "count": 20 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val artist = MusicKnowledgeGrounding.parseMusicBrainzArtist(artistJson, "Mor ve Otesi")
        assertNotNull(artist)
        assertEquals("Group", artist?.type)
        assertEquals("Istanbul, Turkey", artist?.countryOrArea)
        assertEquals("1995–", artist?.activeYears)
        assertEquals(listOf("alternative rock", "turkish rock"), artist?.genres)

        val recordingJson = """
            {
              "recordings": [
                {
                  "title": "Bir Derdim Var",
                  "first-release-date": "2004-04-01",
                  "releases": [{ "title": "Dünya Yalan Söylüyor" }],
                  "tags": [
                    { "name": "spotify", "count": 100 },
                    { "name": "rock", "count": 12 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val rec = MusicKnowledgeGrounding.parseMusicBrainzRecording(recordingJson, "Bir Derdim Var")
        assertNotNull(rec)
        assertEquals("2004-04-01", rec?.firstReleaseDate)
        assertEquals("Dünya Yalan Söylüyor", rec?.albumTitle)
        assertEquals(listOf("rock"), rec?.tags)
    }

    @Test
    fun `cleanTrackTitle and extractPrimaryArtist normalize noisy titles and collabs`() {
        assertEquals("Cambaz", MusicKnowledgeGrounding.cleanTrackTitle("Cambaz (Official Music Video) [HD]"))
        assertEquals("Sarı", MusicKnowledgeGrounding.cleanTrackTitle("Sarı (Video Klip)"))
        assertEquals("(Official Audio)", MusicKnowledgeGrounding.cleanTrackTitle("(Official Audio)"))
        assertEquals("Tarkan", MusicKnowledgeGrounding.extractPrimaryArtist("Tarkan feat. Ozan Çolakoğlu"))
        assertEquals("Sezen Aksu", MusicKnowledgeGrounding.extractPrimaryArtist("Sezen Aksu & Şebnem Ferah"))
    }

    // --- FallbackReportBuilder ---

    @Test
    fun `fallback builder produces rich and minimal reports in Turkish and English`() {
        val richSongFacts = SongGroundingFacts(
            song = sampleSong(title = "Gülpembe", artist = "Barış Manço"),
            album = "Sözüm Meclisten Dışarı",
            releaseDate = "1981",
            views = "125000000",
            credits = listOf(SongCredit("Composer", listOf("Ahmet Güvenç"))),
            artistGenres = listOf("Anatolian Rock", "Folk Rock"),
            recordingInfo = MusicBrainzRecordingInfo("Gülpembe", "1981", listOf("psychedelic"), "Sözüm Meclisten Dışarı"),
            artistInfo = MusicBrainzArtistInfo("Barış Manço", "Person", "Istanbul, Turkey", "1958–1999"),
            wikipediaSong = WikipediaExtract("Gülpembe", "Gülpembe, Barış Manço'nun unutulmaz eseridir.", "tr"),
            bpm = 88,
            musicKey = "Am",
        )
        val trSong = FallbackReportBuilder.buildSongReport("k1", richSongFacts, "tr-TR", nowMs = 1L)
        assertEquals(AiReportSource.FALLBACK, trSong.source)
        assertEquals("Anatolian Rock", trSong.primaryGenre)
        assertTrue(trSong.overview.contains("Gülpembe"))
        assertTrue(trSong.musicalAnalysis.contains("88 BPM"))
        assertTrue(trSong.sources.contains("Wikipedia (TR)"))

        val enMinimalSong = FallbackReportBuilder.buildSongReport("k2", SongGroundingFacts(sampleSong()), "en-US", nowMs = 2L)
        assertEquals("Music", enMinimalSong.primaryGenre)
        assertTrue(enMinimalSong.overview.contains("Barış Manço"))
        assertTrue(enMinimalSong.significance.contains("Gemini API key"))

        val artistFacts = ArtistGroundingFacts(
            context = ArtistReportContext(
                browseId = "UC1",
                name = "Tarkan",
                youtubeBio = "Pop star from Turkey",
                monthlyListeners = "10M",
                topSongs = listOf("Şımarık", "Kuzu Kuzu"),
                albums = listOf("Karma"),
            ),
            cachedGenres = listOf("Turkish Pop"),
            artistInfo = MusicBrainzArtistInfo("Tarkan", "Person", "Turkey", "1992–"),
        )
        val trArtist = FallbackReportBuilder.buildArtistReport("ak1", artistFacts, "tr-TR", nowMs = 3L)
        assertEquals("Turkish Pop", trArtist.primaryGenre)
        assertTrue(trArtist.keyMilestones.any { it.contains("Şımarık") })
        assertTrue(trArtist.significance.contains("10M"))

        val enEmptyArtist = FallbackReportBuilder.buildArtistReport(
            "ak2",
            ArtistGroundingFacts(ArtistReportContext("UC2", "Unknown Artist")),
            "en-US",
            nowMs = 4L,
        )
        assertEquals("Music", enEmptyArtist.primaryGenre)
        assertTrue(enEmptyArtist.overview.contains("Unknown Artist"))
    }

    @Test
    fun `gemini model active ids legacy migration fallback order and cache clear behave as expected`() {
        assertEquals(GeminiModel.FLASH_3_5_LITE, GeminiModel.DEFAULT)
        assertEquals(GeminiModel.HELIUM, GeminiModel.fromId("gemini-helium"))
        assertEquals(GeminiModel.FLASH_3_8, GeminiModel.fromId("gemini-3.8-flash"))
        assertEquals(GeminiModel.FLASH_3_6, GeminiModel.fromId("gemini-3.6-flash"))
        // Retired Gemini 2.5 / 2.0 IDs migrate automatically to the active default.
        assertEquals(GeminiModel.FLASH_3_5_LITE, GeminiModel.fromId("gemini-2.5-flash"))
        assertEquals(GeminiModel.FLASH_3_5_LITE, GeminiModel.fromId("gemini-2.5-flash-lite"))
        assertEquals(GeminiModel.FLASH_3_5_LITE, GeminiModel.fromId("gemini-2.0-flash"))
        assertEquals(GeminiModel.FLASH_3_5_LITE, GeminiModel.fromId("unknown"))

        assertEquals("Gemini Helium", GeminiModel.displayNameFor("gemini-helium"))
        assertEquals("gemini-custom-future", GeminiModel.displayNameFor("gemini-custom-future"))

        val order = GeminiModel.fallbackOrder(GeminiModel.HELIUM)
        assertEquals(GeminiModel.HELIUM, order.first())
        assertEquals(GeminiModel.entries.size, order.size)
        assertEquals(order.size, order.distinct().size)

        val payload = GeminiAiClient.buildRequestPayload(
            systemInstruction = "sys",
            userPrompt = "prompt",
            schema = buildJsonObject {},
            thinkingLevel = GeminiModel.HELIUM.defaultThinkingLevel,
        )
        assertNotNull(payload["systemInstruction"])
        assertNull(payload["system_instruction"])
        val genCfg = payload["generationConfig"]?.jsonObject
        assertNotNull(genCfg)
        assertNull(genCfg?.get("temperature"))
        assertEquals(8192, genCfg?.get("maxOutputTokens")?.jsonPrimitive?.intOrNull)
        assertEquals(
            "LOW",
            genCfg?.get("thinkingConfig")?.jsonObject?.get("thinkingLevel")?.jsonPrimitive?.contentOrNull,
        )

        val finishBody = """{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[]}}]}"""
        assertEquals("MAX_TOKENS", GeminiAiClient.extractFinishReason(finishBody))

        val warn404 = AiMusicReportRepository.formatWarning(GeminiApiException(404, "not found"), "tr-TR")
        assertTrue(warn404.contains("HTTP 404"))
        val warn503 = AiMusicReportRepository.formatWarning(GeminiApiException(503, "overloaded"), "en-US")
        assertTrue(warn503.contains("HTTP 503"))

        val engine = AiReportCacheEngine()
        engine.putSong(sampleSongReport("s1"))
        engine.putArtist(sampleArtistReport("a1"))
        assertEquals(2, engine.totalCount())
        engine.clear()
        assertEquals(0, engine.totalCount())

        assertEquals("tr", MusicKnowledgeGrounding.primaryLanguageCode("tr-TR"))
        assertEquals("en", MusicKnowledgeGrounding.primaryLanguageCode("en_US"))
        assertEquals("en", MusicKnowledgeGrounding.primaryLanguageCode("invalid!"))
    }
}
