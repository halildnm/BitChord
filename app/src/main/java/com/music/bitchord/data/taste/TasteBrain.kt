package com.music.bitchord.data.taste

import android.content.Context
import android.util.Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.playback.smart.AnalysisStore
import com.music.bitchord.playback.smart.TrackAnalysis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Pure, testable core behind [TasteBrain]: maintains decaying artist/genre
 * affinities, circadian [TimeSlot] preferences, dismissed/muted suppression,
 * per-source Thompson Sampling [BanditArm]s, global acoustic taste, and cached
 * [PlaylistDna] profiles.
 */
class TasteBrainEngine(initial: TasteProfileSnapshot = TasteProfileSnapshot()) {

    private val lock = Any()
    private val artistAffinities = LinkedHashMap<String, DecayedScore>(initial.artistAffinities)
    private val genreAffinities = LinkedHashMap<String, DecayedScore>(initial.genreAffinities)
    private val slotArtists = HashMap<TimeSlot, LinkedHashMap<String, DecayedScore>>().apply {
        TimeSlot.entries.forEach { slot ->
            put(slot, LinkedHashMap(initial.slotArtists[slot].orEmpty()))
        }
    }
    private val slotGenres = HashMap<TimeSlot, LinkedHashMap<String, DecayedScore>>().apply {
        TimeSlot.entries.forEach { slot ->
            put(slot, LinkedHashMap(initial.slotGenres[slot].orEmpty()))
        }
    }
    private val dismissedVideoIds = LinkedHashMap<String, Long>(initial.dismissedVideoIds)
    private val mutedArtists = LinkedHashSet<String>(initial.mutedArtists)
    private val banditArms = HashMap<CandidateSource, BanditArm>().apply {
        CandidateSource.entries.forEach { src ->
            put(src, initial.banditArms[src] ?: BanditArm())
        }
    }
    private var acousticTaste: AcousticProfile? = initial.acousticTaste
    private val playlistDnas = LinkedHashMap<String, PlaylistDna>(initial.playlistDnas)
    private val trackRecords = LinkedHashMap<String, TrackTasteRecord>(initial.trackRecords)

    /** Records an implicit or explicit user interaction on [song]. */
    fun recordSignal(
        song: Song,
        signal: TasteSignal,
        genres: List<String> = emptyList(),
        analysis: TrackAnalysis? = null,
        source: CandidateSource? = null,
        nowMs: Long = System.currentTimeMillis(),
        hourOfDay: Int = LocalDateTime.now().hour,
    ) = synchronized(lock) {
        val primaryArtist = normalizePrimaryArtist(song.artist)
        val slot = TimeSlot.forHour(hourOfDay)
        val delta = signal.weight

        if (primaryArtist.isNotEmpty()) {
            artistAffinities[primaryArtist] =
                (artistAffinities[primaryArtist] ?: DecayedScore(updatedAtMs = nowMs)).applyDelta(delta, nowMs)
            val slotMap = slotArtists.getOrPut(slot) { LinkedHashMap() }
            slotMap[primaryArtist] =
                (slotMap[primaryArtist] ?: DecayedScore(updatedAtMs = nowMs)).applyDelta(delta * 0.85, nowMs)
        }

        val cleanGenres = genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val genreDelta = delta * 0.55
        cleanGenres.forEach { genre ->
            genreAffinities[genre] =
                (genreAffinities[genre] ?: DecayedScore(updatedAtMs = nowMs)).applyDelta(genreDelta, nowMs)
            val slotMap = slotGenres.getOrPut(slot) { LinkedHashMap() }
            slotMap[genre] =
                (slotMap[genre] ?: DecayedScore(updatedAtMs = nowMs)).applyDelta(genreDelta * 0.85, nowMs)
        }

        if (signal == TasteSignal.DISMISS_TRACK) {
            dismissedVideoIds[song.videoId] = nowMs
        }
        if (signal == TasteSignal.MUTE_ARTIST && primaryArtist.isNotEmpty()) {
            mutedArtists.add(primaryArtist)
            dismissedVideoIds[song.videoId] = nowMs
        }

        if (source != null && (signal.banditSuccess > 0.0 || signal.banditFailure > 0.0)) {
            val current = banditArms[source] ?: BanditArm()
            banditArms[source] = current.observe(signal.banditSuccess, signal.banditFailure)
        }

        if (delta > 0.0) {
            PlaylistDnaBuilder.extractAcoustic(analysis)?.let { sample ->
                acousticTaste = updateAcousticEma(acousticTaste, sample, alpha = if (delta >= 7.0) 0.18 else 0.08)
            }
        }

        if (song.videoId.isNotBlank() && !song.isPodcast) {
            val prev = trackRecords[song.videoId]
            val nextSlots = (prev?.slotHits ?: emptyMap()).toMutableMap()
            if (delta > 0.0) {
                nextSlots[slot] = (nextSlots[slot] ?: 0) + 1
            }
            val isCompletion = signal == TasteSignal.MAIN_COMPLETED ||
                signal == TasteSignal.ADD_TO_PLAYLIST ||
                signal == TasteSignal.PLAY_FULL_FROM_PREVIEW
            val isQuickSkip = signal == TasteSignal.MAIN_QUICK_SKIP ||
                signal == TasteSignal.PREVIEW_QUICK_SKIP
            trackRecords[song.videoId] = TrackTasteRecord(
                videoId = song.videoId,
                title = song.title.ifBlank { prev?.title.orEmpty() },
                artist = song.artist.ifBlank { prev?.artist.orEmpty() },
                thumbnailUrl = song.thumbnailUrl ?: prev?.thumbnailUrl,
                duration = song.durationText ?: prev?.duration,
                completions = (prev?.completions ?: 0) + if (isCompletion) 1 else 0,
                quickSkips = (prev?.quickSkips ?: 0) + if (isQuickSkip) 1 else 0,
                positives = (prev?.positives ?: 0) + if (delta > 0.0) 1 else 0,
                slotHits = nextSlots,
                lastInteractedMs = nowMs,
            )
        }

        pruneLocked(nowMs)
    }

