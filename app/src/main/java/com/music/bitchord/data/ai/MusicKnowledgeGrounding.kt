package com.music.bitchord.data.ai

import com.music.bitchord.BuildConfig
import com.music.bitchord.data.Http
import com.music.bitchord.data.SongCredit
import com.music.bitchord.data.SongInfoRepository
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.taste.TasteBrain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class MusicBrainzArtistInfo(
    val name: String,
    val type: String? = null,
    val countryOrArea: String? = null,
    val activeYears: String? = null,
    val disambiguation: String? = null,
    val genres: List<String> = emptyList(),
)

data class MusicBrainzRecordingInfo(
    val title: String,
    val firstReleaseDate: String? = null,
    val tags: List<String> = emptyList(),
    val albumTitle: String? = null,
)

data class WikipediaExtract(
    val pageTitle: String,
    val extract: String,
    val langCode: String,
)

data class SongGroundingFacts(
    val song: Song,
    val album: String? = null,
    val releaseDate: String? = null,
    val views: String? = null,
    val likes: String? = null,
    val credits: List<SongCredit> = emptyList(),
    val artistGenres: List<String> = emptyList(),
    val recordingInfo: MusicBrainzRecordingInfo? = null,
    val artistInfo: MusicBrainzArtistInfo? = null,
    val wikipediaSong: WikipediaExtract? = null,
    val wikipediaArtist: WikipediaExtract? = null,
    val lyricsExcerpt: String? = null,
    val bpm: Int? = null,
    val musicKey: String? = null,
) {
    fun sourceLabels(): List<String> = buildList {
        if (album != null || releaseDate != null || views != null || credits.isNotEmpty()) {
            add("YouTube Music")
        }
        if (recordingInfo != null || artistInfo != null || artistGenres.isNotEmpty()) {
            add("MusicBrainz")
        }
        val wikiLang = wikipediaSong?.langCode ?: wikipediaArtist?.langCode
        if (wikiLang != null) {
            add("Wikipedia (${wikiLang.uppercase(Locale.ROOT)})")
        }
    }
}

data class ArtistGroundingFacts(
    val context: ArtistReportContext,
    val cachedGenres: List<String> = emptyList(),
    val artistInfo: MusicBrainzArtistInfo? = null,
    val wikipedia: WikipediaExtract? = null,
) {
    fun sourceLabels(): List<String> = buildList {
        if (!context.youtubeBio.isNullOrBlank() ||
            context.topSongs.isNotEmpty() ||
            context.albums.isNotEmpty() ||
            context.monthlyListeners != null
        ) {
            add("YouTube Music")
        }
        if (artistInfo != null || cachedGenres.isNotEmpty()) {
            add("MusicBrainz")
        }
        if (wikipedia != null) {
            add("Wikipedia (${wikipedia.langCode.uppercase(Locale.ROOT)})")
        }
    }
}

/**
 * Gathers verified, free, keyless musical facts from YouTube Music metadata,
 * MusicBrainz, Wikipedia, cached DSP analysis, and optional lyrics excerpts to
 * ground Gemini reports and power the zero-key fallback mode.
 */
object MusicKnowledgeGrounding {
    private val USER_AGENT =
        "BitChord/${BuildConfig.VERSION_NAME} (Android; +https://github.com/halildnm/BitChord)"
    private const val MAX_LYRICS_EXCERPT_CHARS = 560
    private const val MAX_WIKI_SONG_CHARS = 1_500
    private const val MAX_WIKI_ARTIST_CHARS = 2_000

    private val json = Json { ignoreUnknownKeys = true }

