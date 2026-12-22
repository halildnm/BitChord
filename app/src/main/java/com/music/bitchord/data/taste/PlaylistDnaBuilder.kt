package com.music.bitchord.data.taste

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.smart.TrackAnalysis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Builds per-playlist DNA fingerprints from BitChord's local C++ audio analyses
 * ([TrackAnalysis]) and MusicBrainz artist genres, then scores how closely any
 * candidate track fits a given playlist (A2).
 */
object PlaylistDnaBuilder {

    /** Compact acoustic vector extracted from one [TrackAnalysis]. */
    data class AcousticSample(
        val bpm: Double,
        val energy: Double,
        val lowEnergy: Double,
        val vocal: Double,
        val key: String,
    )

    fun extractAcoustic(analysis: TrackAnalysis?): AcousticSample? {
        if (analysis == null || !analysis.isUsable) return null
        val energyMean = if (analysis.energyCurve.isNotEmpty()) {
            analysis.energyCurve.map { it.energy }.average()
        } else {
            0.5
        }
        val lowEnergyMean = if (analysis.lowEnergyCurve.isNotEmpty()) {
            analysis.lowEnergyCurve.map { it.energy }.average()
        } else {
            energyMean * 0.7
        }
        return AcousticSample(
            bpm = analysis.bpm,
            energy = energyMean.coerceIn(0.0, 2.0),
            lowEnergy = lowEnergyMean.coerceIn(0.0, 2.0),
            vocal = analysis.vocalProbability.coerceIn(0.0, 1.0),
            key = analysis.key.trim(),
        )
    }

    /** Builds a [PlaylistDna] fingerprint from [songs] using available cached metadata. */
    fun build(
        playlistId: String,
        playlistTitle: String,
        songs: List<Song>,
        genresOf: (artistName: String) -> List<String>,
        analysisOf: (videoId: String) -> TrackAnalysis?,
        nowMs: Long = System.currentTimeMillis(),
    ): PlaylistDna {
        val artistCounts = LinkedHashMap<String, Double>()
        val genreCounts = LinkedHashMap<String, Double>()
        val samples = ArrayList<AcousticSample>()

        songs.forEach { song ->
            val artistKey = normalizePrimaryArtist(song.artist)
            if (artistKey.isNotEmpty()) {
                artistCounts[artistKey] = (artistCounts[artistKey] ?: 0.0) + 1.0
                genresOf(song.artist).forEach { g ->
                    val gk = g.trim().lowercase()
                    if (gk.isNotEmpty()) genreCounts[gk] = (genreCounts[gk] ?: 0.0) + 1.0
                }
            }
            extractAcoustic(analysisOf(song.videoId))?.let { samples += it }
        }

        val maxArtist = artistCounts.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val artistWeights = artistCounts.entries
            .sortedByDescending { it.value }
            .take(MAX_DNA_ARTISTS)
            .associate { it.key to (it.value / maxArtist) }

        val maxGenre = genreCounts.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val genreWeights = genreCounts.entries
            .sortedByDescending { it.value }
            .take(MAX_DNA_GENRES)
            .associate { it.key to (it.value / maxGenre) }

        val acoustic = aggregateAcoustic(samples)

        return PlaylistDna(
            playlistId = playlistId,
            playlistTitle = playlistTitle,
            artistWeights = artistWeights,
            genreWeights = genreWeights,
            acoustic = acoustic,
            trackCount = songs.size,
            updatedAtMs = nowMs,
        )
    }

