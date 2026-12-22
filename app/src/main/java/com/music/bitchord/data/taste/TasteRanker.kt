package com.music.bitchord.data.taste

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.ui.clipdiscover.ClipDiscoverFeed
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Live short-term memory of the current Clip Discover session (A5).
 *
 * Captures the last [MAX_EVENTS] interactions (adds, long previews, skips,
 * dismissals) so upcoming tracks below the active row immediately adapt to
 * what the user is vibing with right now.
 */
class SessionTasteState {

    data class Event(
        val artistKey: String,
        val genres: List<String>,
        val acoustic: PlaylistDnaBuilder.AcousticSample?,
        val weight: Double,
    )

    private val events = ArrayDeque<Event>(MAX_EVENTS)

    @Synchronized
    fun record(
        song: Song,
        signal: TasteSignal,
        genres: List<String> = emptyList(),
        analysis: TrackAnalysis? = null,
    ) {
        val normalized = Event(
            artistKey = normalizePrimaryArtist(song.artist),
            genres = genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct(),
            acoustic = PlaylistDnaBuilder.extractAcoustic(analysis),
            weight = signal.weight,
        )
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast(normalized)
    }

    @Synchronized
    fun isEmpty(): Boolean = events.isEmpty()

    /**
     * Returns a live alignment delta in `[-20.0, +22.0]` measuring how closely
     * [song] matches (or clashes with) the current session's recent signals.
     */
    @Synchronized
    fun score(
        song: Song,
        genres: List<String>,
        analysis: TrackAnalysis?,
    ): Double {
        if (events.isEmpty()) return 0.0
        val primary = normalizePrimaryArtist(song.artist)
        val candGenres = genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val candAcoustic = PlaylistDnaBuilder.extractAcoustic(analysis)

        var total = 0.0
        val count = events.size
        events.forEachIndexed { idx, ev ->
            // Newer session interactions carry more weight than earlier ones.
            val recency = 0.55 + 0.45 * ((idx + 1).toDouble() / count)
            var sim = 0.0
            if (primary.isNotEmpty() && primary == ev.artistKey) {
                sim += 1.0
            }
            if (candGenres.isNotEmpty() && ev.genres.isNotEmpty()) {
                val overlap = ev.genres.count { it in candGenres }
                if (overlap > 0) {
                    sim += 0.65 * (overlap.toDouble() / ev.genres.size.coerceAtMost(3))
                }
            }
            if (candAcoustic != null && ev.acoustic != null) {
                val bpmSim = PlaylistDnaBuilder.bpmSimilarity(candAcoustic.bpm, ev.acoustic.bpm, 16.0)
                val energySim = exp(-abs(candAcoustic.energy - ev.acoustic.energy) * 2.0)
                val acousticSim = bpmSim * 0.6 + energySim * 0.4
                // Only nudge when clearly similar (>0.65) so dissimilar negatives don't penalize unrelated tracks.
                if (acousticSim > 0.65) {
                    sim += (acousticSim - 0.5) * 0.8
                }
            }
            if (sim > 0.0) {
                total += (ev.weight / 10.0) * sim * recency * 11.0
            }
        }
        return total.coerceIn(-20.0, 22.0)
    }

    @Synchronized
    fun clear() {
        events.clear()
    }

    private companion object {
        const val MAX_EVENTS = 10
    }
}

/**
 * Unified A1–A8 recommendation scorer, reason explainer, and live session
 * tail-reranker.
 */
object TasteRanker {

    /**
     * Scores, explains, diversifies, and orders [candidates] using:
     * - A1: Decaying artist/genre affinities & negative/muted suppression
     * - A2: Target [PlaylistDna] compatibility + cross-playlist best-match prediction
     * - A3: Multi-source candidate consensus bonus
     * - A4: YouTube heatmap hookiness score
     * - A5: Live [SessionTasteState] vibe alignment
     * - A6: Circadian [TimeSlot] context affinity
     * - A7: [DiscoveryMode] exploration dial + Thompson Sampling source bandit
     * - A8: Transparent [RecommendationReason] explaining why each track ranked high
     */
    fun rank(
        candidates: List<DiscoveryCandidate>,
        engine: TasteBrainEngine,
        session: SessionTasteState,
        mode: DiscoveryMode,
        targetPlaylistDna: PlaylistDna? = null,
        allPlaylistDnas: List<PlaylistDna> = engine.allPlaylistDnas(),
        hookinessOf: (videoId: String) -> Float = { 0f },
        genresOf: (artistName: String) -> List<String> = { emptyList() },
        analysisOf: (videoId: String) -> TrackAnalysis? = { null },
        excludeVideoIds: Set<String> = emptySet(),
        excludeSignatures: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        hourOfDay: Int = 12,
        limit: Int = ClipDiscoverFeed.DEFAULT_BATCH_SIZE,
        maxPerArtist: Int = ClipDiscoverFeed.DEFAULT_MAX_PER_ARTIST,
        random: Random = Random.Default,
    ): List<RankedRecommendation> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val slot = TimeSlot.forHour(hourOfDay)
        val sourceMultipliers = engine.sampleSourceBonuses(mode, random)
        val globalAcoustic = engine.acousticTaste()

