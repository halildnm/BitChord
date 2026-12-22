package com.music.bitchord.data.playlist

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.taste.CandidateSource
import com.music.bitchord.data.taste.DiscoveryCandidate
import com.music.bitchord.data.taste.DiscoverySources
import com.music.bitchord.data.taste.PlaylistDnaBuilder
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.normalizePrimaryArtist
import com.music.bitchord.playback.smart.TrackAnalysis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** DJ ordering strategies for [PlaylistCurator.orderForDjFlow] (P1). */
enum class DjFlowMode {
    /** Smooth arc: gentle warm-up -> peak around 65% -> relaxing cooldown. */
    WARMUP_PEAK_COOLDOWN,

    /** Monotonically rising tempo — ideal for workouts and driving. */
    RISING_TEMPO,

    /** Camelot Wheel harmonic path minimizing key & BPM jumps for seamless AutoMix. */
    HARMONIC_CAMELOT,
}

/** Musical key mapped onto the 12-hour Camelot Wheel (`1A`..`12B`). */
data class CamelotKey(val number: Int, val mode: Char) {

    fun code(): String = "$number$mode"

    /**
     * Harmonic distance between two Camelot keys:
     * - 0: identical key
     * - 1: adjacent wheel step (±1 same mode) or relative major/minor (same number, A↔B)
     * - 2+: larger harmonic jump
     */
    fun distanceTo(other: CamelotKey): Int {
        if (this == other) return 0
        val ringSteps = min(
            (number - other.number).floorMod(12),
            (other.number - number).floorMod(12),
        )
        if (mode == other.mode) return ringSteps
        if (ringSteps == 0) return 1
        return ringSteps + 1
    }

    companion object {
        private fun Int.floorMod(m: Int): Int {
            val r = this % m
            return if (r < 0) r + m else r
        }

        private val CAMELOT_REGEX = Regex("^([1-9]|1[0-2])([ABab])$")

        // Standard Pitch Class -> Camelot mapping
        private val MINOR_MAP = mapOf(
            "ab" to 1, "g#" to 1,
            "eb" to 2, "d#" to 2,
            "bb" to 3, "a#" to 3,
            "f" to 4,
            "c" to 5,
            "g" to 6,
            "d" to 7,
            "a" to 8,
            "e" to 9,
            "b" to 10,
            "f#" to 11, "gb" to 11,
            "db" to 12, "c#" to 12,
        )

        private val MAJOR_MAP = mapOf(
            "b" to 1,
            "f#" to 2, "gb" to 2,
            "db" to 3, "c#" to 3,
            "ab" to 4, "g#" to 4,
            "eb" to 5, "d#" to 5,
            "bb" to 6, "a#" to 6,
            "f" to 7,
            "c" to 8,
            "g" to 9,
            "d" to 10,
            "a" to 11,
            "e" to 12,
        )

        fun parse(raw: String?): CamelotKey? {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null

            CAMELOT_REGEX.matchEntire(s)?.let { m ->
                return CamelotKey(m.groupValues[1].toInt(), m.groupValues[2].uppercase(Locale.ROOT)[0])
            }

            val lower = s.lowercase(Locale.ROOT)
                .replace("♯", "#")
                .replace("♭", "b")
                .replace("maj", " major")
                .replace("min", " minor")
                .trim()

            val tokens = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null

            val first = tokens[0]
            val rest = tokens.drop(1).joinToString(" ")
            val isMinor = rest.startsWith("minor") || (rest.isEmpty() && first.endsWith("m") && first.length >= 2)
            val root = if (rest.isEmpty() && first.endsWith("m") && first.length >= 2) {
                first.dropLast(1)
            } else {
                first
            }

            val num = if (isMinor) MINOR_MAP[root] else MAJOR_MAP[root]
            return num?.let { CamelotKey(it, if (isMinor) 'A' else 'B') }
        }
    }
}

