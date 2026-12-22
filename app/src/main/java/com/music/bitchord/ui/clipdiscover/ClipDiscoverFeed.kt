package com.music.bitchord.ui.clipdiscover

import com.music.bitchord.data.TopPicks
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.WatchTarget
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.taste.CandidateSource
import com.music.bitchord.data.taste.DiscoveryCandidate
import com.music.bitchord.data.taste.DiscoveryMode
import com.music.bitchord.data.taste.DiscoverySources
import com.music.bitchord.data.taste.PlaylistDna
import com.music.bitchord.data.taste.RankedRecommendation
import com.music.bitchord.data.taste.SessionTasteState
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.TasteRanker
import com.music.bitchord.data.taste.normalizePrimaryArtist
import com.music.bitchord.ui.replay.year.BestParts
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDateTime
import java.util.Locale
import kotlin.random.Random

/** Tabs available on the Clip Discover screen. */
enum class ClipDiscoverTab {
    FOR_YOU,
    TRENDING,
    MOOD,
    FOR_PLAYLIST,
}

/**
 * Pure math for clamping and positioning a highlight preview clip window.
 */
object ClipWindowMath {
    const val DEFAULT_CLIP_DURATION_MS = 20_000L
    const val MIN_CLIP_DURATION_MS = 8_000L

    data class Window(
        val startMs: Long,
        val durationMs: Long,
    ) {
        val endMs: Long get() = startMs + durationMs
    }

    /**
     * Computes a safe `[startMs, startMs + durationMs]` preview window inside a
     * track of [trackDurationMs] (or unconstrained when [trackDurationMs] <= 0).
     */
    fun clampWindow(
        requestedStartMs: Long,
        trackDurationMs: Long,
        clipLengthMs: Long = DEFAULT_CLIP_DURATION_MS,
    ): Window {
        val safeClip = clipLengthMs.coerceAtLeast(MIN_CLIP_DURATION_MS)
        if (trackDurationMs <= 0L) {
            return Window(
                startMs = requestedStartMs.coerceAtLeast(0L),
                durationMs = safeClip,
            )
        }
        if (trackDurationMs <= safeClip) {
            return Window(startMs = 0L, durationMs = trackDurationMs)
        }
        val maxStart = (trackDurationMs - safeClip).coerceAtLeast(0L)
        return Window(
            startMs = requestedStartMs.coerceIn(0L, maxStart),
            durationMs = safeClip,
        )
    }

    /** Maps a scrubber fraction in `[0f, 1f]` onto a clamped preview window start. */
    fun startForFraction(
        fraction: Float,
        trackDurationMs: Long,
        clipLengthMs: Long = DEFAULT_CLIP_DURATION_MS,
    ): Long {
        if (trackDurationMs <= 0L) return 0L
        val target = (fraction.coerceIn(0f, 1f) * trackDurationMs).toLong()
        return clampWindow(target, trackDurationMs, clipLengthMs).startMs
    }
}

/**
 * Multi-signal discovery & TasteBrain-powered ranking feed for Clip Discover.
 *
 * Pure mixing, deduplication, and artist-diversity helpers remain standalone so
 * JVM unit tests verify them directly without Android or network dependencies.
 */
object ClipDiscoverFeed {

    private const val YOUTUBE_ID_LENGTH = 11
    const val DEFAULT_BATCH_SIZE = 36
    const val DEFAULT_MAX_PER_ARTIST = 2

