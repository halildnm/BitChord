package com.music.bitchord.data.playlist

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.RankedSong
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.data.taste.PlaylistDnaBuilder
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.TasteProfileSnapshot
import com.music.bitchord.data.taste.TimeSlot
import com.music.bitchord.data.taste.TrackTasteRecord
import com.music.bitchord.data.taste.normalizePrimaryArtist
import com.music.bitchord.playback.smart.TrackAnalysis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ln

/** Auto-updating dynamic playlist categories powered by local listening history + TasteBrain (P2). */
enum class SmartPlaylistKind {
    /** Tracks consistently listened all the way through with zero/minimal quick skips. */
    NEVER_SKIPPED,

    /** High-play all-time favorites that haven't been played recently. */
    FORGOTTEN_GEMS,

    /** Late-night listening favorites & calmer acoustic vibe (23:00-05:59). */
    NIGHT_MODE,

    /** Upbeat, higher-tempo morning/daytime momentum tracks. */
    MORNING_ENERGY,
}

data class SmartPlaylistResult(
    val kind: SmartPlaylistKind,
    val songs: List<Song>,
)

/**
 * Pure, testable generator for BitChord's auto-updating Smart Playlists (P2).
 *
 * Blends [ListeningStats] (this month + all time), [TasteBrain] implicit
 * completion/skip/time-slot signals, and cached C++ [TrackAnalysis] features.
 */
object SmartPlaylistEngine {

    private const val MAX_SONGS = 30
    private const val DAY_MS = 86_400_000L

    /** Loads fresh data from on-device stores and builds all 4 dynamic playlists. */
    suspend fun buildAllLive(nowMs: Long = System.currentTimeMillis()): List<SmartPlaylistResult> =
        withContext(Dispatchers.IO) {
            val monthSongs = runCatching { ListeningStats.summary(ReplayPeriod.THIS_MONTH).songs }.getOrDefault(emptyList())
            val allTimeSongs = runCatching { ListeningStats.summary(ReplayPeriod.ALL_TIME).songs }.getOrDefault(emptyList())
            val snapshot = TasteBrain.snapshot()
            buildAll(
                monthSongs = monthSongs,
                allTimeSongs = allTimeSongs,
                tasteSnapshot = snapshot,
                analysisOf = TasteBrain::loadAnalysisBlocking,
                nowMs = nowMs,
            )
        }