/** Result of a DJ playlist sort pass (P1). */
data class DjOrderResult(
    val mode: DjFlowMode,
    val ordered: List<Song>,
    val analyzedCount: Int,
    val averageBpm: Int?,
    val harmonicTransitions: Int,
    val totalTransitions: Int,
    val changedPositions: Int,
)

/** Duplicate category detected by [PlaylistCurator.scanHealth] (P3). */
enum class DuplicateReason { EXACT_ID, SAME_TITLE_ARTIST }

data class DuplicateIssue(
    val kept: Song,
    val duplicate: Song,
    val reason: DuplicateReason,
)

data class VideoUpgradeIssue(
    val original: Song,
    val replacement: Song,
)

data class BrokenIssue(
    val song: Song,
)

data class PlaylistHealthReport(
    val duplicates: List<DuplicateIssue> = emptyList(),
    val videoUpgrades: List<VideoUpgradeIssue> = emptyList(),
    val brokenEntries: List<BrokenIssue> = emptyList(),
) {
    val totalIssues: Int get() = duplicates.size + videoUpgrades.size + brokenEntries.size
}

/** Structural gap diagnosed in a playlist (P4). */
enum class MissingLinkGap {
    MID_TEMPO_BRIDGE,
    HIGH_ENERGY_PEAK,
    CHILL_BREATHER,
    ARTIST_VARIETY,
}

data class MissingLinkAnalysis(
    val gap: MissingLinkGap,
    val analyzedTracks: Int,
    val lowBpmCount: Int,
    val midBpmCount: Int,
    val highBpmCount: Int,
    val uniqueArtistRatio: Float,
    val topGenres: List<String>,
)

data class MissingLinkReport(
    val analysis: MissingLinkAnalysis,
    val suggestions: List<Song>,
)

/**
 * Smart Playlist Curation engine powering:
 * - P1: DJ Flow auto-sorting (Warm-up/Peak/Cooldown, Rising Tempo, Camelot Harmonic)
 * - P3: Playlist Health Cleaner & Official Audio Upgrader
 * - P4: Playlist Missing-Link gap analysis & bridge recommendations
 */
object PlaylistCurator {

    private data class TrackMetric(
        val song: Song,
        val originalIndex: Int,
        val bpm: Double?,
        val energy: Double?,
        val camelot: CamelotKey?,
    ) {
        val foldedBpm: Double?
            get() = bpm?.let { raw ->
                when {
                    raw <= 0.0 -> null
                    raw < 72.0 -> raw * 2.0
                    raw > 175.0 -> raw / 2.0
                    else -> raw
                }
            }

        val intensity: Double
            get() {
                val e = (energy ?: 0.50).coerceIn(0.0, 1.4) / 1.4
                val b = ((foldedBpm ?: 112.0) - 70.0).coerceIn(0.0, 105.0) / 105.0
                return 0.55 * e + 0.45 * b
            }
    }

    // ── P1: DJ Flow Ordering ─────────────────────────────────────────────────