        // 1. Deduplicate and count multi-source consensus (independent sources agreeing on a track).
        data class MergedCandidate(
            val primary: DiscoveryCandidate,
            val sources: MutableSet<CandidateSource>,
        )

        val byId = LinkedHashMap<String, MergedCandidate>()
        val seenSigs = HashSet<String>(excludeSignatures)

        for (cand in candidates) {
            val song = cand.song
            if (!ClipDiscoverFeed.isPlayableYouTubeSong(song)) continue
            if (song.videoId in excludeVideoIds) continue
            if (engine.isSuppressed(song, nowMs)) continue

            val existing = byId[song.videoId]
            if (existing != null) {
                existing.sources.add(cand.source)
                continue
            }
            val sig = ClipDiscoverFeed.trackSignature(song)
            if (!seenSigs.add(sig)) continue
            byId[song.videoId] = MergedCandidate(cand, linkedSetOf(cand.source))
        }

        if (byId.isEmpty()) return emptyList()

        // 2. Score every surviving candidate across all 8 dimensions.
        val scored = byId.values.map { merged ->
            val cand = merged.primary
            val song = cand.song
            val genres = genresOf(song.artist)
            val analysis = analysisOf(song.videoId)
            val hookiness = hookinessOf(song.videoId).coerceIn(0f, 1f)

            // A1: Global + contextual taste affinity
            val artistAff = engine.artistScore(song.artist, nowMs, slot)
            val genreAff = engine.genreScore(genres, nowMs, slot)
            val familiarBoost = when (mode) {
                DiscoveryMode.PRECISE -> (artistAff * 0.75 + genreAff * 0.65).coerceIn(-35.0, 32.0)
                DiscoveryMode.BALANCED -> (artistAff * 0.50 + genreAff * 0.55).coerceIn(-35.0, 24.0)
                DiscoveryMode.EXPLORE -> {
                    // In Explore mode, keep negative penalties strong, gently dampen over-familiar artists.
                    val artistPart = if (artistAff < 0.0) artistAff * 0.85 else (artistAff * 0.15).coerceAtMost(6.0)
                    val noveltyBonus = if (artistAff in -0.5..1.5) 10.0 else 0.0
                    (artistPart + genreAff * 0.45 + noveltyBonus).coerceIn(-35.0, 22.0)
                }
            }

            // A2: Target Playlist DNA + best-match suggestion across user's playlists
            val targetFit = targetPlaylistDna?.let { dna ->
                PlaylistDnaBuilder.compatibilityScore(
                    song = song,
                    songGenres = genres,
                    songAnalysis = analysis,
                    dna = dna,
                    seedArtistHint = cand.seedLabel,
                )
            } ?: 0.0
            val targetDnaPoints = when (mode) {
                DiscoveryMode.PRECISE -> targetFit * 30.0
                DiscoveryMode.BALANCED -> targetFit * 22.0
                DiscoveryMode.EXPLORE -> targetFit * 14.0
            }
            val suggestedPlaylist = PlaylistDnaBuilder.bestMatchingPlaylist(
                song = song,
                songGenres = genres,
                songAnalysis = analysis,
                dnas = allPlaylistDnas,
                seedArtistHint = cand.seedLabel,
                excludePlaylistId = targetPlaylistDna?.playlistId,
            )

            // Global acoustic affinity when no target playlist acoustic profile exists
            val acousticPoints = if (targetPlaylistDna?.acoustic == null && globalAcoustic != null) {
                val sample = PlaylistDnaBuilder.extractAcoustic(analysis)
                if (sample != null) {
                    val bpmSim = PlaylistDnaBuilder.bpmSimilarity(sample.bpm, globalAcoustic.bpmMean, globalAcoustic.bpmStd)
                    val energySim = exp(-abs(sample.energy - globalAcoustic.energyMean) * 2.0)
                    (bpmSim * 0.6 + energySim * 0.4) * 10.0
                } else 0.0
            } else 0.0

            // A3: Multi-source consensus bonus (2+ independent graphs recommending the same track)
            val consensusPoints = ((merged.sources.size - 1) * 11.0).coerceAtMost(22.0)

            // A4: Heatmap hookiness (catchy chorus / drop prominence)
            val hookPoints = hookiness.toDouble() * 14.0

            // A5: Live session vibe adaptation
            val sessionPoints = session.score(song, genres, analysis)

            // A6: Circadian time-of-day affinity
            val slotAff = engine.timeSlotAffinity(song.artist, genres, slot, nowMs)
            val timeSlotPoints = (slotAff * 0.45).coerceIn(-6.0, 11.0)

            // A7: Source rank decay + Thompson Sampling bandit multiplier
            val baseRankPoints = (18.0 - cand.sourceRank * 0.45).coerceIn(4.0, 18.0)
            val banditMult = sourceMultipliers[cand.source] ?: 1.0
            val sourcePoints = baseRankPoints * banditMult

            val jitterRange = when (mode) {
                DiscoveryMode.PRECISE -> 2.5
                DiscoveryMode.BALANCED -> 5.0
                DiscoveryMode.EXPLORE -> 9.0
            }
            val jitter = random.nextDouble() * jitterRange

            val rawTotal = 35.0 +
                familiarBoost +
                targetDnaPoints +
                acousticPoints +
                consensusPoints +
                hookPoints +
                sessionPoints +
                timeSlotPoints +
                sourcePoints +
                jitter
            val finalScore = rawTotal.coerceIn(1.0, 99.0)

            // A8: Pick the single clearest human-readable reason explaining why this track is here.
            val reason = pickReason(
                cand = cand,
                targetDna = targetPlaylistDna,
                targetFit = targetFit,
                suggestedPlaylist = suggestedPlaylist,
                sessionPoints = sessionPoints,
                hookiness = hookiness,
                timeSlotPoints = timeSlotPoints,
                slot = slot,
                mode = mode,
            )

            RankedRecommendation(
                song = song,
                score = finalScore,
                source = cand.source,
                seedLabel = cand.seedLabel,
                reason = reason,
                suggestedPlaylist = suggestedPlaylist,
                hookiness = hookiness,
            )
        }.sortedByDescending { it.score }