    /** True if the track was explicitly dismissed (within TTL) or its artist is muted. */
    fun isSuppressed(song: Song, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val primary = normalizePrimaryArtist(song.artist)
        if (primary.isNotEmpty() && primary in mutedArtists) return true
        val dismissedAt = dismissedVideoIds[song.videoId] ?: return false
        (nowMs - dismissedAt) < DISMISS_TTL_MS
    }

    fun artistScore(
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
        slot: TimeSlot? = null,
    ): Double = synchronized(lock) {
        val key = normalizePrimaryArtist(artistName)
        if (key.isEmpty()) return 0.0
        val global = artistAffinities[key]?.decayedAt(nowMs) ?: 0.0
        val contextual = slot?.let { slotArtists[it]?.get(key)?.decayedAt(nowMs) } ?: 0.0
        global + contextual * 0.45
    }

    fun genreScore(
        genres: List<String>,
        nowMs: Long = System.currentTimeMillis(),
        slot: TimeSlot? = null,
    ): Double = synchronized(lock) {
        if (genres.isEmpty()) return 0.0
        val scores = genres.mapNotNull { raw ->
            val key = raw.trim().lowercase()
            if (key.isEmpty()) return@mapNotNull null
            val global = genreAffinities[key]?.decayedAt(nowMs) ?: 0.0
            val contextual = slot?.let { slotGenres[it]?.get(key)?.decayedAt(nowMs) } ?: 0.0
            val sum = global + contextual * 0.5
            if (sum == 0.0) null else sum
        }
        if (scores.isEmpty()) 0.0 else scores.average()
    }

    /** Contextual bonus specifically measuring how strongly [song] fits the current [slot]. */
    fun timeSlotAffinity(
        artistName: String,
        genres: List<String>,
        slot: TimeSlot,
        nowMs: Long = System.currentTimeMillis(),
    ): Double = synchronized(lock) {
        val aKey = normalizePrimaryArtist(artistName)
        val aVal = slotArtists[slot]?.get(aKey)?.decayedAt(nowMs) ?: 0.0
        val gVals = genres.mapNotNull { slotGenres[slot]?.get(it.trim().lowercase())?.decayedAt(nowMs) }
        val gVal = if (gVals.isEmpty()) 0.0 else gVals.average()
        aVal + gVal * 0.6
    }