    fun orderForDjFlow(
        songs: List<Song>,
        mode: DjFlowMode,
        analysisOf: (videoId: String) -> TrackAnalysis?,
    ): DjOrderResult {
        if (songs.size <= 1) {
            return DjOrderResult(
                mode = mode,
                ordered = songs,
                analyzedCount = songs.count { PlaylistDnaBuilder.extractAcoustic(analysisOf(it.videoId)) != null },
                averageBpm = null,
                harmonicTransitions = 0,
                totalTransitions = 0,
                changedPositions = 0,
            )
        }

        val metrics = songs.mapIndexed { idx, song ->
            val acoustic = PlaylistDnaBuilder.extractAcoustic(analysisOf(song.videoId))
            TrackMetric(
                song = song,
                originalIndex = idx,
                bpm = acoustic?.bpm?.takeIf { it > 0.0 },
                energy = acoustic?.energy,
                camelot = CamelotKey.parse(acoustic?.key),
            )
        }

        val orderedMetrics = when (mode) {
            DjFlowMode.RISING_TEMPO -> orderRisingTempo(metrics)
            DjFlowMode.WARMUP_PEAK_COOLDOWN -> orderWarmupPeakCooldown(metrics)
            DjFlowMode.HARMONIC_CAMELOT -> orderHarmonicCamelot(metrics)
        }

        val orderedSongs = orderedMetrics.map { it.song }
        val analyzedCount = metrics.count { it.bpm != null || it.camelot != null }
        val bpms = metrics.mapNotNull { it.foldedBpm }
        val avgBpm = bpms.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        var harmonicPairs = 0
        val totalPairs = (orderedMetrics.size - 1).coerceAtLeast(0)
        for (i in 0 until totalPairs) {
            val a = orderedMetrics[i].camelot
            val b = orderedMetrics[i + 1].camelot
            if (a != null && b != null && a.distanceTo(b) <= 1) harmonicPairs++
        }
        val changed = orderedSongs.indices.count { i ->
            val origKey = songs[i].setVideoId ?: songs[i].videoId
            val nextKey = orderedSongs[i].setVideoId ?: orderedSongs[i].videoId
            origKey != nextKey
        }

        return DjOrderResult(
            mode = mode,
            ordered = orderedSongs,
            analyzedCount = analyzedCount,
            averageBpm = avgBpm,
            harmonicTransitions = harmonicPairs,
            totalTransitions = totalPairs,
            changedPositions = changed,
        )
    }

    private fun orderRisingTempo(metrics: List<TrackMetric>): List<TrackMetric> {
        val knownBpms = metrics.mapNotNull { it.foldedBpm }
        val medianBpm = if (knownBpms.isEmpty()) 112.0 else knownBpms.sorted()[knownBpms.size / 2]
        return metrics.sortedWith(
            compareBy<TrackMetric>(
                { it.foldedBpm ?: medianBpm },
                { it.energy ?: 0.5 },
                { it.originalIndex },
            ),
        )
    }

    private fun orderWarmupPeakCooldown(metrics: List<TrackMetric>): List<TrackMetric> {
        val ascending = metrics.sortedWith(
            compareBy<TrackMetric>({ it.intensity }, { it.foldedBpm ?: 112.0 }, { it.originalIndex }),
        )
        // Build an arc peaking at ~65% of the playlist:
        // assign lowest-to-highest tracks alternating between build-up (65%) and cooldown (35%).
        val n = ascending.size
        val peakIndex = ((n - 1) * 0.65).roundToInt().coerceIn(0, n - 1)
        val buildUp = ArrayList<TrackMetric>(peakIndex + 1)
        val cooldown = ArrayList<TrackMetric>(n - peakIndex)

        val buildTarget = peakIndex
        val coolTarget = (n - 1) - peakIndex
        val peak = ascending.last()
        val body = ascending.dropLast(1)

        var bCount = 0
        var cCount = 0
        body.forEach { item ->
            val buildFill = if (buildTarget == 0) 1.0 else bCount.toDouble() / buildTarget
            val coolFill = if (coolTarget == 0) 1.0 else cCount.toDouble() / coolTarget
            if (bCount < buildTarget && (cCount >= coolTarget || buildFill <= coolFill)) {
                buildUp += item
                bCount++
            } else {
                cooldown += item
                cCount++
            }
        }
        // Build-up ascends to peak; cooldown descends gently from peak to calmest closer.
        return buildUp + peak + cooldown.asReversed()
    }

    private fun harmonicTransitionCost(prev: TrackMetric, cand: TrackMetric): Double {
        val keyCost = when {
            prev.camelot != null && cand.camelot != null -> prev.camelot.distanceTo(cand.camelot) * 3.2
            prev.camelot == null && cand.camelot == null -> 1.8
            else -> 2.8
        }
        val bpmCost = when {
            prev.foldedBpm != null && cand.foldedBpm != null ->
                (abs(prev.foldedBpm!! - cand.foldedBpm!!) / 12.0).coerceAtMost(4.0)
            else -> 1.0
        }
        val energyCost = abs(prev.intensity - cand.intensity) * 2.0
        val artistPenalty = if (
            normalizePrimaryArtist(prev.song.artist).isNotEmpty() &&
            normalizePrimaryArtist(prev.song.artist) == normalizePrimaryArtist(cand.song.artist)
        ) {
            1.2
        } else {
            0.0
        }
        return keyCost + bpmCost + energyCost + artistPenalty
    }

