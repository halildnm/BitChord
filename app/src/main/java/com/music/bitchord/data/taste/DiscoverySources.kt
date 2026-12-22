package com.music.bitchord.data.taste

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ArtistFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Cross-source candidate generators that break YouTube Music's echo chamber (A3):
 *
 * 1. **2-Hop Similar Artists + Deep Cuts**: Walks YouTube Music's "Fans might
 *    also like" graph off the listener's strongest artists into unfamiliar
 *    adjacent artists, sampling both lead songs and deeper catalog cuts.
 * 2. **Deezer Public Related-Artist Graph (zero-key)**: Queries Deezer's
 *    independent collaborative artist graph (`api.deezer.com`) and maps top
 *    related tracks back onto playable YouTube Music songs.
 */
object DiscoverySources {

    private const val TAG = "BitChordDiscoverySrc"
    private const val USER_AGENT = "BitChord/1.12 (Android)"
    private const val TWO_HOP_TIMEOUT_MS = 5_000L
    private const val DEEZER_TIMEOUT_MS = 4_500L

    private val json = Json { ignoreUnknownKeys = true }

    /** Cached Deezer related-track pairs `(title, artist)` per normalized seed artist. */
    private val deezerCache = ConcurrentHashMap<String, List<Pair<String, String>>>()

    /**
     * Walks YouTube Music's "Fans might also like" graph from [seedArtistNames]
     * into unfamiliar artists (skipping [familiarArtistKeys] and [mutedArtists])
     * and returns both [CandidateSource.SIMILAR_ARTISTS_2HOP] and
     * [CandidateSource.DEEP_CUTS] candidates.
     */
    suspend fun fetchTwoHopAndDeepCuts(
        seedArtistNames: List<String>,
        familiarArtistKeys: Set<String>,
        mutedArtists: Set<String>,
        random: Random = Random.Default,
    ): List<DiscoveryCandidate> = withTimeoutOrNull(TWO_HOP_TIMEOUT_MS) {
        coroutineScope {
            val seeds = seedArtistNames
                .map { it.trim() }
                .filter { it.isNotEmpty() && normalizePrimaryArtist(it) !in mutedArtists }
                .distinctBy(::normalizePrimaryArtist)
                .shuffled(random)
                .take(2)
            if (seeds.isEmpty()) return@coroutineScope emptyList()

            val seedPages = seeds.map { artistName ->
                async {
                    val channelId = ArtistFacts.browseIdFor(artistName)
                        ?: YtMusicRepository.findArtistPageId(artistName).getOrNull()
                        ?: return@async null
                    val page = YtMusicRepository.artistLanding(channelId).getOrNull()
                        ?: return@async null
                    Triple(artistName, channelId, page)
                }
            }.awaitAll().filterNotNull()

            // Collect unfamiliar related artist channels from each seed's "Fans might also like" shelf.
            data class RelatedTarget(val seedArtist: String, val relatedName: String, val channelId: String)

            val relatedTargets = seedPages.flatMap { (seedName, seedChannel, page) ->
                val seedKey = normalizePrimaryArtist(seedName)
                page.sections
                    .firstOrNull { shelf ->
                        shelf.items.isNotEmpty() && shelf.items.all { it.browseId?.startsWith("UC") == true }
                    }
                    ?.items.orEmpty()
                    .filter { item ->
                        val id = item.browseId
                        val key = normalizePrimaryArtist(item.title)
                        id != null &&
                            id != seedChannel &&
                            key.isNotEmpty() &&
                            key != seedKey &&
                            key !in mutedArtists
                    }
                    // Prefer genuinely unfamiliar artists first, then fallback to any related.
                    .sortedBy { if (normalizePrimaryArtist(it.title) in familiarArtistKeys) 1 else 0 }
                    .take(4)
                    .shuffled(random)
                    .take(2)
                    .map { RelatedTarget(seedName, it.title, it.browseId!!) }
            }.distinctBy { it.channelId }.take(3)

            // Fetch each related artist's landing songs in parallel.
            val relatedCandidates = relatedTargets.map { target ->
                async {
                    val page = YtMusicRepository.artistLanding(target.channelId).getOrNull()
                        ?: return@async emptyList()
                    val clean = page.songs.filterNot { it.isVideo || it.isPodcast }
                    val topPicks = clean.take(3).mapIndexed { idx, song ->
                        DiscoveryCandidate(
                            song = song,
                            source = CandidateSource.SIMILAR_ARTISTS_2HOP,
                            seedLabel = target.seedArtist,
                            sourceRank = idx,
                        )
                    }
                    val deeper = clean.drop(3).shuffled(random).take(2).mapIndexed { idx, song ->
                        DiscoveryCandidate(
                            song = song,
                            source = CandidateSource.DEEP_CUTS,
                            seedLabel = target.relatedName,
                            sourceRank = idx + 3,
                        )
                    }
                    topPicks + deeper
                }
            }.awaitAll().flatten()

            // Also include 2 deeper catalog cuts from the seed artists themselves (beyond top 3 hits).
            val seedDeepCuts = seedPages.flatMap { (seedName, _, page) ->
                page.songs
                    .filterNot { it.isVideo || it.isPodcast }
                    .drop(3)
                    .shuffled(random)
                    .take(2)
                    .mapIndexed { idx, song ->
                        DiscoveryCandidate(
                            song = song,
                            source = CandidateSource.DEEP_CUTS,
                            seedLabel = seedName,
                            sourceRank = idx,
                        )
                    }
            }

            relatedCandidates + seedDeepCuts
        }
    }.orEmpty()