    fun buildAll(
        monthSongs: List<RankedSong>,
        allTimeSongs: List<RankedSong>,
        tasteSnapshot: TasteProfileSnapshot,
        analysisOf: (videoId: String) -> TrackAnalysis?,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SmartPlaylistResult> = listOf(
        buildNeverSkipped(monthSongs, allTimeSongs, tasteSnapshot),
        buildForgottenGems(monthSongs, allTimeSongs, tasteSnapshot, nowMs),
        buildTimeMode(
            kind = SmartPlaylistKind.NIGHT_MODE,
            targetSlots = setOf(TimeSlot.NIGHT, TimeSlot.EVENING),
            preferHighEnergy = false,
            monthSongs = monthSongs,
            allTimeSongs = allTimeSongs,
            tasteSnapshot = tasteSnapshot,
            analysisOf = analysisOf,
            nowMs = nowMs,
        ),
        buildTimeMode(
            kind = SmartPlaylistKind.MORNING_ENERGY,
            targetSlots = setOf(TimeSlot.MORNING, TimeSlot.DAY),
            preferHighEnergy = true,
            monthSongs = monthSongs,
            allTimeSongs = allTimeSongs,
            tasteSnapshot = tasteSnapshot,
            analysisOf = analysisOf,
            nowMs = nowMs,
        ),
    )

    private fun isSuppressed(song: Song, snapshot: TasteProfileSnapshot): Boolean {
        if (song.isPodcast || song.videoId.isBlank()) return true
        val artist = normalizePrimaryArtist(song.artist)
        if (artist.isNotEmpty() && artist in snapshot.mutedArtists) return true
        return song.videoId in snapshot.dismissedVideoIds
    }

    private fun recordToSong(rec: TrackTasteRecord): Song = Song(
        videoId = rec.videoId,
        title = rec.title,
        artist = rec.artist,
        thumbnailUrl = rec.thumbnailUrl,
        durationText = rec.duration,
    )

    private fun mergedCandidatePool(
        monthSongs: List<RankedSong>,
        allTimeSongs: List<RankedSong>,
        tasteSnapshot: TasteProfileSnapshot,
    ): LinkedHashMap<String, Song> {
        val pool = LinkedHashMap<String, Song>()
        monthSongs.forEach { if (!isSuppressed(it.song, tasteSnapshot)) pool.putIfAbsent(it.song.videoId, it.song) }
        allTimeSongs.forEach { if (!isSuppressed(it.song, tasteSnapshot)) pool.putIfAbsent(it.song.videoId, it.song) }
        tasteSnapshot.trackRecords.values
            .sortedByDescending { it.lastInteractedMs }
            .forEach { rec ->
                val song = recordToSong(rec)
                if (!isSuppressed(song, tasteSnapshot)) pool.putIfAbsent(song.videoId, song)
            }
        return pool
    }

    internal fun buildNeverSkipped(
        monthSongs: List<RankedSong>,
        allTimeSongs: List<RankedSong>,
        tasteSnapshot: TasteProfileSnapshot,
    ): SmartPlaylistResult {
        val monthById = monthSongs.associateBy { it.song.videoId }
        val allById = allTimeSongs.associateBy { it.song.videoId }
        val pool = mergedCandidatePool(monthSongs, allTimeSongs, tasteSnapshot)

        val scored = pool.values.mapNotNull { song ->
            val rec = tasteSnapshot.trackRecords[song.videoId]
            val monthStat = monthById[song.videoId]
            val allStat = allById[song.videoId]
            val skips = rec?.quickSkips ?: 0
            val completions = (rec?.completions ?: 0) + (monthStat?.plays ?: 0)
            val playsAll = allStat?.plays ?: 0
            val listenedMinutes = ((monthStat?.ms ?: allStat?.ms ?: 0L) / 60_000.0)

            // Skip tracks the listener frequently skips early.
            if (skips > 0 && skips >= completions) return@mapNotNull null
            if (completions == 0 && playsAll == 0 && (rec?.positives ?: 0) == 0) return@mapNotNull null

            val zeroSkipBonus = if (skips == 0) 20.0 else -skips * 12.0
            val score = completions * 9.0 +
                ln(listenedMinutes + 1.0) * 8.0 +
                (rec?.positives ?: 0) * 4.0 +
                playsAll * 2.0 +
                zeroSkipBonus
            song to score
        }.sortedByDescending { it.second }
            .take(MAX_SONGS)
            .map { it.first }

        return SmartPlaylistResult(SmartPlaylistKind.NEVER_SKIPPED, scored)
    }

    internal fun buildForgottenGems(
        monthSongs: List<RankedSong>,
        allTimeSongs: List<RankedSong>,
        tasteSnapshot: TasteProfileSnapshot,
        nowMs: Long,
    ): SmartPlaylistResult {
        val recentIds = monthSongs.map { it.song.videoId }.toHashSet()
        val recentInteracted = tasteSnapshot.trackRecords.values
            .filter { (nowMs - it.lastInteractedMs) < 30L * DAY_MS }
            .map { it.videoId }
            .toHashSet()

        // Primary: strong all-time tracks completely absent from the current month.
        val dormant = allTimeSongs
            .filter { !isSuppressed(it.song, tasteSnapshot) }
            .filter { it.song.videoId !in recentIds && it.song.videoId !in recentInteracted }
            .sortedByDescending { it.plays * 4.0 + (it.ms / 60_000.0) }
            .take(MAX_SONGS)
            .map { it.song }

        if (dormant.size >= 5) {
            return SmartPlaylistResult(SmartPlaylistKind.FORGOTTEN_GEMS, dormant)
        }

        // Graceful fallback for newer installs (< 1 month of stats):
        // pick loved tracks with the oldest interaction timestamps outside top 10 current songs.
        val topCurrent = monthSongs.take(10).map { it.song.videoId }.toHashSet()
        val fallback = (dormant + allTimeSongs
            .filter { !isSuppressed(it.song, tasteSnapshot) && it.song.videoId !in topCurrent }
            .sortedBy { tasteSnapshot.trackRecords[it.song.videoId]?.lastInteractedMs ?: 0L }
            .map { it.song })
            .distinctBy { it.videoId }
            .take(MAX_SONGS)

        return SmartPlaylistResult(SmartPlaylistKind.FORGOTTEN_GEMS, fallback)
    }

    internal fun buildTimeMode(
        kind: SmartPlaylistKind,
        targetSlots: Set<TimeSlot>,
        preferHighEnergy: Boolean,
        monthSongs: List<RankedSong>,
        allTimeSongs: List<RankedSong>,
        tasteSnapshot: TasteProfileSnapshot,
        analysisOf: (videoId: String) -> TrackAnalysis?,
        nowMs: Long,
    ): SmartPlaylistResult {
        val allById = allTimeSongs.associateBy { it.song.videoId }
        val pool = mergedCandidatePool(monthSongs, allTimeSongs, tasteSnapshot)

        val scored = pool.values.map { song ->
            val rec = tasteSnapshot.trackRecords[song.videoId]
            val slotHits = targetSlots.sumOf { slot -> rec?.slotHits?.get(slot) ?: 0 }
            val otherSlotHits = (rec?.slotHits?.values?.sum() ?: 0) - slotHits

            val primaryArtist = normalizePrimaryArtist(song.artist)
            val artistSlotScore = targetSlots.sumOf { slot ->
                tasteSnapshot.slotArtists[slot]?.get(primaryArtist)?.decayedAt(nowMs) ?: 0.0
            }.coerceIn(-10.0, 40.0)

            val acoustic = PlaylistDnaBuilder.extractAcoustic(analysisOf(song.videoId))
            val acousticScore = if (acoustic != null) {
                val bpm = when {
                    acoustic.bpm <= 0.0 -> 110.0
                    acoustic.bpm < 72.0 -> acoustic.bpm * 2.0
                    acoustic.bpm > 175.0 -> acoustic.bpm / 2.0
                    else -> acoustic.bpm
                }
                if (preferHighEnergy) {
                    val bpmBoost = ((bpm - 102.0) / 35.0).coerceIn(-0.6, 1.2) * 14.0
                    val energyBoost = ((acoustic.energy - 0.50) / 0.35).coerceIn(-0.6, 1.2) * 14.0
                    bpmBoost + energyBoost
                } else {
                    val bpmBoost = ((118.0 - bpm) / 35.0).coerceIn(-0.6, 1.2) * 14.0
                    val energyBoost = ((0.62 - acoustic.energy) / 0.35).coerceIn(-0.6, 1.2) * 14.0
                    bpmBoost + energyBoost
                }
            } else {
                0.0
            }

            val basePopularity = ln(((allById[song.videoId]?.plays ?: 0) + (rec?.positives ?: 0) + 1).toDouble()) * 4.0
            val score = slotHits * 14.0 - otherSlotHits * 2.0 + artistSlotScore * 0.9 + acousticScore + basePopularity
            song to score
        }.sortedByDescending { it.second }
            .take(MAX_SONGS)
            .map { it.first }

        return SmartPlaylistResult(kind, scored)
    }
}