    private fun orderHarmonicCamelot(metrics: List<TrackMetric>): List<TrackMetric> {
        if (metrics.size <= 2) return metrics

        // Candidate anchors: prefer endpoints (fewest harmonic neighbors) and calm openers.
        val withKey = metrics.filter { it.camelot != null }
        val anchors = if (withKey.size <= 12) {
            withKey.ifEmpty { metrics.take(6) }
        } else {
            withKey.sortedBy { m ->
                val neighbors = withKey.count { other -> other !== m && m.camelot!!.distanceTo(other.camelot!!) <= 1 }
                neighbors * 10.0 + m.intensity
            }.take(12)
        }

        var bestTour: List<TrackMetric> = metrics
        var bestScore = Double.POSITIVE_INFINITY

        for (anchor in anchors) {
            val remaining = metrics.toMutableList()
            val tour = ArrayList<TrackMetric>(metrics.size)
            tour += anchor
            remaining.remove(anchor)
            var totalCost = anchor.intensity * 0.25 // gentle tie-breaker favoring smoother openers

            while (remaining.isNotEmpty()) {
                val prev = tour.last()
                var chosenIdx = 0
                var chosenCost = Double.POSITIVE_INFINITY
                for (i in remaining.indices) {
                    val c = harmonicTransitionCost(prev, remaining[i])
                    if (c < chosenCost) {
                        chosenCost = c
                        chosenIdx = i
                    }
                }
                totalCost += chosenCost
                tour += remaining.removeAt(chosenIdx)
            }
            if (totalCost < bestScore) {
                bestScore = totalCost
                bestTour = tour
            }
        }
        return bestTour
    }

    // ── P3: Playlist Cleaner & Quality Upgrader ──────────────────────────────

    private val VIDEO_TAG_REGEX = Regex(
        "\\b(official\\s+(music\\s+)?video|music\\s+video|lyric\\s+video|official\\s+lyric|official\\s+visualizer|m/v|mv|live\\s+at|hd\\s+video)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val STRIP_PARENS_REGEX = Regex("[\\(\\[][^\\)\\]]*(official|video|audio|lyric|lyrics|hd|4k|hq|visualizer|mv|m/v|remaster|explicit|clean)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE)

    private val UNAVAILABLE_TITLES = setOf(
        "[deleted video]",
        "[private video]",
        "deleted video",
        "private video",
        "song unavailable",
        "unavailable",
    )

    internal fun cleanTrackTitle(title: String): String =
        STRIP_PARENS_REGEX.replace(title, "")
            .replace(Regex("\\s+"), " ")
            .trim()

    internal fun normalizedSongFingerprint(song: Song): String {
        val t = cleanTrackTitle(song.title)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        val a = normalizePrimaryArtist(song.artist)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        return "$t|$a"
    }

    internal fun looksLikeVideoUpload(song: Song): Boolean {
        if (song.isVideo) return true
        if (VIDEO_TAG_REGEX.containsMatchIn(song.title)) return true
        // Heuristic: missing album metadata AND unusually long bracketed title tag.
        return song.albumId.isNullOrBlank() &&
            song.title.contains("video", ignoreCase = true)
    }

    internal fun isBrokenEntry(song: Song): Boolean {
        if (song.videoId.isBlank()) return true
        val t = song.title.trim().lowercase(Locale.ROOT)
        return t.isEmpty() || t in UNAVAILABLE_TITLES
    }

    /** Quality score used to decide which copy to KEEP when duplicates collide. */
    private fun cleanlinessScore(song: Song): Int {
        var score = 0
        if (!looksLikeVideoUpload(song)) score += 20
        if (!song.albumId.isNullOrBlank()) score += 10
        if (!song.thumbnailUrl.isNullOrBlank()) score += 4
        if (!song.durationText.isNullOrBlank()) score += 2
        if (song.title == cleanTrackTitle(song.title)) score += 3
        return score
    }