        // 3. Enforce artist cap & avoid back-to-back tracks by the same artist.
        return applyDiversity(scored, limit = limit, maxPerArtist = maxPerArtist)
    }

    /**
     * Real-time session reranker (A5): keeps items `0..anchorIndex` frozen so the
     * currently playing/tapped track never moves, purges any newly suppressed tracks
     * from the tail, and re-orders the remaining tail using fresh [session] signals
     * and updated [hookinessOf] values.
     */
    fun rerankTail(
        current: List<RankedRecommendation>,
        anchorIndex: Int,
        engine: TasteBrainEngine,
        session: SessionTasteState,
        mode: DiscoveryMode,
        targetPlaylistDna: PlaylistDna? = null,
        allPlaylistDnas: List<PlaylistDna> = engine.allPlaylistDnas(),
        hookinessOf: (videoId: String) -> Float = { 0f },
        genresOf: (artistName: String) -> List<String> = { emptyList() },
        analysisOf: (videoId: String) -> TrackAnalysis? = { null },
        nowMs: Long = System.currentTimeMillis(),
        hourOfDay: Int = 12,
    ): List<RankedRecommendation> {
        if (current.isEmpty()) return emptyList()
        val split = (anchorIndex + 1).coerceIn(0, current.size)
        val frozenHead = current.subList(0, split).filterNot { engine.isSuppressed(it.song, nowMs) }
        val tail = current.subList(split, current.size)
        if (tail.isEmpty()) return frozenHead

        val tailCandidates = tail.mapIndexed { idx, rec ->
            DiscoveryCandidate(
                song = rec.song,
                source = rec.source,
                seedLabel = rec.seedLabel,
                sourceRank = idx,
            )
        }
        val rerankedTail = rank(
            candidates = tailCandidates,
            engine = engine,
            session = session,
            mode = mode,
            targetPlaylistDna = targetPlaylistDna,
            allPlaylistDnas = allPlaylistDnas,
            hookinessOf = hookinessOf,
            genresOf = genresOf,
            analysisOf = analysisOf,
            nowMs = nowMs,
            hourOfDay = hourOfDay,
            limit = tail.size,
            maxPerArtist = ClipDiscoverFeed.DEFAULT_MAX_PER_ARTIST,
            random = Random(nowMs),
        )
        return frozenHead + rerankedTail
    }

    private fun pickReason(
        cand: DiscoveryCandidate,
        targetDna: PlaylistDna?,
        targetFit: Double,
        suggestedPlaylist: PlaylistMatch?,
        sessionPoints: Double,
        hookiness: Float,
        timeSlotPoints: Double,
        slot: TimeSlot,
        mode: DiscoveryMode,
    ): RecommendationReason {
        if (targetDna != null && targetFit >= 0.56) {
            return RecommendationReason.PlaylistFit(
                playlistTitle = targetDna.playlistTitle,
                matchPercent = (targetFit * 100.0).roundToInt().coerceIn(56, 99),
            )
        }
        if (sessionPoints >= 4.5) {
            return RecommendationReason.SessionAdapted
        }
        if (suggestedPlaylist != null && suggestedPlaylist.matchPercent >= 68) {
            return RecommendationReason.PlaylistFit(
                playlistTitle = suggestedPlaylist.playlistTitle,
                matchPercent = suggestedPlaylist.matchPercent,
            )
        }
        if (hookiness >= 0.65f) {
            return RecommendationReason.StrongHook
        }
        when (cand.source) {
            CandidateSource.DEEZER_RELATED -> if (!cand.seedLabel.isNullOrBlank()) {
                return RecommendationReason.CrossPlatformGem(cand.seedLabel)
            }
            CandidateSource.SIMILAR_ARTISTS_2HOP -> if (!cand.seedLabel.isNullOrBlank()) {
                return RecommendationReason.SimilarToArtist(cand.seedLabel)
            }
            CandidateSource.DEEP_CUTS -> if (!cand.seedLabel.isNullOrBlank()) {
                return RecommendationReason.DeepCut(cand.seedLabel)
            }
            CandidateSource.TRENDING -> return RecommendationReason.TrendingMatch
            else -> Unit
        }
        if (timeSlotPoints >= 5.0) {
            return RecommendationReason.TimeOfDayVibe(slot)
        }
        if (mode == DiscoveryMode.EXPLORE) {
            return RecommendationReason.FreshDiscovery
        }
        return if (!cand.seedLabel.isNullOrBlank()) {
            RecommendationReason.SimilarToArtist(cand.seedLabel)
        } else {
            RecommendationReason.FreshDiscovery
        }
    }

    private fun applyDiversity(
        sorted: List<RankedRecommendation>,
        limit: Int,
        maxPerArtist: Int,
    ): List<RankedRecommendation> {
        val artistCounts = HashMap<String, Int>()
        val result = ArrayList<RankedRecommendation>(limit.coerceAtMost(sorted.size))
        val deferred = ArrayList<RankedRecommendation>()

        for (item in sorted) {
            val key = normalizePrimaryArtist(item.song.artist)
            val count = if (key.isEmpty()) 0 else artistCounts[key] ?: 0
            if (key.isNotEmpty() && count >= maxPerArtist) continue

            val prevKey = result.lastOrNull()?.song?.artist?.let(::normalizePrimaryArtist)
            if (key.isNotEmpty() && key == prevKey) {
                deferred.add(item)
                continue
            }

            result.add(item)
            if (key.isNotEmpty()) artistCounts[key] = count + 1
            if (result.size >= limit) return result

            // Try to place any deferred item whose artist no longer matches the new tail.
            val iter = deferred.iterator()
            while (iter.hasNext() && result.size < limit) {
                val d = iter.next()
                val dk = normalizePrimaryArtist(d.song.artist)
                val dc = if (dk.isEmpty()) 0 else artistCounts[dk] ?: 0
                if (dk.isNotEmpty() && dc >= maxPerArtist) {
                    iter.remove()
                    continue
                }
                val tailKey = result.lastOrNull()?.song?.artist?.let(::normalizePrimaryArtist)
                if (dk.isEmpty() || dk != tailKey) {
                    result.add(d)
                    if (dk.isNotEmpty()) artistCounts[dk] = dc + 1
                    iter.remove()
                }
            }
        }

        // Append remaining deferred items if we still have room.
        for (d in deferred) {
            if (result.size >= limit) break
            val dk = normalizePrimaryArtist(d.song.artist)
            val dc = if (dk.isEmpty()) 0 else artistCounts[dk] ?: 0
            if (dk.isNotEmpty() && dc >= maxPerArtist) continue
            result.add(d)
            if (dk.isNotEmpty()) artistCounts[dk] = dc + 1
        }
        return result
    }
}