    private val client by lazy {
        Http.client.newBuilder()
            .callTimeout(6, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    suspend fun collectForSong(
        song: Song,
        lyrics: List<LyricLine>?,
        languageTag: String,
    ): SongGroundingFacts = withContext(Dispatchers.IO) {
        val primaryArtist = extractPrimaryArtist(song.artist)
        val cachedArtistGenres = runCatching { ArtistFacts.genresFor(primaryArtist) }.getOrDefault(emptyList())
        val langCode = primaryLanguageCode(languageTag)

        coroutineScope {
            val ytInfoDeferred = async {
                runCatching { SongInfoRepository.load(song) }.getOrNull()
            }
            val mbRecordingDeferred = async {
                runCatching { fetchMusicBrainzRecording(song.title, primaryArtist) }.getOrNull()
            }
            val mbArtistDeferred = async {
                if (primaryArtist.isBlank()) null
                else runCatching { fetchMusicBrainzArtist(primaryArtist) }.getOrNull()
            }
            val wikiSongDeferred = async {
                runCatching { fetchWikipediaForSong(song.title, primaryArtist, langCode) }.getOrNull()
            }
            val wikiArtistDeferred = async {
                if (primaryArtist.isBlank()) null
                else runCatching { fetchWikipediaForArtist(primaryArtist, langCode) }.getOrNull()
            }
            val dspDeferred = async {
                runCatching { TasteBrain.loadAnalysisBlocking(song.videoId) }.getOrNull()
            }

            val ytInfo = ytInfoDeferred.await()
            val mbRecording = mbRecordingDeferred.await()
            val mbArtist = mbArtistDeferred.await()
            val wikiSong = wikiSongDeferred.await()
            val wikiArtist = wikiArtistDeferred.await()
            val dsp = dspDeferred.await()

            val mergedGenres = (cachedArtistGenres + mbArtist?.genres.orEmpty())
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(5)

            SongGroundingFacts(
                song = song,
                album = ytInfo?.album ?: song.albumName ?: mbRecording?.albumTitle,
                releaseDate = ytInfo?.releaseDate ?: ytInfo?.releaseYear ?: mbRecording?.firstReleaseDate,
                views = ytInfo?.views,
                likes = ytInfo?.likes,
                credits = ytInfo?.credits.orEmpty(),
                artistGenres = mergedGenres,
                recordingInfo = mbRecording,
                artistInfo = mbArtist,
                wikipediaSong = wikiSong,
                wikipediaArtist = wikiArtist,
                lyricsExcerpt = buildLyricsExcerpt(lyrics),
                bpm = dsp?.bpm?.takeIf { it > 0.0 }?.toInt(),
                musicKey = dsp?.key?.takeIf { it.isNotBlank() },
            )
        }
    }

    suspend fun collectForArtist(
        context: ArtistReportContext,
        languageTag: String,
    ): ArtistGroundingFacts = withContext(Dispatchers.IO) {
        val cleanName = context.name.trim()
        val cachedGenres = runCatching { ArtistFacts.genresFor(cleanName) }.getOrDefault(emptyList())
        val langCode = primaryLanguageCode(languageTag)

        coroutineScope {
            val mbArtistDeferred = async {
                runCatching { fetchMusicBrainzArtist(cleanName) }.getOrNull()
            }
            val wikiDeferred = async {
                runCatching { fetchWikipediaForArtist(cleanName, langCode) }.getOrNull()
            }

            ArtistGroundingFacts(
                context = context,
                cachedGenres = cachedGenres,
                artistInfo = mbArtistDeferred.await(),
                wikipedia = wikiDeferred.await(),
            )
        }
    }

    internal fun extractPrimaryArtist(artistLine: String): String =
        artistLine
            .split(Regex("\\s*(?:,|&|\\bfeat\\.?|\\bft\\.?|\\bx\\b|\\bwith\\b)\\s*", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            .orEmpty()
            .ifBlank { artistLine.trim() }

    internal fun primaryLanguageCode(languageTag: String): String {
        val code = languageTag.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return if (code.matches(Regex("[a-z]{2,3}"))) code else "en"
    }

    private fun buildLyricsExcerpt(lyrics: List<LyricLine>?): String? {
        if (lyrics.isNullOrEmpty()) return null
        val joined = lyrics.asSequence()
            .map { it.text.trim() }
            .filter { it.isNotBlank() && !it.startsWith("[") && !it.endsWith("]") }
            .distinct()
            .joinToString(" / ")
            .trim()
        if (joined.length < 24) return null
        return if (joined.length <= MAX_LYRICS_EXCERPT_CHARS) {
            joined
        } else {
            joined.take(MAX_LYRICS_EXCERPT_CHARS).substringBeforeLast(' ') + "…"
        }
    }

    private fun fetchMusicBrainzArtist(artistName: String): MusicBrainzArtistInfo? {
        if (artistName.isBlank()) return null
        val query = "artist:\"${escapeLucene(artistName)}\""
        val url = "https://musicbrainz.org/ws/2/artist/?fmt=json&limit=4&query=${urlEncode(query)}"
        val body = httpGet(url) ?: return null
        return parseMusicBrainzArtist(body, artistName)
    }

    private fun fetchMusicBrainzRecording(title: String, artistName: String): MusicBrainzRecordingInfo? {
        if (title.isBlank()) return null
        val query = buildString {
            append("recording:\"")
            append(escapeLucene(cleanTrackTitle(title)))
            append("\"")
            if (artistName.isNotBlank()) {
                append(" AND artist:\"")
                append(escapeLucene(artistName))
                append("\"")
            }
        }
        val url = "https://musicbrainz.org/ws/2/recording/?fmt=json&limit=5&query=${urlEncode(query)}"
        val body = httpGet(url) ?: return null
        return parseMusicBrainzRecording(body, cleanTrackTitle(title))
    }

    internal fun parseMusicBrainzArtist(body: String, targetName: String): MusicBrainzArtistInfo? {
        val artists = runCatching {
            json.parseToJsonElement(body).jsonObject["artists"]?.jsonArray
        }.getOrNull() ?: return null
        val wanted = normalizeForMatch(targetName)
        val match = artists.mapNotNull { it as? JsonObject }.firstOrNull { obj ->
            val names = buildList {
                obj["name"]?.jsonPrimitive?.contentOrNull?.let(this::add)
                obj["sort-name"]?.jsonPrimitive?.contentOrNull?.let(this::add)
                obj["aliases"]?.jsonArray?.forEach { alias ->
                    (alias as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.let(this::add)
                }
            }
            names.any { normalizeForMatch(it) == wanted }
        } ?: return null

        val name = match["name"]?.jsonPrimitive?.contentOrNull ?: targetName
        val type = match["type"]?.jsonPrimitive?.contentOrNull
        val beginArea = (match["begin-area"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        val area = (match["area"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        val country = match["country"]?.jsonPrimitive?.contentOrNull
        val countryOrArea = listOfNotNull(beginArea, area ?: country)
            .distinct()
            .joinToString(", ")
            .takeIf { it.isNotBlank() }

        val lifeSpan = match["life-span"] as? JsonObject
        val begin = lifeSpan?.get("begin")?.jsonPrimitive?.contentOrNull?.take(4)
        val end = lifeSpan?.get("end")?.jsonPrimitive?.contentOrNull?.take(4)
        val ended = lifeSpan?.get("ended")?.jsonPrimitive?.contentOrNull == "true"
        val activeYears = when {
            begin != null && end != null -> "$begin–$end"
            begin != null && !ended -> "$begin–"
            begin != null -> begin
            else -> null
        }

        val genres = match["tags"]?.jsonArray.orEmpty()
            .mapNotNull { it as? JsonObject }
            .sortedByDescending { it["count"]?.jsonPrimitive?.intOrNull ?: 0 }
            .mapNotNull { it["name"]?.jsonPrimitive?.contentOrNull?.trim() }
            .filter { it.length in 2..36 && !isNoisyMusicTag(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(5)

        return MusicBrainzArtistInfo(
            name = name,
            type = type,
            countryOrArea = countryOrArea,
            activeYears = activeYears,
            disambiguation = match["disambiguation"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            genres = genres,
        )
    }

    internal fun parseMusicBrainzRecording(body: String, targetTitle: String): MusicBrainzRecordingInfo? {
        val recordings = runCatching {
            json.parseToJsonElement(body).jsonObject["recordings"]?.jsonArray
        }.getOrNull() ?: return null
        val wanted = normalizeForMatch(targetTitle)
        val candidates = recordings.mapNotNull { it as? JsonObject }
        val match = candidates.firstOrNull { obj ->
            normalizeForMatch(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()) == wanted
        } ?: candidates.firstOrNull { obj ->
            val t = normalizeForMatch(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
            t.isNotEmpty() && wanted.isNotEmpty() && (t.contains(wanted) || wanted.contains(t))
        } ?: return null

        val firstRelease = match["first-release-date"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val albumTitle = match["releases"]?.jsonArray.orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstNotNullOfOrNull { it["title"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
        val tags = match["tags"]?.jsonArray.orEmpty()
            .mapNotNull { it as? JsonObject }
            .sortedByDescending { it["count"]?.jsonPrimitive?.intOrNull ?: 0 }
            .mapNotNull { it["name"]?.jsonPrimitive?.contentOrNull?.trim() }
            .filter { it.length in 2..36 && !isNoisyMusicTag(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(5)

        return MusicBrainzRecordingInfo(
            title = match["title"]?.jsonPrimitive?.contentOrNull ?: targetTitle,
            firstReleaseDate = firstRelease,
            tags = tags,
            albumTitle = albumTitle,
        )
    }

    private fun fetchWikipediaForSong(title: String, artist: String, preferredLang: String): WikipediaExtract? {
        val cleanTitle = cleanTrackTitle(title)
        if (cleanTitle.isBlank()) return null
        val langs = listOf(preferredLang, "en").distinct()
        for (lang in langs) {
            val queries = listOfNotNull(
                if (artist.isNotBlank()) "$cleanTitle $artist song" else null,
                if (artist.isNotBlank() && lang == "tr") "$cleanTitle $artist şarkı" else null,
                if (artist.isNotBlank()) "$cleanTitle $artist" else cleanTitle,
            ).distinct()
            for (q in queries) {
                val extract = searchAndFetchWikipedia(
                    lang = lang,
                    query = q,
                    targetTitle = cleanTitle,
                    targetArtist = artist,
                    isArtist = false,
                    maxChars = MAX_WIKI_SONG_CHARS,
                )
                if (extract != null) return extract
            }
        }
        return null
    }

    private fun fetchWikipediaForArtist(artistName: String, preferredLang: String): WikipediaExtract? {
        if (artistName.isBlank()) return null
        val langs = listOf(preferredLang, "en").distinct()
        for (lang in langs) {
            val queries = listOf(
                artistName,
                if (lang == "tr") "$artistName müzik grubu şarkıcı" else "$artistName musician band",
            ).distinct()
            for (q in queries) {
                val extract = searchAndFetchWikipedia(
                    lang = lang,
                    query = q,
                    targetTitle = artistName,
                    targetArtist = artistName,
                    isArtist = true,
                    maxChars = MAX_WIKI_ARTIST_CHARS,
                )
                if (extract != null) return extract
            }
        }
        return null
    }

    private fun searchAndFetchWikipedia(
        lang: String,
        query: String,
        targetTitle: String,
        targetArtist: String,
        isArtist: Boolean,
        maxChars: Int,
    ): WikipediaExtract? {
        val searchUrl = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srlimit=4&utf8=1&format=json" +
            "&srsearch=${urlEncode(query)}"
        val searchBody = httpGet(searchUrl) ?: return null
        val hits = runCatching {
            json.parseToJsonElement(searchBody).jsonObject["query"]?.jsonObject?.get("search")?.jsonArray
        }.getOrNull() ?: return null

        val candidateTitle = hits.mapNotNull { it as? JsonObject }.firstOrNull { hit ->
            val pageTitle = hit["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val snippet = stripHtml(hit["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty())
            isMusicRelevantArticle(
                pageTitle = pageTitle,
                text = snippet,
                targetTitle = targetTitle,
                targetArtist = targetArtist,
                isArtist = isArtist,
            )
        }?.get("title")?.jsonPrimitive?.contentOrNull ?: return null

        val extractUrl = "https://$lang.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1" +
            "&explaintext=1&exchars=$maxChars&redirects=1&format=json&titles=${urlEncode(candidateTitle)}"
        val extractBody = httpGet(extractUrl) ?: return null
        val pages = runCatching {
            json.parseToJsonElement(extractBody).jsonObject["query"]?.jsonObject?.get("pages")?.jsonObject
        }.getOrNull() ?: return null
        val page = pages.values.firstOrNull() as? JsonObject ?: return null
        val extract = page["extract"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val resolvedTitle = page["title"]?.jsonPrimitive?.contentOrNull ?: candidateTitle
        if (extract.length < 40) return null
        if (!isMusicRelevantArticle(resolvedTitle, extract, targetTitle, targetArtist, isArtist)) {
            return null
        }
        return WikipediaExtract(pageTitle = resolvedTitle, extract = extract, langCode = lang)
    }

    /**
     * Filters Wikipedia hits so non-music pages (films, towns, novels, people
     * sharing a common name) never pollute AI grounding or fallback reports.
     */
    internal fun isMusicRelevantArticle(
        pageTitle: String,
        text: String,
        targetTitle: String,
        targetArtist: String,
        isArtist: Boolean,
    ): Boolean {
        val normPage = normalizeForMatch(pageTitle)
        val normTarget = normalizeForMatch(targetTitle)
        val normArtist = normalizeForMatch(targetArtist)
        val combined = "$pageTitle $text".lowercase(Locale.ROOT)

        val titleMatches = when {
            normPage.isEmpty() || normTarget.isEmpty() -> false
            normPage == normTarget -> true
            normPage.startsWith("$normTarget ") -> true
            normPage.contains(normTarget) -> true
            normTarget.length >= 4 && normTarget.contains(normPage) -> true
            else -> false
        }
        if (!titleMatches) return false

        val hasMusicTerm = MUSIC_KEYWORDS.any { combined.contains(it) }
        if (!hasMusicTerm) return false

        return if (isArtist) {
            true
        } else {
            // For songs, either the artist name appears in the snippet/extract or
            // the page explicitly disambiguates itself as a song/single/track.
            val explicitSongTitle = listOf("(song)", "(single)", "(şarkı)", "(parça)").any {
                pageTitle.lowercase(Locale.ROOT).contains(it)
            }
            val artistMentioned = normArtist.length >= 2 && normalizeForMatch(text).contains(normArtist)
            explicitSongTitle || artistMentioned
        }
    }

    internal fun cleanTrackTitle(title: String): String =
        title
            .replace(Regex("\\s*[\\[(](?:official\\s*(?:music\\s*)?video|official\\s*audio|lyric(?:s)?\\s*video|hd|4k|remastered.*?|audio|klip|video klip)[\\])]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { title.trim() }

    internal fun normalizeForMatch(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace('ı', 'i')
            .replace('İ', 'i')
            .replace('ğ', 'g')
            .replace('ü', 'u')
            .replace('ş', 's')
            .replace('ö', 'o')
            .replace('ç', 'c')
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isNoisyMusicTag(tag: String): Boolean {
        val lower = tag.lowercase(Locale.ROOT)
        return lower in setOf(
            "seen live", "favorites", "favourite", "liked", "under 2000 listeners",
            "spotify", "youtube", "check out", "fixme", "my music", "turkish",
            "english", "american", "british", "french", "german", "japanese",
        )
    }

    private fun stripHtml(html: String): String =
        html.replace(Regex("<[^>]+>"), " ")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun escapeLucene(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun httpGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }

    private val MUSIC_KEYWORDS = listOf(
        // English
        "song", "single", "album", "musician", "singer", "band", "rock", "pop",
        "rapper", "hip hop", "hip-hop", "composer", "songwriter", "vocalist",
        "record", "recorded", "track", "guitarist", "drummer", "producer",
        "discography", "musical", "melody", "genre", "ep ",
        // Turkish
        "şarkı", "sarki", "albüm", "album", "müzik", "muzik", "müzisyen", "muzisyen",
        "şarkıcı", "sarkici", "grubu", "besteci", "söz yazarı", "soz yazari",
        "solist", "gitarist", "rapçi", "rapci", "plak", "tekli", "diskografi",
        "beste", "vokal", "türkü", "turku", "anadolu rock",
    )
}