    /** Instant, offline scan for duplicates and broken/unavailable entries. */
    fun scanLocalHealth(songs: List<Song>): PlaylistHealthReport {
        val broken = ArrayList<BrokenIssue>()
        val duplicates = ArrayList<DuplicateIssue>()

        val byVideoId = LinkedHashMap<String, Song>()
        val byFingerprint = LinkedHashMap<String, Song>()

        songs.forEach { song ->
            if (isBrokenEntry(song)) {
                broken += BrokenIssue(song)
                return@forEach
            }
            val existingById = byVideoId[song.videoId]
            if (existingById != null) {
                duplicates += DuplicateIssue(existingById, song, DuplicateReason.EXACT_ID)
                return@forEach
            }
            byVideoId[song.videoId] = song

            val fp = normalizedSongFingerprint(song)
            if (fp.length > 3 && !fp.startsWith("|")) {
                val existingFp = byFingerprint[fp]
                if (existingFp != null) {
                    if (cleanlinessScore(song) > cleanlinessScore(existingFp)) {
                        duplicates += DuplicateIssue(kept = song, duplicate = existingFp, reason = DuplicateReason.SAME_TITLE_ARTIST)
                        byFingerprint[fp] = song
                    } else {
                        duplicates += DuplicateIssue(kept = existingFp, duplicate = song, reason = DuplicateReason.SAME_TITLE_ARTIST)
                    }
                } else {
                    byFingerprint[fp] = song
                }
            }
        }

        return PlaylistHealthReport(
            duplicates = duplicates,
            videoUpgrades = emptyList(),
            brokenEntries = broken,
        )
    }

    /**
     * Full health scan: runs [scanLocalHealth] plus looks up official album/audio
     * replacements for music-video entries via YouTube Music search.
     */
    suspend fun scanHealthFull(
        songs: List<Song>,
        maxVideoLookups: Int = 8,
    ): PlaylistHealthReport = withContext(Dispatchers.IO) {
        val local = scanLocalHealth(songs)
        val duplicateIds = local.duplicates.map { it.duplicate.setVideoId ?: it.duplicate.videoId }.toSet()
        val brokenIds = local.brokenEntries.map { it.song.setVideoId ?: it.song.videoId }.toSet()

        val videoCandidates = songs.filter { song ->
            val key = song.setVideoId ?: song.videoId
            key !in duplicateIds && key !in brokenIds && looksLikeVideoUpload(song)
        }.take(maxVideoLookups)

        if (videoCandidates.isEmpty()) return@withContext local

        val gate = Semaphore(3)
        val upgrades = coroutineScope {
            videoCandidates.map { original ->
                async {
                    gate.withPermit {
                        findOfficialAudioReplacement(original)
                    }
                }
            }.awaitAll().filterNotNull()
        }

        local.copy(videoUpgrades = upgrades)
    }

    private suspend fun findOfficialAudioReplacement(original: Song): VideoUpgradeIssue? {
        val cleanTitle = cleanTrackTitle(original.title)
        val artist = normalizePrimaryArtist(original.artist)
        if (cleanTitle.isBlank()) return null
        val query = "$cleanTitle $artist".trim()
        val results = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull().orEmpty()
        val originalFp = normalizedSongFingerprint(original)

        val match = results.asSequence()
            .mapNotNull {
                when (it) {
                    is SearchResult.TopTrack -> it.song
                    is SearchResult.Track -> it.song
                    is SearchResult.Browse -> null
                }
            }
            .firstOrNull { cand ->
                cand.videoId != original.videoId &&
                    !looksLikeVideoUpload(cand) &&
                    normalizedSongFingerprint(cand) == originalFp
            }
        return match?.let { VideoUpgradeIssue(original = original, replacement = it) }
    }

    // ── P4: Playlist Missing-Link Analysis ───────────────────────────────────