    /**
     * Queries Deezer's public zero-key related-artist graph for [seedArtistNames]
     * and resolves unfamiliar top tracks onto YouTube Music [Song] entries.
     */
    suspend fun fetchDeezerCrossPlatform(
        seedArtistNames: List<String>,
        familiarArtistKeys: Set<String>,
        mutedArtists: Set<String>,
        random: Random = Random.Default,
    ): List<DiscoveryCandidate> = withTimeoutOrNull(DEEZER_TIMEOUT_MS) {
        coroutineScope {
            val seeds = seedArtistNames
                .map { it.trim() }
                .filter { it.isNotEmpty() && normalizePrimaryArtist(it) !in mutedArtists }
                .distinctBy(::normalizePrimaryArtist)
                .shuffled(random)
                .take(2)
            if (seeds.isEmpty()) return@coroutineScope emptyList()

            val pairs = seeds.map { seed ->
                async(Dispatchers.IO) {
                    val key = normalizePrimaryArtist(seed)
                    val cached = deezerCache[key]
                    val rawTracks = cached ?: queryDeezerRelatedTracks(seed, familiarArtistKeys, mutedArtists, random)
                        .also { if (it.isNotEmpty()) deezerCache[key] = it }
                    rawTracks.shuffled(random).take(4).map { Triple(seed, it.first, it.second) }
                }
            }.awaitAll().flatten().take(6)

            if (pairs.isEmpty()) return@coroutineScope emptyList()

            val gate = Semaphore(3)
            pairs.mapIndexed { idx, (seedArtist, title, artist) ->
                async {
                    gate.withPermit {
                        val hit = YtMusicRepository.search("$title $artist", SearchFilter.SONGS)
                            .getOrNull()
                            ?.asSequence()
                            ?.mapNotNull {
                                when (it) {
                                    is SearchResult.TopTrack -> it.song
                                    is SearchResult.Track -> it.song
                                    is SearchResult.Browse -> null
                                }
                            }
                            ?.firstOrNull { !it.isVideo && !it.isPodcast }
                            ?: return@withPermit null
                        DiscoveryCandidate(
                            song = hit,
                            source = CandidateSource.DEEZER_RELATED,
                            seedLabel = seedArtist,
                            sourceRank = idx,
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }.orEmpty()

    private fun queryDeezerRelatedTracks(
        seedArtist: String,
        familiarArtistKeys: Set<String>,
        mutedArtists: Set<String>,
        random: Random,
    ): List<Pair<String, String>> = try {
        val searchUrl = "https://api.deezer.com/search/artist?q=${Uri.encode(seedArtist)}&limit=3"
        val searchRoot = fetchJson(searchUrl) ?: return emptyList()
        val artistId = pickDeezerArtistId(searchRoot, seedArtist) ?: return emptyList()

        val relatedRoot = fetchJson("https://api.deezer.com/artist/$artistId/related?limit=10")
            ?: return emptyList()
        val relatedArtists = parseDeezerArtists(relatedRoot)
            .filter { (_, name) ->
                val key = normalizePrimaryArtist(name)
                key.isNotEmpty() && key != normalizePrimaryArtist(seedArtist) && key !in mutedArtists
            }
            .sortedBy { (_, name) -> if (normalizePrimaryArtist(name) in familiarArtistKeys) 1 else 0 }
            .take(5)
            .shuffled(random)
            .take(3)

        relatedArtists.flatMap { (relId, _) ->
            val topRoot = fetchJson("https://api.deezer.com/artist/$relId/top?limit=4") ?: return@flatMap emptyList()
            parseDeezerTopTracks(topRoot).take(2)
        }.distinctBy { (t, a) -> "${t.lowercase(Locale.ROOT)}|${normalizePrimaryArtist(a)}" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "Deezer lookup skipped for $seedArtist: ${e.message}")
        emptyList()
    }

    private fun fetchJson(url: String): JsonObject? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        return Http.transportClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        }
    }

    internal fun pickDeezerArtistId(root: JsonObject, targetName: String): Long? {
        val data = root["data"] as? JsonArray ?: return null
        val wanted = normalizePrimaryArtist(targetName)
        var fallback: Long? = null
        for (el in data) {
            val obj = el as? JsonObject ?: continue
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (fallback == null) fallback = id
            if (normalizePrimaryArtist(name) == wanted) return id
        }
        return fallback
    }

    internal fun parseDeezerArtists(root: JsonObject): List<Pair<Long, String>> {
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            id to name
        }
    }

    internal fun parseDeezerTopTracks(root: JsonObject): List<Pair<String, String>> {
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val title = obj["title_short"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val artist = obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            title to artist
        }
    }
}