    fun aggregateAcoustic(samples: List<AcousticSample>): AcousticProfile? {
        if (samples.isEmpty()) return null
        val bpmMean = samples.map { it.bpm }.average()
        val bpmVar = samples.map { (it.bpm - bpmMean) * (it.bpm - bpmMean) }.average()
        val bpmStd = sqrt(bpmVar).coerceIn(8.0, 40.0)
        val energyMean = samples.map { it.energy }.average()
        val lowMean = samples.map { it.lowEnergy }.average()
        val vocalMean = samples.map { it.vocal }.average()
        val dominantKeys = samples.mapNotNull { it.key.takeIf { k -> k.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(3)
            .map { it.key }
        return AcousticProfile(
            bpmMean = bpmMean,
            bpmStd = bpmStd,
            energyMean = energyMean,
            lowEnergyMean = lowMean,
            vocalMean = vocalMean,
            dominantKeys = dominantKeys,
            sampleCount = samples.size,
        )
    }

    /**
     * Computes compatibility in `[0.0, 1.0]` between a candidate [song] and a
     * playlist's [dna]. Gracefully re-weights available evidence when acoustic
     * analysis or genres aren't cached yet for an unplayed track.
     */
    fun compatibilityScore(
        song: Song,
        songGenres: List<String>,
        songAnalysis: TrackAnalysis?,
        dna: PlaylistDna,
        seedArtistHint: String? = null,
    ): Double {
        var weightedSum = 0.0
        var totalWeight = 0.0

        // 1. Artist presence / neighborhood signal
        val primary = normalizePrimaryArtist(song.artist)
        val seedPrimary = seedArtistHint?.let(::normalizePrimaryArtist)
        val directArtist = dna.artistWeights[primary] ?: 0.0
        val seedArtist = if (seedPrimary != null) (dna.artistWeights[seedPrimary] ?: 0.0) * 0.75 else 0.0
        val artistSignal = maxOf(directArtist, seedArtist)
        if (dna.artistWeights.isNotEmpty()) {
            val w = if (artistSignal > 0.0) 0.42 else 0.18
            weightedSum += artistSignal * w
            totalWeight += w
        }

        // 2. Genre overlap signal
        val normalizedGenres = songGenres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (normalizedGenres.isNotEmpty() && dna.genreWeights.isNotEmpty()) {
            val hits = normalizedGenres.mapNotNull { dna.genreWeights[it] }
            val genreSignal = if (hits.isEmpty()) 0.0
            else (hits.sum() / min(normalizedGenres.size, 3).toDouble()).coerceIn(0.0, 1.0)
            weightedSum += genreSignal * 0.38
            totalWeight += 0.38
        }

        // 3. Acoustic texture similarity (BPM w/ half/double-time tolerance + energy + bass + vocal + key)
        val sample = extractAcoustic(songAnalysis)
        val target = dna.acoustic
        if (sample != null && target != null) {
            val bpmSim = bpmSimilarity(sample.bpm, target.bpmMean, target.bpmStd)
            val energySim = exp(-abs(sample.energy - target.energyMean) * 2.2)
            val bassSim = exp(-abs(sample.lowEnergy - target.lowEnergyMean) * 2.2)
            val vocalSim = 1.0 - abs(sample.vocal - target.vocalMean).coerceIn(0.0, 1.0)
            val keyBonus = if (sample.key.isNotEmpty() && sample.key in target.dominantKeys) 1.0 else 0.55
            val acousticScore = (bpmSim * 0.38 + energySim * 0.24 + bassSim * 0.16 + vocalSim * 0.14 + keyBonus * 0.08)
                .coerceIn(0.0, 1.0)
            weightedSum += acousticScore * 0.45
            totalWeight += 0.45
        }

        if (totalWeight <= 0.0) return 0.0
        return (weightedSum / totalWeight).coerceIn(0.0, 1.0)
    }

    /** Half-time / double-time aware Gaussian BPM similarity in `[0.0, 1.0]`. */
    internal fun bpmSimilarity(candidateBpm: Double, targetMean: Double, targetStd: Double): Double {
        if (candidateBpm <= 0.0 || targetMean <= 0.0) return 0.5
        val diff = minOf(
            abs(candidateBpm - targetMean),
            abs(candidateBpm * 2.0 - targetMean),
            abs(candidateBpm * 0.5 - targetMean),
        )
        val sigma = targetStd.coerceAtLeast(10.0) * 1.4
        return exp(-(diff * diff) / (2.0 * sigma * sigma)).coerceIn(0.0, 1.0)
    }

    /**
     * Finds the strongest-matching playlist for [song] across all known [dnas],
     * returning null if no playlist reaches the confidence floor ([MIN_SUGGEST_FIT]).
     */
    fun bestMatchingPlaylist(
        song: Song,
        songGenres: List<String>,
        songAnalysis: TrackAnalysis?,
        dnas: Collection<PlaylistDna>,
        seedArtistHint: String? = null,
        excludePlaylistId: String? = null,
    ): PlaylistMatch? {
        var best: PlaylistMatch? = null
        for (dna in dnas) {
            if (dna.playlistId == excludePlaylistId || dna.trackCount < 2) continue
            val fit = compatibilityScore(song, songGenres, songAnalysis, dna, seedArtistHint)
            if (fit >= MIN_SUGGEST_FIT) {
                val pct = (fit * 100.0).roundToInt().coerceIn(58, 99)
                if (best == null || pct > best.matchPercent) {
                    best = PlaylistMatch(
                        playlistId = dna.playlistId,
                        playlistTitle = dna.playlistTitle,
                        matchPercent = pct,
                    )
                }
            }
        }
        return best
    }

    private const val MAX_DNA_ARTISTS = 80
    private const val MAX_DNA_GENRES = 24
    private const val MIN_SUGGEST_FIT = 0.58
}