    /** Top positively-rated primary artist names for seeding 2-hop / Deezer discovery. */
    fun topLikedArtists(limit: Int = 6, nowMs: Long = System.currentTimeMillis()): List<String> = synchronized(lock) {
        artistAffinities.entries
            .asSequence()
            .filter { it.key !in mutedArtists }
            .map { it.key to it.value.decayedAt(nowMs) }
            .filter { it.second > 2.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** Returns Thompson-sampled source multipliers modulated by [DiscoveryMode] (A7). */
    fun sampleSourceBonuses(
        mode: DiscoveryMode,
        random: Random = Random.Default,
    ): Map<CandidateSource, Double> = synchronized(lock) {
        CandidateSource.entries.associateWith { source ->
            val arm = banditArms[source] ?: BanditArm()
            val thompson = arm.sample(random) // 0..1
            val modeBias = when (mode) {
                DiscoveryMode.PRECISE -> when (source) {
                    CandidateSource.PLAYLIST_RADIO, CandidateSource.YTM_MIX, CandidateSource.YTM_RADIO -> 1.25
                    CandidateSource.SIMILAR_ARTISTS_2HOP, CandidateSource.DEEZER_RELATED -> 0.90
                    CandidateSource.DEEP_CUTS -> 0.80
                    CandidateSource.TRENDING, CandidateSource.MOOD_STATION -> 0.95
                }
                DiscoveryMode.BALANCED -> 1.0
                DiscoveryMode.EXPLORE -> when (source) {
                    CandidateSource.SIMILAR_ARTISTS_2HOP, CandidateSource.DEEZER_RELATED, CandidateSource.DEEP_CUTS -> 1.45
                    CandidateSource.TRENDING, CandidateSource.MOOD_STATION -> 1.10
                    CandidateSource.YTM_MIX, CandidateSource.YTM_RADIO, CandidateSource.PLAYLIST_RADIO -> 0.78
                }
            }
            (0.65 + thompson * 0.75) * modeBias
        }
    }

    fun acousticTaste(): AcousticProfile? = synchronized(lock) { acousticTaste }

    fun putPlaylistDna(dna: PlaylistDna) = synchronized(lock) {
        playlistDnas[dna.playlistId] = dna
        if (playlistDnas.size > MAX_PLAYLIST_DNAS) {
            val oldest = playlistDnas.entries.minByOrNull { it.value.updatedAtMs }?.key
            if (oldest != null) playlistDnas.remove(oldest)
        }
    }

    fun playlistDna(playlistId: String): PlaylistDna? = synchronized(lock) { playlistDnas[playlistId] }

    fun allPlaylistDnas(): List<PlaylistDna> = synchronized(lock) { playlistDnas.values.toList() }

    fun banditArm(source: CandidateSource): BanditArm = synchronized(lock) {
        banditArms[source] ?: BanditArm()
    }

    fun mutedArtists(): Set<String> = synchronized(lock) { mutedArtists.toSet() }

    fun unmuteArtist(artistName: String) = synchronized(lock) {
        mutedArtists.remove(normalizePrimaryArtist(artistName))
    }

    fun clearAll() = synchronized(lock) {
        restore(TasteProfileSnapshot())
    }

    fun snapshot(): TasteProfileSnapshot = synchronized(lock) {
        TasteProfileSnapshot(
            version = TasteProfileSnapshot.SCHEMA_VERSION,
            artistAffinities = artistAffinities.toMap(),
            genreAffinities = genreAffinities.toMap(),
            slotArtists = slotArtists.mapValues { it.value.toMap() },
            slotGenres = slotGenres.mapValues { it.value.toMap() },
            dismissedVideoIds = dismissedVideoIds.toMap(),
            mutedArtists = mutedArtists.toSet(),
            banditArms = banditArms.toMap(),
            acousticTaste = acousticTaste,
            playlistDnas = playlistDnas.toMap(),
            trackRecords = trackRecords.toMap(),
        )
    }

    fun restore(snap: TasteProfileSnapshot) = synchronized(lock) {
        artistAffinities.clear(); artistAffinities.putAll(snap.artistAffinities)
        genreAffinities.clear(); genreAffinities.putAll(snap.genreAffinities)
        TimeSlot.entries.forEach { slot ->
            slotArtists[slot] = LinkedHashMap(snap.slotArtists[slot].orEmpty())
            slotGenres[slot] = LinkedHashMap(snap.slotGenres[slot].orEmpty())
        }
        dismissedVideoIds.clear(); dismissedVideoIds.putAll(snap.dismissedVideoIds)
        mutedArtists.clear(); mutedArtists.addAll(snap.mutedArtists)
        CandidateSource.entries.forEach { src ->
            banditArms[src] = snap.banditArms[src] ?: BanditArm()
        }
        acousticTaste = snap.acousticTaste
        playlistDnas.clear(); playlistDnas.putAll(snap.playlistDnas)
        trackRecords.clear(); trackRecords.putAll(snap.trackRecords)
    }

    private fun updateAcousticEma(
        previous: AcousticProfile?,
        sample: PlaylistDnaBuilder.AcousticSample,
        alpha: Double,
    ): AcousticProfile {
        if (previous == null) {
            return AcousticProfile(
                bpmMean = sample.bpm,
                bpmStd = 18.0,
                energyMean = sample.energy,
                lowEnergyMean = sample.lowEnergy,
                vocalMean = sample.vocal,
                dominantKeys = listOfNotNull(sample.key.takeIf { it.isNotBlank() }),
                sampleCount = 1,
            )
        }
        val nextBpm = previous.bpmMean * (1.0 - alpha) + sample.bpm * alpha
        val nextKeys = if (sample.key.isNotBlank()) {
            (listOf(sample.key) + previous.dominantKeys).distinct().take(3)
        } else {
            previous.dominantKeys
        }
        return AcousticProfile(
            bpmMean = nextBpm,
            bpmStd = previous.bpmStd,
            energyMean = previous.energyMean * (1.0 - alpha) + sample.energy * alpha,
            lowEnergyMean = previous.lowEnergyMean * (1.0 - alpha) + sample.lowEnergy * alpha,
            vocalMean = previous.vocalMean * (1.0 - alpha) + sample.vocal * alpha,
            dominantKeys = nextKeys,
            sampleCount = previous.sampleCount + 1,
        )
    }

    private fun pruneLocked(nowMs: Long) {
        if (artistAffinities.size > MAX_ARTISTS) {
            val keep = artistAffinities.entries
                .sortedByDescending { kotlin.math.abs(it.value.decayedAt(nowMs)) }
                .take(MAX_ARTISTS)
                .map { it.key }
                .toSet()
            artistAffinities.keys.retainAll(keep)
        }
        if (genreAffinities.size > MAX_GENRES) {
            val keep = genreAffinities.entries
                .sortedByDescending { kotlin.math.abs(it.value.decayedAt(nowMs)) }
                .take(MAX_GENRES)
                .map { it.key }
                .toSet()
            genreAffinities.keys.retainAll(keep)
        }
        if (dismissedVideoIds.size > MAX_DISMISSED) {
            val keep = dismissedVideoIds.entries
                .sortedByDescending { it.value }
                .take(MAX_DISMISSED)
                .map { it.key }
                .toSet()
            dismissedVideoIds.keys.retainAll(keep)
        }
        if (trackRecords.size > MAX_TRACK_RECORDS) {
            val keep = trackRecords.entries
                .sortedByDescending { it.value.lastInteractedMs }
                .take(MAX_TRACK_RECORDS)
                .map { it.key }
                .toSet()
            trackRecords.keys.retainAll(keep)
        }
    }

    companion object {
        private const val DISMISS_TTL_MS = 90L * 24 * 3600 * 1000
        private const val MAX_ARTISTS = 400
        private const val MAX_GENRES = 80
        private const val MAX_DISMISSED = 500
        private const val MAX_PLAYLIST_DNAS = 40
        private const val MAX_TRACK_RECORDS = 300
    }
}

/**
 * App-wide singleton owning the persisted on-device [TasteBrainEngine],
 * connecting to BitChord's [AnalysisStore] and [ArtistFacts].
 */
object TasteBrain {
    private const val TAG = "BitChordTasteBrain"
    private const val FILE_NAME = "taste_brain.json"
    private const val SAVE_DEBOUNCE_MS = 1_500L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var file: File? = null
    private var analysisStore: AnalysisStore? = null
    private val analysisCache = ConcurrentHashMap<String, TrackAnalysis>()
    private val analysisMisses = ConcurrentHashMap.newKeySet<String>()
    private var saveJob: Job? = null

    val engine = TasteBrainEngine()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (file != null) return
        file = File(appCtx.filesDir, FILE_NAME)
        analysisStore = AnalysisStore { appCtx.filesDir }
        scope.launch {
            val target = file ?: return@launch
            if (!target.exists()) return@launch
            runCatching { json.decodeFromString(TasteProfileSnapshot.serializer(), target.readText()) }
                .onSuccess { snap ->
                    engine.restore(snap)
                    _revision.value++
                }
                .onFailure { Log.w(TAG, "Discarding unreadable taste profile", it) }
        }
    }

    /** Records an implicit/explicit listening or discovery signal and schedules persistence. */
    fun record(
        song: Song,
        signal: TasteSignal,
        source: CandidateSource? = null,
    ) {
        if (song.isPodcast) return
        val primary = normalizePrimaryArtist(song.artist)
        if (primary.isNotEmpty()) {
            runCatching { ArtistFacts.noticed(song.artist.split(",", " & ", " feat", " ft.").first().trim()) }
        }
        val genres = runCatching { ArtistFacts.genresFor(song.artist) }.getOrDefault(emptyList())
        val analysis = cachedAnalysis(song.videoId)
        engine.recordSignal(
            song = song,
            signal = signal,
            genres = genres,
            analysis = analysis,
            source = source,
        )
        _revision.value++
        scheduleSave()
    }

    /** Computes and caches a [PlaylistDna] fingerprint from [songs] on IO. */
    suspend fun buildAndCachePlaylistDna(
        playlistId: String,
        playlistTitle: String,
        songs: List<Song>,
    ): PlaylistDna = withContext(Dispatchers.IO) {
        songs.take(40).forEach { song ->
            val lead = song.artist.split(",", " & ", " feat", " ft.").first().trim()
            if (lead.isNotEmpty()) ArtistFacts.noticed(lead)
        }
        val dna = PlaylistDnaBuilder.build(
            playlistId = playlistId,
            playlistTitle = playlistTitle,
            songs = songs,
            genresOf = { artist -> ArtistFacts.genresFor(artist) },
            analysisOf = { id -> loadAnalysisBlocking(id) },
        )
        engine.putPlaylistDna(dna)
        _revision.value++
        scheduleSave()
        dna
    }

    fun snapshot(): TasteProfileSnapshot = engine.snapshot()

    fun isSuppressed(song: Song): Boolean = engine.isSuppressed(song)

    fun analysisFor(videoId: String): TrackAnalysis? = cachedAnalysis(videoId)

    fun cachedAnalysis(videoId: String): TrackAnalysis? {
        analysisCache[videoId]?.let { return it }
        if (videoId in analysisMisses) return null
        return null
    }

    /** Reads cached C++ DSP analysis off disk once per videoId (call from IO). */
    fun loadAnalysisBlocking(videoId: String): TrackAnalysis? {
        analysisCache[videoId]?.let { return it }
        if (videoId in analysisMisses) return null
        val loaded = analysisStore?.load(videoId)
        if (loaded != null) {
            analysisCache[videoId] = loaded
        } else {
            analysisMisses.add(videoId)
        }
        return loaded
    }

    fun unmuteArtist(artistName: String) {
        engine.unmuteArtist(artistName)
        _revision.value++
        scheduleSave()
    }

    fun resetProfile() {
        engine.clearAll()
        _revision.value++
        scheduleSave()
    }

    private fun scheduleSave() {
        val target = file ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            runCatching {
                val tmp = File(target.parentFile, "${target.name}.tmp")
                tmp.writeText(json.encodeToString(TasteProfileSnapshot.serializer(), engine.snapshot()))
                if (!tmp.renameTo(target)) {
                    target.writeText(tmp.readText())
                    tmp.delete()
                }
            }.onFailure { Log.w(TAG, "Failed to persist taste profile", it) }
        }
    }
}