    fun analyzeMissingLink(
        songs: List<Song>,
        analysisOf: (videoId: String) -> TrackAnalysis?,
        genresOf: (artistName: String) -> List<String>,
    ): MissingLinkAnalysis {
        var lowBpm = 0
        var midBpm = 0
        var highBpm = 0
        var lowEnergy = 0
        var highEnergy = 0
        var analyzed = 0

        val artistSet = LinkedHashSet<String>()
        val genreCounts = LinkedHashMap<String, Int>()

        songs.forEach { song ->
            val artist = normalizePrimaryArtist(song.artist)
            if (artist.isNotEmpty()) {
                artistSet += artist
                genresOf(song.artist).forEach { g ->
                    val gk = g.trim().lowercase(Locale.ROOT)
                    if (gk.isNotEmpty()) genreCounts[gk] = (genreCounts[gk] ?: 0) + 1
                }
            }
            val acoustic = PlaylistDnaBuilder.extractAcoustic(analysisOf(song.videoId)) ?: return@forEach
            analyzed++
            val bpm = when {
                acoustic.bpm <= 0.0 -> 0.0
                acoustic.bpm < 72.0 -> acoustic.bpm * 2.0
                acoustic.bpm > 175.0 -> acoustic.bpm / 2.0
                else -> acoustic.bpm
            }
            when {
                bpm in 1.0..99.9 -> lowBpm++
                bpm in 100.0..128.0 -> midBpm++
                bpm > 128.0 -> highBpm++
            }
            if (acoustic.energy < 0.45) lowEnergy++
            if (acoustic.energy > 0.72) highEnergy++
        }

        val uniqueRatio = if (songs.isEmpty()) 1f else artistSet.size.toFloat() / songs.size.toFloat()
        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(4)
            .map { it.key }

        val gap = when {
            songs.size >= 5 && uniqueRatio < 0.45f -> MissingLinkGap.ARTIST_VARIETY
            analyzed >= 3 && lowBpm > 0 && highBpm > 0 && midBpm <= (analyzed * 0.15) ->
                MissingLinkGap.MID_TEMPO_BRIDGE
            analyzed >= 3 && highBpm == 0 && highEnergy == 0 ->
                MissingLinkGap.HIGH_ENERGY_PEAK
            analyzed >= 3 && lowBpm == 0 && lowEnergy == 0 ->
                MissingLinkGap.CHILL_BREATHER
            analyzed >= 3 && midBpm < lowBpm && midBpm < highBpm ->
                MissingLinkGap.MID_TEMPO_BRIDGE
            else -> MissingLinkGap.ARTIST_VARIETY
        }

        return MissingLinkAnalysis(
            gap = gap,
            analyzedTracks = analyzed,
            lowBpmCount = lowBpm,
            midBpmCount = midBpm,
            highBpmCount = highBpm,
            uniqueArtistRatio = uniqueRatio,
            topGenres = topGenres,
        )
    }

