package com.music.bitchord.data.taste

import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/** Four circadian listening windows used for context-aware recommendations (A6). */
@Serializable
enum class TimeSlot {
    MORNING, // 06..10
    DAY,     // 11..17
    EVENING, // 18..22
    NIGHT,   // 23..05
    ;

    companion object {
        fun forHour(hour: Int): TimeSlot = when (hour.floorMod(24)) {
            in 6..10 -> MORNING
            in 11..17 -> DAY
            in 18..22 -> EVENING
            else -> NIGHT
        }

        private fun Int.floorMod(mod: Int): Int {
            val r = this % mod
            return if (r < 0) r + mod else r
        }
    }
}

/** User-selectable exploration vs. exploitation dial (A7). */
enum class DiscoveryMode {
    /** High precision: strongly prefers proven taste, playlist DNA, and active session vibe. */
    PRECISE,

    /** Balanced mix of familiar taste and fresh adjacent discovery. */
    BALANCED,

    /** Adventure mode: elevates unfamiliar artists, cross-platform graph gems, and deep cuts. */
    EXPLORE,
}

/** Where a discovery candidate originated — tracked by the Thompson Sampling bandit (A7). */
@Serializable
enum class CandidateSource {
    YTM_MIX,
    YTM_RADIO,
    SIMILAR_ARTISTS_2HOP,
    DEEZER_RELATED,
    DEEP_CUTS,
    TRENDING,
    MOOD_STATION,
    PLAYLIST_RADIO,
}

/** Implicit and explicit feedback events captured across the app (A1). */
enum class TasteSignal(
    val weight: Double,
    val banditSuccess: Double = 0.0,
    val banditFailure: Double = 0.0,
) {
    ADD_TO_PLAYLIST(weight = 10.0, banditSuccess = 1.0),
    LIKE(weight = 8.0, banditSuccess = 0.7),
    PLAY_FULL_FROM_PREVIEW(weight = 7.0, banditSuccess = 0.8),
    MAIN_COMPLETED(weight = 6.0),
    PREVIEW_LONG_DWELL(weight = 4.0, banditSuccess = 0.4),
    MAIN_PLAYED(weight = 3.0),
    PREVIEW_QUICK_SKIP(weight = -3.0, banditFailure = 0.5),
    MAIN_QUICK_SKIP(weight = -4.0),
    DISMISS_TRACK(weight = -15.0, banditFailure = 1.5),
    MUTE_ARTIST(weight = -25.0, banditFailure = 2.0),
}

/** Time-decaying affinity entry so recent listening dominates over stale bursts (A1). */
@Serializable
data class DecayedScore(
    val score: Double = 0.0,
    val updatedAtMs: Long = 0L,
    val positives: Int = 0,
    val negatives: Int = 0,
) {
    fun decayedAt(nowMs: Long): Double {
        if (score == 0.0) return 0.0
        val ageDays = ((nowMs - updatedAtMs).coerceAtLeast(0L)).toDouble() / DAY_MS
        val factor = WEEKLY_DECAY.pow(ageDays / 7.0)
        return score * factor
    }

    fun applyDelta(delta: Double, nowMs: Long): DecayedScore {
        val current = decayedAt(nowMs)
        val next = (current + delta).coerceIn(-MAX_SCORE, MAX_SCORE)
        return DecayedScore(
            score = next,
            updatedAtMs = nowMs,
            positives = positives + if (delta > 0.0) 1 else 0,
            negatives = negatives + if (delta < 0.0) 1 else 0,
        )
    }

    companion object {
        private const val DAY_MS = 86_400_000.0
        private const val WEEKLY_DECAY = 0.88
        private const val MAX_SCORE = 120.0
    }
}

/**
 * Beta-distribution arm for Thompson Sampling over [CandidateSource]s (A7).
 *
 * Tracks playlist-conversion success vs. skip/dismiss failure for each source
 * so the recommender automatically allocates more slots to sources that work
 * for this specific listener.
 */
@Serializable
data class BanditArm(
    val alpha: Double = DEFAULT_ALPHA,
    val beta: Double = DEFAULT_BETA,
) {
    fun mean(): Double = alpha / (alpha + beta).coerceAtLeast(1e-6)

    fun observe(success: Double, failure: Double): BanditArm {
        // Soft sliding cap keeps the bandit responsive if listener taste shifts.
        val total = alpha + beta + success + failure
        val scale = if (total > MAX_EFFECTIVE_OBSERVATIONS) MAX_EFFECTIVE_OBSERVATIONS / total else 1.0
        return BanditArm(
            alpha = ((alpha + success) * scale).coerceAtLeast(1.0),
            beta = ((beta + failure) * scale).coerceAtLeast(1.0),
        )
    }

    /** Samples from Beta(alpha, beta) via Marsaglia-Tsang Gamma draws. */
    fun sample(random: Random = Random.Default): Double {
        val x = sampleGamma(alpha.coerceAtLeast(0.5), random)
        val y = sampleGamma(beta.coerceAtLeast(0.5), random)
        val sum = x + y
        return if (sum > 0.0) (x / sum).coerceIn(0.0, 1.0) else mean()
    }

    companion object {
        const val DEFAULT_ALPHA = 2.5
        const val DEFAULT_BETA = 4.5
        private const val MAX_EFFECTIVE_OBSERVATIONS = 60.0

        private fun sampleGamma(shape: Double, random: Random): Double {
            if (shape < 1.0) {
                val u = random.nextDouble().coerceIn(1e-9, 1.0)
                return sampleGamma(shape + 1.0, random) * u.pow(1.0 / shape)
            }
            val d = shape - 1.0 / 3.0
            val c = 1.0 / sqrt(9.0 * d)
            while (true) {
                val z = nextGaussian(random)
                val v = (1.0 + c * z).let { it * it * it }
                if (v <= 0.0) continue
                val u = random.nextDouble().coerceIn(1e-12, 1.0)
                if (u < 1.0 - 0.0331 * (z * z) * (z * z)) return d * v
                if (ln(u) < 0.5 * z * z + d * (1.0 - v + ln(v))) return d * v
            }
        }

        private fun nextGaussian(random: Random): Double {
            val u1 = random.nextDouble().coerceIn(1e-12, 1.0)
            val u2 = random.nextDouble()
            return sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2.0 * Math.PI * u2)
        }
    }
}

