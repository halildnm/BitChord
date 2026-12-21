package com.music.bitchord.ui.clipdiscover

import com.music.bitchord.data.TopPicks
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.WatchTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
     * Computes a safe [startMs, startMs + durationMs] preview window inside a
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

    /** Maps a scrubber fraction in [0f, 1f] onto a clamped preview window start. */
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
 * Multi-signal discovery & blending engine that powers Instagram-Notes-style
 * rapid song discovery for BitChord playlists.
 *
 * Pure mixing, deduplication, and artist-diversity logic is separated from the
 * network loaders so it can be thoroughly verified with JVM unit tests.
 */
object ClipDiscoverFeed {

    private const val YOUTUBE_ID_LENGTH = 11
    const val DEFAULT_BATCH_SIZE = 36
    const val DEFAULT_MAX_PER_ARTIST = 2

    /**
     * Builds the personalized "For You" discovery batch by blending:
     * 1. Discover Mix / Supermix (when signed in)
     * 2. Radio stations seeded from 3–4 random recent/top tracks
     * 3. Home Quick Picks
     * 4. Trending tracks as a discovery floor when signed out or sparse
     */
    suspend fun loadForYou(
        homeShelves: List<HomeShelf> = emptyList(),
        localSongs: List<Song> = emptyList(),
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<Song>> = runCatching {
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
            }

            val seedPool = (history.take(30) + localSongs.take(20))
                .filter(::isPlayableYouTubeSong)
                .distinctBy { it.videoId }
            val seeds = seedPool.shuffled(random).take(3)
            val radioBuckets = seeds.map { seed ->
                async {
                    YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
                        .drop(1) // Drop the seed itself to keep discovery fresh.
                        .shuffled(random)
                }
            }.awaitAll()

            val mixTracks = mixTracksAsync.await()
            val quickPicks = quickPicksAsync.await().shuffled(random)

            val buckets = buildList {
                if (mixTracks.isNotEmpty()) add(mixTracks)
                addAll(radioBuckets.filter { it.isNotEmpty() })
                if (quickPicks.isNotEmpty()) add(quickPicks)
            }.ifEmpty {
                // Signed-out or cold account fallback: regional trending & charts.
                listOf(YtMusicRepository.trendingSongs().getOrNull().orEmpty().shuffled(random))
            }

            val fresh = blendBuckets(
                buckets = buckets,
                excludeVideoIds = excludeVideoIds + seenVideoIds,
                limit = DEFAULT_BATCH_SIZE,
                maxPerArtist = DEFAULT_MAX_PER_ARTIST,
            )
            if (fresh.size >= 10) {
                fresh
            } else {
                // If the user refreshed many times and exhausted unseen tracks, relax seen exclusion.
                blendBuckets(
                    buckets = buckets,
                    excludeVideoIds = excludeVideoIds,
                    limit = DEFAULT_BATCH_SIZE,
                    maxPerArtist = DEFAULT_MAX_PER_ARTIST,
                )
            }
        }
    }

    /** Loads regional/global trending songs & chart hits. */
    suspend fun loadTrending(
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<Song>> = YtMusicRepository.trendingSongs().map { raw ->
        val fresh = blendBuckets(
            buckets = listOf(raw),
            excludeVideoIds = excludeVideoIds + seenVideoIds,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
        )
        if (fresh.size >= 10) fresh
        else blendBuckets(
            buckets = listOf(raw.shuffled(random)),
            excludeVideoIds = excludeVideoIds,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
        )
    }

    /** Loads a mood-steered discovery feed via [TopPicks.moodStation]. */
    suspend fun loadMood(
        mood: TopPickMood,
        excludeVideoIds: Set<String> = emptySet(),
        seenVideoIds: Set<String> = emptySet(),
    ): Result<List<Song>> = TopPicks.queue(TopPicks.moodStation(mood)).map { raw ->
        val fresh = blendBuckets(
            buckets = listOf(raw),
            excludeVideoIds = excludeVideoIds + seenVideoIds,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
        )
        if (fresh.size >= 10) fresh
        else blendBuckets(
            buckets = listOf(raw),
            excludeVideoIds = excludeVideoIds,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
        )
    }

    /**
     * Loads discovery songs tailored to a target playlist by seeding up to 5
     * radio stations from its existing tracks and excluding everything already
     * in the playlist (by id and by normalized title/artist).
     */
    suspend fun loadForPlaylist(
        playlistSongs: List<Song>,
        seenVideoIds: Set<String> = emptySet(),
        random: Random = Random.Default,
    ): Result<List<Song>> = runCatching {
        val seeds = pickPlaylistSeeds(playlistSongs, maxSeeds = 5, random = random)
        if (seeds.isEmpty()) return@runCatching emptyList()
        val stations = coroutineScope {
            seeds.map { seed ->
                async {
                    YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty().drop(1)
                }
            }.awaitAll()
        }
        val playlistIds = playlistSongs.mapTo(HashSet()) { it.videoId }
        val playlistNames = playlistSongs.mapTo(HashSet()) { trackSignature(it) }
        val fresh = blendBuckets(
            buckets = stations,
            excludeVideoIds = playlistIds + seenVideoIds,
            excludeSignatures = playlistNames,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
        )
        if (fresh.size >= 8) fresh
        else blendBuckets(
            buckets = stations,
            excludeVideoIds = playlistIds,
            excludeSignatures = playlistNames,
            limit = DEFAULT_BATCH_SIZE,
            maxPerArtist = DEFAULT_MAX_PER_ARTIST,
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