    /**
     * Builds the personalized "For You" feed by pulling candidates from 5
     * independent graphs (YTM Mix, YTM Track Radios, Home Quick Picks,
     * 2-Hop Similar Artists + Deep Cuts, and Deezer Cross-Platform Related)
     * and scoring them with [TasteRanker] across A1–A8.
     */
    suspend fun loadRankedForYou(
        homeShelves: List<HomeShelf> = emptyList(),
        localSongs: List<Song> = emptyList(),
        mode: DiscoveryMode = DiscoveryMode.BALANCED,
        session: SessionTasteState = SessionTasteState(),
        targetPlaylistDna: PlaylistDna? = null,
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<RankedRecommendation>> = runCatching {
        coroutineScope {
            val historyAsync = async { YtMusicRepository.recentHistory().getOrNull().orEmpty() }
            val mixesAsync = async { YtMusicRepository.mixedForYou().getOrNull().orEmpty() }
            val quickPicksAsync = async {
                YtMusicRepository.quickPicks(
                    excludeSongIds = excludeVideoIds,
                    shelves = homeShelves.takeIf { it.isNotEmpty() },
                ).getOrNull().orEmpty()
            }

            val history = historyAsync.await()
            val mixes = mixesAsync.await()

            val discoverOrSupermix = mixes.firstOrNull {
                val t = it.title.lowercase(Locale.ROOT)
                "discover" in t || "supermix" in t
            } ?: mixes.firstOrNull()

            val mixTracksAsync = async {
                val playlistId = discoverOrSupermix?.browseId?.removePrefix("VL") ?: return@async emptyList()
                YtMusicRepository.watchQueue(WatchTarget(playlistId = playlistId))
                    .getOrNull().orEmpty().shuffled(random)
                    .mapIndexed { idx, song ->
                        DiscoveryCandidate(song, CandidateSource.YTM_MIX, seedLabel = discoverOrSupermix.title, sourceRank = idx)
                    }
            }

            val seedPool = (history.take(30) + localSongs.take(20))
                .filter(::isPlayableYouTubeSong)
                .distinctBy { it.videoId }
            val radioSeeds = seedPool.shuffled(random).take(3)
            val radioAsync = radioSeeds.map { seed ->
                async {
                    YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
                        .drop(1)
                        .shuffled(random)
                        .mapIndexed { idx, song ->
                            DiscoveryCandidate(song, CandidateSource.YTM_RADIO, seedLabel = seed.artist, sourceRank = idx)
                        }
                }
            }

            // Cross-source artist seeds: combine TasteBrain's learned favorites with recent/local artists.
            val brainTopArtists = TasteBrain.engine.topLikedArtists(limit = 6)
            val historyArtists = (history.take(25) + localSongs.take(15))
                .map { it.artist.split(",", " & ", " feat", " ft.").first().trim() }
                .filter { it.isNotBlank() }
                .distinctBy(::normalizePrimaryArtist)
            val familiarKeys = (brainTopArtists + historyArtists.map(::normalizePrimaryArtist)).toSet()
            val artistSeeds = (brainTopArtists + historyArtists).distinctBy(::normalizePrimaryArtist)
            val muted = TasteBrain.engine.mutedArtists()

            val twoHopAsync = async {
                DiscoverySources.fetchTwoHopAndDeepCuts(
                    seedArtistNames = artistSeeds,
                    familiarArtistKeys = familiarKeys,
                    mutedArtists = muted,
                    random = random,
                )
            }
            val deezerAsync = async {
                DiscoverySources.fetchDeezerCrossPlatform(
                    seedArtistNames = artistSeeds,
                    familiarArtistKeys = familiarKeys,
                    mutedArtists = muted,
                    random = random,
                )
            }

            val quickPickCandidates = quickPicksAsync.await().shuffled(random).mapIndexed { idx, song ->
                DiscoveryCandidate(song, CandidateSource.YTM_MIX, sourceRank = idx)
            }
            val allCandidates = buildList {
                addAll(mixTracksAsync.await())
                addAll(radioAsync.awaitAll().flatten())
                addAll(quickPickCandidates)
                addAll(twoHopAsync.await())
                addAll(deezerAsync.await())
            }.ifEmpty {
                YtMusicRepository.trendingSongs().getOrNull().orEmpty().shuffled(random).mapIndexed { idx, song ->
                    DiscoveryCandidate(song, CandidateSource.TRENDING, sourceRank = idx)
                }
            }

            rankWithFallback(
                candidates = allCandidates,
                mode = mode,
                session = session,
                targetPlaylistDna = targetPlaylistDna,
                excludeVideoIds = excludeVideoIds,
                seenVideoIds = seenVideoIds,
                random = random,
            )
        }
    }

    /** Loads regional/global trending hits personalized through [TasteRanker]. */
    suspend fun loadRankedTrending(
        mode: DiscoveryMode = DiscoveryMode.BALANCED,
        session: SessionTasteState = SessionTasteState(),
        targetPlaylistDna: PlaylistDna? = null,
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<RankedRecommendation>> = YtMusicRepository.trendingSongs().map { raw ->
        val candidates = raw.mapIndexed { idx, song ->
            DiscoveryCandidate(song, CandidateSource.TRENDING, sourceRank = idx)
        }
        rankWithFallback(
            candidates = candidates,
            mode = mode,
            session = session,
            targetPlaylistDna = targetPlaylistDna,
            excludeVideoIds = excludeVideoIds,
            seenVideoIds = seenVideoIds,
            random = random,
        )
    }

    /** Loads a mood-steered discovery feed personalized through [TasteRanker]. */
    suspend fun loadRankedMood(
        mood: TopPickMood,
        mode: DiscoveryMode = DiscoveryMode.BALANCED,
        session: SessionTasteState = SessionTasteState(),
        targetPlaylistDna: PlaylistDna? = null,
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<RankedRecommendation>> = TopPicks.queue(TopPicks.moodStation(mood)).map { raw ->
        val candidates = raw.mapIndexed { idx, song ->
            DiscoveryCandidate(song, CandidateSource.MOOD_STATION, sourceRank = idx)
        }
        rankWithFallback(
            candidates = candidates,
            mode = mode,
            session = session,
            targetPlaylistDna = targetPlaylistDna,
            excludeVideoIds = excludeVideoIds,
            seenVideoIds = seenVideoIds,
            random = random,
        )
    }

    /**
     * Loads discovery songs tailored to a target playlist by combining 5-seed
     * playlist radios + 2-hop similar artists + Deezer related artists off the
     * playlist's core artists, scored tightly against [targetPlaylistDna].
     */
    suspend fun loadRankedForPlaylist(
        playlistSongs: List<Song>,
        targetPlaylistDna: PlaylistDna?,
        mode: DiscoveryMode = DiscoveryMode.BALANCED,
        session: SessionTasteState = SessionTasteState(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<RankedRecommendation>> = runCatching {
        val seeds = pickPlaylistSeeds(playlistSongs, maxSeeds = 5, random = random)
        if (seeds.isEmpty()) return@runCatching emptyList()

        val playlistArtists = playlistSongs
            .map { it.artist.split(",", " & ", " feat", " ft.").first().trim() }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key }
        val familiarKeys = playlistArtists.map(::normalizePrimaryArtist).toSet()
        val muted = TasteBrain.engine.mutedArtists()

        val candidates = coroutineScope {
            val radiosAsync = seeds.map { seed ->
                async {
                    YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
                        .drop(1)
                        .mapIndexed { idx, song ->
                            DiscoveryCandidate(
                                song = song,
                                source = CandidateSource.PLAYLIST_RADIO,
                                seedLabel = seed.artist,
                                sourceRank = idx,
                            )
                        }
                }
            }
            val twoHopAsync = async {
                DiscoverySources.fetchTwoHopAndDeepCuts(
                    seedArtistNames = playlistArtists,
                    familiarArtistKeys = familiarKeys,
                    mutedArtists = muted,
                    random = random,
                )
            }
            val deezerAsync = async {
                DiscoverySources.fetchDeezerCrossPlatform(
                    seedArtistNames = playlistArtists,
                    familiarArtistKeys = familiarKeys,
                    mutedArtists = muted,
                    random = random,
                )
            }
            radiosAsync.awaitAll().flatten() + twoHopAsync.await() + deezerAsync.await()
        }

        val playlistIds = playlistSongs.mapTo(HashSet()) { it.videoId }
        val playlistNames = playlistSongs.mapTo(HashSet()) { trackSignature(it) }
        rankWithFallback(
            candidates = candidates,
            mode = mode,
            session = session,
            targetPlaylistDna = targetPlaylistDna,
            excludeVideoIds = playlistIds,
            excludeSignatures = playlistNames,
            seenVideoIds = seenVideoIds,
            random = random,
        )
    }

    private fun rankWithFallback(
        candidates: List<DiscoveryCandidate>,
        mode: DiscoveryMode,
        session: SessionTasteState,
        targetPlaylistDna: PlaylistDna?,
        excludeVideoIds: Set<String> = emptySet(),
        excludeSignatures: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): List<RankedRecommendation> {
        val hour = LocalDateTime.now().hour
        val fresh = TasteRanker.rank(
            candidates = candidates,
            engine = TasteBrain.engine,
            session = session,
            mode = mode,
            targetPlaylistDna = targetPlaylistDna,
            hookinessOf = { id -> BestParts.knownHighlight(id)?.hookiness ?: 0f },
            genresOf = { artist -> ArtistFacts.genresFor(artist) },
            analysisOf = { id -> TasteBrain.cachedAnalysis(id) },
            excludeVideoIds = excludeVideoIds + seenVideoIds,
            excludeSignatures = excludeSignatures,
            hourOfDay = hour,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
            random = random,
        )
        if (fresh.size >= 10) return fresh
        return TasteRanker.rank(
            candidates = candidates,
            engine = TasteBrain.engine,
            session = session,
            mode = mode,
            targetPlaylistDna = targetPlaylistDna,
            hookinessOf = { id -> BestParts.knownHighlight(id)?.hookiness ?: 0f },
            genresOf = { artist -> ArtistFacts.genresFor(artist) },
            analysisOf = { id -> TasteBrain.cachedAnalysis(id) },
            excludeVideoIds = excludeVideoIds,
            excludeSignatures = excludeSignatures,
            hourOfDay = hour,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
            random = random,
        )
    }

    /**
     * Picks up to [maxSeeds] playable YouTube seeds from [playlist]: the most
     * recently added track first (reflecting current direction), plus random
     * tracks from the rest of the playlist.
     */
    internal fun pickPlaylistSeeds(
        playlist: List<Song>,
        maxSeeds: Int = 5,
        random: Random = Random.Default,
    ): List<Song> {
        val playable = playlist.filter(::isPlayableYouTubeSong).distinctBy { it.videoId }
        if (playable.isEmpty() || maxSeeds <= 0) return emptyList()
        if (playable.size <= maxSeeds) return playable.reversed()
        val newest = playable.last()
        val rest = playable.dropLast(1).shuffled(random).take(maxSeeds - 1)
        return listOf(newest) + rest
    }

    /**
     * Round-robin interleaves [buckets], filtering out videos/podcasts,
     * duplicates (by videoId and by normalized title+artist), excluded sets,
     * and enforcing an artist diversity cap ([maxPerArtist]).
     */
    internal fun blendBuckets(
        buckets: List<List<Song>>,
        excludeVideoIds: Set<String> = emptySet(),
        excludeSignatures: Set<String> = emptySet(),
        limit: Int = DEFAULT_BATCH_SIZE,
        maxPerArtist: Int = DEFAULT_MAX_PER_ARTIST,
    ): List<Song> {
        if (buckets.isEmpty() || limit <= 0) return emptyList()
        val usedIds = HashSet<String>(excludeVideoIds)
        val usedSignatures = HashSet<String>(excludeSignatures)
        val artistCounts = HashMap<String, Int>()
        val result = ArrayList<Song>(limit)
        val longest = buckets.maxOfOrNull { it.size } ?: 0

        for (i in 0 until longest) {
            for (bucket in buckets) {
                val song = bucket.getOrNull(i) ?: continue
                if (!isPlayableYouTubeSong(song)) continue
                val sig = trackSignature(song)
                if (song.videoId in usedIds || sig in usedSignatures) continue
                val primaryArtist = primaryArtistKey(song.artist)
                if (primaryArtist.isNotEmpty() && (artistCounts[primaryArtist] ?: 0) >= maxPerArtist) {
                    continue
                }
                usedIds.add(song.videoId)
                usedSignatures.add(sig)
                if (primaryArtist.isNotEmpty()) {
                    artistCounts[primaryArtist] = (artistCounts[primaryArtist] ?: 0) + 1
                }
                result.add(song)
                if (result.size >= limit) return result
            }
        }
        return result
    }

    internal fun isPlayableYouTubeSong(song: Song): Boolean =
        song.localUri == null &&
            !song.isVideo &&
            !song.isPodcast &&
            song.videoId.length == YOUTUBE_ID_LENGTH

    /** Normalizes title + lead artist so alternate YouTube uploads of the same track deduplicate. */
    internal fun trackSignature(song: Song): String {
        val title = song.title.lowercase(Locale.ROOT)
            .substringBefore(" (")
            .substringBefore(" [")
            .trim()
        val artist = primaryArtistKey(song.artist)
        return "$title|$artist"
    }

    internal fun primaryArtistKey(artist: String): String =
        artist.lowercase(Locale.ROOT)
            .split(",", " & ", " x ", " feat", " ft.")
            .first()
            .trim()
}