/** Acoustic signature aggregated from BitChord's C++ [com.music.bitchord.playback.smart.TrackAnalysis] (A2). */
@Serializable
data class AcousticProfile(
    val bpmMean: Double,
    val bpmStd: Double,
    val energyMean: Double,
    val lowEnergyMean: Double,
    val vocalMean: Double,
    val dominantKeys: List<String> = emptyList(),
    val sampleCount: Int = 0,
)

/** Per-playlist DNA fingerprint capturing artists, genres, and acoustic texture (A2). */
@Serializable
data class PlaylistDna(
    val playlistId: String,
    val playlistTitle: String,
    val artistWeights: Map<String, Double> = emptyMap(),
    val genreWeights: Map<String, Double> = emptyMap(),
    val acoustic: AcousticProfile? = null,
    val trackCount: Int = 0,
    val updatedAtMs: Long = 0L,
)

/** Best-matching playlist prediction for a candidate track (A2). */
data class PlaylistMatch(
    val playlistId: String,
    val playlistTitle: String,
    val matchPercent: Int,
)

/** Per-track behavioral stats persisted inside [TasteProfileSnapshot] for Dynamic Smart Playlists (P2). */
@Serializable
data class TrackTasteRecord(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val duration: String? = null,
    val completions: Int = 0,
    val quickSkips: Int = 0,
    val positives: Int = 0,
    val slotHits: Map<TimeSlot, Int> = emptyMap(),
    val lastInteractedMs: Long = 0L,
)

/** Full persisted on-device taste state. */
@Serializable
data class TasteProfileSnapshot(
    val version: Int = SCHEMA_VERSION,
    val artistAffinities: Map<String, DecayedScore> = emptyMap(),
    val genreAffinities: Map<String, DecayedScore> = emptyMap(),
    val slotArtists: Map<TimeSlot, Map<String, DecayedScore>> = emptyMap(),
    val slotGenres: Map<TimeSlot, Map<String, DecayedScore>> = emptyMap(),
    val dismissedVideoIds: Map<String, Long> = emptyMap(),
    val mutedArtists: Set<String> = emptySet(),
    val banditArms: Map<CandidateSource, BanditArm> = emptyMap(),
    val acousticTaste: AcousticProfile? = null,
    val playlistDnas: Map<String, PlaylistDna> = emptyMap(),
    val trackRecords: Map<String, TrackTasteRecord> = emptyMap(),
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/** Raw candidate returned by one of the discovery sources before scoring. */
data class DiscoveryCandidate(
    val song: Song,
    val source: CandidateSource,
    val seedLabel: String? = null,
    val sourceRank: Int = 0,
)

/** Transparent human-readable reason why a song was recommended (A8). */
sealed interface RecommendationReason {
    data class PlaylistFit(val playlistTitle: String, val matchPercent: Int) : RecommendationReason
    data object StrongHook : RecommendationReason
    data class SimilarToArtist(val artistName: String) : RecommendationReason
    data class CrossPlatformGem(val artistName: String) : RecommendationReason
    data class DeepCut(val artistName: String) : RecommendationReason
    data class TimeOfDayVibe(val slot: TimeSlot) : RecommendationReason
    data object SessionAdapted : RecommendationReason
    data object TrendingMatch : RecommendationReason
    data object FreshDiscovery : RecommendationReason
}

/** Final scored & explained recommendation shown in Clip Discover. */
data class RankedRecommendation(
    val song: Song,
    val score: Double,
    val source: CandidateSource,
    val seedLabel: String? = null,
    val reason: RecommendationReason,
    val suggestedPlaylist: PlaylistMatch? = null,
    val hookiness: Float = 0f,
)

/** Normalizes a primary artist name consistently across TasteBrain, PlaylistDna, and Ranking. */
internal fun normalizePrimaryArtist(rawArtist: String): String =
    rawArtist.lowercase(Locale.ROOT)
        .split(",", " & ", " x ", " feat", " ft.", " featuring ")
        .first()
        .trim()