    /**
     * Diagnoses the structural gap in a playlist and fetches 10 complementary
     * bridge tracks from multi-source discovery, tailored to the playlist's DNA.
     */
    suspend fun findMissingLinkTracks(
        playlistId: String,
        playlistTitle: String,
        songs: List<Song>,
        analysisOf: (videoId: String) -> TrackAnalysis?,
        genresOf: (artistName: String) -> List<String>,
        limit: Int = 10,
    ): MissingLinkReport = withContext(Dispatchers.IO) {
        val analysis = analyzeMissingLink(songs, analysisOf, genresOf)
        val dna = PlaylistDnaBuilder.build(
            playlistId = playlistId,
            playlistTitle = playlistTitle,
            songs = songs,
            genresOf = genresOf,
            analysisOf = analysisOf,
        )

        val existingIds = songs.map { it.videoId }.toHashSet()
        val existingFps = songs.map { normalizedSongFingerprint(it) }.toHashSet()
        val existingArtists = songs.map { normalizePrimaryArtist(it.artist) }.filter { it.isNotEmpty() }.toHashSet()

        val seeds = songs.shuffled().take(4)
        val mutedArtists = TasteBrain.snapshot().mutedArtists
        val rawCandidates = coroutineScope {
            val radioJobs = seeds.map { seed ->
                async {
                    YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty().mapIndexed { idx, s ->
                        DiscoveryCandidate(s, CandidateSource.PLAYLIST_RADIO, seed.title, idx)
                    }
                }
            }
            val seedArtists = songs.map { it.artist }.filter { it.isNotBlank() }.distinct().take(4)
            val twoHopJob = async {
                runCatching {
                    DiscoverySources.fetchTwoHopAndDeepCuts(
                        seedArtistNames = seedArtists,
                        familiarArtistKeys = existingArtists,
                        mutedArtists = mutedArtists,
                    )
                }.getOrDefault(emptyList())
            }
            val deezerJob = async {
                runCatching {
                    DiscoverySources.fetchDeezerCrossPlatform(
                        seedArtistNames = seedArtists,
                        familiarArtistKeys = existingArtists,
                        mutedArtists = mutedArtists,
                    )
                }.getOrDefault(emptyList())
            }
            radioJobs.awaitAll().flatten() + twoHopJob.await() + deezerJob.await()
        }

        val deduped = LinkedHashMap<String, DiscoveryCandidate>()
        rawCandidates.forEach { cand ->
            val s = cand.song
            if (s.videoId.isBlank() || s.isPodcast) return@forEach
            if (s.videoId in existingIds) return@forEach
            if (normalizedSongFingerprint(s) in existingFps) return@forEach
            if (TasteBrain.isSuppressed(s)) return@forEach
            deduped.putIfAbsent(s.videoId, cand)
        }

        val scored = deduped.values.map { cand ->
            val s = cand.song
            val candAnalysis = analysisOf(s.videoId)
            val candAcoustic = PlaylistDnaBuilder.extractAcoustic(candAnalysis)
            val dnaScore = PlaylistDnaBuilder.compatibilityScore(
                song = s,
                songGenres = genresOf(s.artist),
                songAnalysis = candAnalysis,
                dna = dna,
                seedArtistHint = cand.seedLabel,
            ) * 60.0

            val candArtist = normalizePrimaryArtist(s.artist)
            val gapBonus = when (analysis.gap) {
                MissingLinkGap.ARTIST_VARIETY ->
                    if (candArtist.isNotEmpty() && candArtist !in existingArtists) 24.0 else 2.0
                MissingLinkGap.MID_TEMPO_BRIDGE -> when {
                    candAcoustic != null && candAcoustic.bpm in 100.0..128.0 -> 26.0
                    cand.source == CandidateSource.PLAYLIST_RADIO -> 10.0
                    else -> 6.0
                }
                MissingLinkGap.HIGH_ENERGY_PEAK -> when {
                    candAcoustic != null && (candAcoustic.bpm > 124.0 || candAcoustic.energy > 0.70) -> 26.0
                    else -> 8.0
                }
                MissingLinkGap.CHILL_BREATHER -> when {
                    candAcoustic != null && (candAcoustic.bpm in 1.0..104.0 || candAcoustic.energy < 0.48) -> 26.0
                    else -> 8.0
                }
            }
            val sourceBonus = when (cand.source) {
                CandidateSource.SIMILAR_ARTISTS_2HOP, CandidateSource.DEEZER_RELATED -> 8.0
                else -> 4.0
            }
            s to (dnaScore + gapBonus + sourceBonus)
        }.sortedByDescending { it.second }

        // Cap at 1 track per artist so the 10 bridge tracks feel genuinely fresh.
        val picked = ArrayList<Song>(limit)
        val usedArtists = HashSet<String>()
        for ((song, _) in scored) {
            val artist = normalizePrimaryArtist(song.artist)
            if (artist.isNotEmpty() && !usedArtists.add(artist)) continue
            picked += song
            if (picked.size >= limit) break
        }

        MissingLinkReport(analysis = analysis, suggestions = picked)
    }
}
