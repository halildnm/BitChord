package com.music.bitchord.ui.clipdiscover

import android.content.Context
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.data.taste.CandidateSource
import com.music.bitchord.data.taste.DiscoveryMode
import com.music.bitchord.data.taste.PlaylistDna
import com.music.bitchord.data.taste.PlaylistMatch
import com.music.bitchord.data.taste.RankedRecommendation
import com.music.bitchord.data.taste.RecommendationReason
import com.music.bitchord.data.taste.SessionTasteState
import com.music.bitchord.data.taste.TasteBrain
import com.music.bitchord.data.taste.TasteRanker
import com.music.bitchord.data.taste.TasteSignal
import com.music.bitchord.data.taste.normalizePrimaryArtist
import com.music.bitchord.ui.replay.year.BestPart
import com.music.bitchord.ui.replay.year.BestParts
import com.music.bitchord.ui.replay.year.HighlightInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/** Lightweight persistent preferences for Clip Discover (target playlist, auto-advance, discovery mode). */
internal class ClipDiscoverPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var lastTargetPlaylistId: String?
        get() = prefs.getString(KEY_TARGET_PLAYLIST_ID, null)
        set(value) {
            prefs.edit().putString(KEY_TARGET_PLAYLIST_ID, value).apply()
        }

    var autoAdvance: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ADVANCE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_ADVANCE, value).apply()
        }

    var discoveryMode: DiscoveryMode
        get() = prefs.getString(KEY_DISCOVERY_MODE, null)
            ?.let { runCatching { DiscoveryMode.valueOf(it) }.getOrNull() }
            ?: DiscoveryMode.BALANCED
        set(value) {
            prefs.edit().putString(KEY_DISCOVERY_MODE, value.name).apply()
        }

    var clipDurationMs: Long
        get() = prefs.getLong(KEY_CLIP_DURATION_MS, ClipWindowMath.DEFAULT_CLIP_DURATION_MS)
            .takeIf { it in CLIP_DURATION_OPTIONS } ?: ClipWindowMath.DEFAULT_CLIP_DURATION_MS
        set(value) {
            prefs.edit().putLong(KEY_CLIP_DURATION_MS, value).apply()
        }

    private companion object {
        const val PREFS_NAME = "clip_discover_prefs"
        const val KEY_TARGET_PLAYLIST_ID = "last_target_playlist_id"
        const val KEY_AUTO_ADVANCE = "auto_advance"
        const val KEY_DISCOVERY_MODE = "discovery_mode"
        const val KEY_CLIP_DURATION_MS = "clip_duration_ms"
    }
}

internal val CLIP_DURATION_OPTIONS = listOf(15_000L, 20_000L, 30_000L)

/** UI state owned by [ClipDiscoverController]. */
data class ClipDiscoverUiState(
    val selectedTab: ClipDiscoverTab = ClipDiscoverTab.FOR_YOU,
    val selectedMood: TopPickMood = TopPickMood.ENERGY,
    val discoveryMode: DiscoveryMode = DiscoveryMode.BALANCED,
    val searchQuery: String = "",
    val feedState: UiState<List<RankedRecommendation>> = UiState.Loading,
    val searchState: UiState<List<RankedRecommendation>>? = null,
    val refreshing: Boolean = false,
    val autoAdvance: Boolean = false,
    val clipDurationMs: Long = ClipWindowMath.DEFAULT_CLIP_DURATION_MS,
    val targetPlaylist: UserPlaylist? = null,
    val inTargetPlaylistIds: Set<String> = emptySet(),
    val addingVideoIds: Set<String> = emptySet(),
    val hasPlaylistSeeds: Boolean = false,
) {
    val isSearching: Boolean get() = searchQuery.isNotBlank()

    val displayedItems: List<RankedRecommendation>
        get() = when {
            isSearching -> (searchState as? UiState.Success)?.data.orEmpty()
            else -> (feedState as? UiState.Success)?.data.orEmpty()
        }

    val displayedSongs: List<Song>
        get() = displayedItems.map { it.song }
}

/**
 * Coordinates TasteBrain-ranked feeds, inline search, highlight prefetching,
 * live session reranking (A5), playlist DNA fingerprinting (A2), preview
 * playback dwell/skip learning (A1), and 1-tap playlist additions.
 */
class ClipDiscoverController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val homeShelvesProvider: () -> List<HomeShelf>,
    private val initialPlaylistId: String?,
    private val initialPlaylistTitle: String?,
    initialSeedSongs: List<Song>,
    private val onPauseMainPlayer: () -> Unit,
    private val onAddSongToPlaylist: (
        playlist: UserPlaylist,
        song: Song,
        onResult: (added: Int, alreadyThere: Int, failed: Int) -> Unit,
    ) -> Unit,
    private val onNotice: (String) -> Unit,
    private val addedMessage: (playlistTitle: String) -> String,
    private val alreadyThereMessage: () -> String,
    private val failedMessage: () -> String,
    private val dismissedMessage: () -> String,
    private val mutedArtistMessage: (artist: String) -> String,
) {
    private val prefs = ClipDiscoverPrefs(context)
    private val prefetcher = HighlightPrefetcher(context, scope)
    val highlights: StateFlow<Map<String, HighlightInfo>> = prefetcher.highlights

    private val lyricsCache = ClipLyricsCache(scope)
    val lyrics: StateFlow<Map<String, List<LyricLine>>> = lyricsCache.lyrics

    private val session = SessionTasteState()
    private val seenVideoIds = LinkedHashSet<String>()
    private val tabCache = HashMap<String, List<RankedRecommendation>>()
    private val addedThisSession = HashSet<String>()
    private var availablePlaylists: List<UserPlaylist> = emptyList()
    private var targetPlaylistSongs: List<Song> = initialSeedSongs
    private var targetPlaylistDna: PlaylistDna? = initialPlaylistId?.let { TasteBrain.engine.playlistDna(it) }
    private var passiveDnaWarmed = false

    private var feedJob: Job? = null
    private var searchJob: Job? = null
    private var playlistSongsJob: Job? = null
    private var playResolveJob: Job? = null
    private var primeNextJob: Job? = null

    private val initialTarget = initialPlaylistId?.let { id ->
        UserPlaylist(
            playlistId = id,
            title = initialPlaylistTitle.orEmpty(),
            subtitle = "",
            thumbnailUrl = initialSeedSongs.firstOrNull()?.thumbnailUrl,
        )
    }

    private val _uiState = MutableStateFlow(
        ClipDiscoverUiState(
            selectedTab = if (initialPlaylistId != null && initialSeedSongs.isNotEmpty()) {
                ClipDiscoverTab.FOR_PLAYLIST
            } else {
                ClipDiscoverTab.FOR_YOU
            },
            discoveryMode = prefs.discoveryMode,
            autoAdvance = prefs.autoAdvance,
            clipDurationMs = prefs.clipDurationMs,
            targetPlaylist = initialTarget,
            inTargetPlaylistIds = initialSeedSongs.mapTo(HashSet()) { it.videoId },
            hasPlaylistSeeds = initialSeedSongs.isNotEmpty(),
        ),
    )
    val uiState: StateFlow<ClipDiscoverUiState> = _uiState.asStateFlow()

    val player = ClipPreviewPlayer(
        context = context,
        scope = scope,
        onWillStartAudio = onPauseMainPlayer,
        onClipFinished = { finishedVideoId -> handleClipFinished(finishedVideoId) },
        onPreviewDwellSettled = { videoId, dwellMs -> handlePreviewDwellSettled(videoId, dwellMs) },
        onLongDwellReached = { videoId -> handleLongDwellReached(videoId) },
    )

    val playback: StateFlow<PreviewPlaybackState> = player.state

    init {
        // Reflect prefetched hookiness live into visible feed items.
        scope.launch {
            highlights.collect { map -> applyResolvedHookiness(map) }
        }
        if (initialPlaylistId != null) {
            if (initialSeedSongs.isNotEmpty()) {
                scope.launch {
                    targetPlaylistDna = TasteBrain.buildAndCachePlaylistDna(
                        playlistId = initialPlaylistId,
                        playlistTitle = initialPlaylistTitle.orEmpty(),
                        songs = initialSeedSongs,
                    )
                }
            } else {
                loadTargetPlaylistSongs(initialPlaylistId, initialPlaylistTitle.orEmpty())
            }
        }
        loadActiveTab(forceRefresh = false)
    }

    /** Reconciles the target playlist and warms top playlist DNAs for cross-playlist matching (A2). */
    fun syncPlaylists(playlists: List<UserPlaylist>) {
        availablePlaylists = playlists
        if (playlists.isEmpty()) return

        if (!passiveDnaWarmed) {
            passiveDnaWarmed = true
            warmTopPlaylistDnas(playlists)
        }

        val current = _uiState.value.targetPlaylist
        if (current != null) {
            val matched = playlists.firstOrNull { it.playlistId == current.playlistId }
            if (matched != null && matched != current) {
                _uiState.update { it.copy(targetPlaylist = matched) }
            }
            return
        }
        val preferredId = initialPlaylistId ?: prefs.lastTargetPlaylistId
        val restored = preferredId?.let { id -> playlists.firstOrNull { it.playlistId == id } }
        if (restored != null) {
            selectTargetPlaylist(restored, persist = false)
        }
    }

    private fun warmTopPlaylistDnas(playlists: List<UserPlaylist>) {
        scope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            playlists.take(4).forEach { playlist ->
                val existing = TasteBrain.engine.playlistDna(playlist.playlistId)
                val fresh = existing != null && (now - existing.updatedAtMs) < DNA_REFRESH_MS
                if (fresh) return@forEach
                val songs = YtMusicRepository.allSongs(playlist.browseId).getOrNull().orEmpty()
                if (songs.size >= 2) {
                    TasteBrain.buildAndCachePlaylistDna(playlist.playlistId, playlist.title, songs)
                }
            }
        }
    }

    fun selectTargetPlaylist(playlist: UserPlaylist?, persist: Boolean = true) {
        if (persist) prefs.lastTargetPlaylistId = playlist?.playlistId
        if (playlist == null) {
            targetPlaylistSongs = emptyList()
            targetPlaylistDna = null
            _uiState.update {
                it.copy(
                    targetPlaylist = null,
                    inTargetPlaylistIds = emptySet(),
                    hasPlaylistSeeds = false,
                    selectedTab = if (it.selectedTab == ClipDiscoverTab.FOR_PLAYLIST) ClipDiscoverTab.FOR_YOU else it.selectedTab,
                )
            }
            return
        }
        _uiState.update { it.copy(targetPlaylist = playlist) }
        tabCache.remove(cacheKey(ClipDiscoverTab.FOR_PLAYLIST, _uiState.value.selectedMood, _uiState.value.discoveryMode))
        loadTargetPlaylistSongs(playlist.playlistId, playlist.title)
    }

    private fun loadTargetPlaylistSongs(playlistId: String, playlistTitle: String) {
        playlistSongsJob?.cancel()
        playlistSongsJob = scope.launch {
            val songs = YtMusicRepository.allSongs("VL$playlistId").getOrNull().orEmpty()
            targetPlaylistSongs = songs
            if (songs.isNotEmpty()) {
                targetPlaylistDna = TasteBrain.buildAndCachePlaylistDna(playlistId, playlistTitle, songs)
            }
            _uiState.update {
                it.copy(
                    inTargetPlaylistIds = it.inTargetPlaylistIds + songs.mapTo(HashSet()) { s -> s.videoId },
                    hasPlaylistSeeds = songs.isNotEmpty(),
                )
            }
            if (_uiState.value.selectedTab == ClipDiscoverTab.FOR_PLAYLIST && songs.isNotEmpty()) {
                loadActiveTab(forceRefresh = true)
            } else if (targetPlaylistDna != null) {
                rerankCurrentFeed(anchorVideoId = playback.value.activeVideoId)
            }
        }
    }

    fun selectTab(tab: ClipDiscoverTab) {
        if (_uiState.value.selectedTab == tab) return
        _uiState.update { it.copy(selectedTab = tab) }
        loadActiveTab(forceRefresh = false)
    }

    fun selectMood(mood: TopPickMood) {
        val changed = _uiState.value.selectedMood != mood || _uiState.value.selectedTab != ClipDiscoverTab.MOOD
        _uiState.update { it.copy(selectedTab = ClipDiscoverTab.MOOD, selectedMood = mood) }
        if (changed) loadActiveTab(forceRefresh = false)
    }

    fun selectDiscoveryMode(mode: DiscoveryMode) {
        if (_uiState.value.discoveryMode == mode) return
        prefs.discoveryMode = mode
        _uiState.update { it.copy(discoveryMode = mode) }
        // Immediately re-rank current tab under the new mode and allow fresh discovery on next refresh.
        val current = (_uiState.value.feedState as? UiState.Success)?.data
        if (!current.isNullOrEmpty() && !_uiState.value.isSearching) {
            rerankCurrentFeed(anchorVideoId = playback.value.activeVideoId)
        } else {
            loadActiveTab(forceRefresh = true)
        }
    }

    fun toggleAutoAdvance() {
        val next = !_uiState.value.autoAdvance
        prefs.autoAdvance = next
        _uiState.update { it.copy(autoAdvance = next) }
    }

    /** Cycles clip preview window between 15s -> 20s -> 30s (U3). */
    fun cycleClipDuration() {
        val current = _uiState.value.clipDurationMs
        val idx = CLIP_DURATION_OPTIONS.indexOf(current)
        val next = CLIP_DURATION_OPTIONS[(idx + 1) % CLIP_DURATION_OPTIONS.size]
        prefs.clipDurationMs = next
        _uiState.update { it.copy(clipDurationMs = next) }
    }

    /** Called when Fullscreen Reels settles onto [song] at [index] (U1 + U3). */
    fun onReelsPageSettled(index: Int, song: Song) {
        if (playback.value.activeVideoId != song.videoId) {
            startHighlightPreview(song)
        } else {
            primeUpcomingAfter(song.videoId)
        }
        val upcoming = _uiState.value.displayedSongs.drop(index + 1).take(4)
        if (upcoming.isNotEmpty()) prefetcher.prefetch(upcoming)
    }

    fun refresh() {
        if (_uiState.value.isSearching) {
            runSearch(_uiState.value.searchQuery, immediate = true)
        } else {
            loadActiveTab(forceRefresh = true)
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        if (query.isBlank()) {
            searchJob?.cancel()
            _uiState.update { it.copy(searchState = null) }
            return
        }
        runSearch(query, immediate = false)
    }

    fun submitSearch() {
        val q = _uiState.value.searchQuery.trim()
        if (q.isNotEmpty()) runSearch(q, immediate = true)
    }

    private fun runSearch(rawQuery: String, immediate: Boolean) {
        val q = rawQuery.trim()
        searchJob?.cancel()
        searchJob = scope.launch {
            if (!immediate) delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(searchState = UiState.Loading) }
            val result = YtMusicRepository.search(q, SearchFilter.SONGS)
            result.fold(
                onSuccess = { rows ->
                    val songs = rows.mapNotNull { row ->
                        when (row) {
                            is SearchResult.TopTrack -> row.song
                            is SearchResult.Track -> row.song
                            is SearchResult.Browse -> null
                        }
                    }.filterNot { it.isVideo || it.isPodcast }.distinctBy { it.videoId }
                    val items = songs.map { song ->
                        val hook = BestParts.knownHighlight(song.videoId)?.hookiness ?: 0f
                        RankedRecommendation(
                            song = song,
                            score = 50.0,
                            source = CandidateSource.YTM_RADIO,
                            reason = if (hook >= 0.65f) RecommendationReason.StrongHook else RecommendationReason.FreshDiscovery,
                            hookiness = hook,
                        )
                    }
                    _uiState.update { it.copy(searchState = UiState.Success(items)) }
                    prefetcher.prefetch(songs.take(INITIAL_PREFETCH_COUNT))
                },
                onFailure = { err ->
                    _uiState.update { it.copy(searchState = UiState.Error(err.message ?: "Search failed")) }
                },
            )
        }
    }

    fun loadActiveTab(forceRefresh: Boolean) {
        val snapshot = _uiState.value
        val key = cacheKey(snapshot.selectedTab, snapshot.selectedMood, snapshot.discoveryMode)
        if (!forceRefresh) {
            tabCache[key]?.let { cached ->
                val clean = cached.filterNot { TasteBrain.engine.isSuppressed(it.song) }
                _uiState.update { it.copy(feedState = UiState.Success(clean), refreshing = false) }
                prefetcher.prefetch(clean.take(INITIAL_PREFETCH_COUNT).map { it.song })
                return
            }
        }

        feedJob?.cancel()
        val hasExisting = snapshot.feedState is UiState.Success
        _uiState.update {
            if (forceRefresh && hasExisting) it.copy(refreshing = true)
            else it.copy(feedState = UiState.Loading, refreshing = false)
        }

        feedJob = scope.launch {
            val exclude = _uiState.value.inTargetPlaylistIds
            val mode = snapshot.discoveryMode
            val result = when (snapshot.selectedTab) {
                ClipDiscoverTab.FOR_YOU -> {
                    val localTop = withContext(Dispatchers.IO) {
                        runCatching {
                            ListeningStats.summary(ReplayPeriod.THIS_MONTH).songs.map { it.song }
                        }.getOrDefault(emptyList())
                    }
                    ClipDiscoverFeed.loadRankedForYou(
                        homeShelves = homeShelvesProvider(),
                        localSongs = localTop,
                        mode = mode,
                        session = session,
                        targetPlaylistDna = targetPlaylistDna,
                        excludeVideoIds = exclude,
                        seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                    )
                }
                ClipDiscoverTab.TRENDING -> ClipDiscoverFeed.loadRankedTrending(
                    mode = mode,
                    session = session,
                    targetPlaylistDna = targetPlaylistDna,
                    excludeVideoIds = exclude,
                    seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                )
                ClipDiscoverTab.MOOD -> ClipDiscoverFeed.loadRankedMood(
                    mood = snapshot.selectedMood,
                    mode = mode,
                    session = session,
                    targetPlaylistDna = targetPlaylistDna,
                    excludeVideoIds = exclude,
                    seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                )
                ClipDiscoverTab.FOR_PLAYLIST -> {
                    if (targetPlaylistSongs.isEmpty()) {
                        Result.success(emptyList())
                    } else {
                        ClipDiscoverFeed.loadRankedForPlaylist(
                            playlistSongs = targetPlaylistSongs,
                            targetPlaylistDna = targetPlaylistDna,
                            mode = mode,
                            session = session,
                            seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                        )
                    }
                }
            }

            result.fold(
                onSuccess = { items ->
                    items.forEach { seenVideoIds.add(it.song.videoId) }
                    if (seenVideoIds.size > MAX_SEEN_MEMORY) {
                        val dropCount = seenVideoIds.size - MAX_SEEN_MEMORY
                        val iter = seenVideoIds.iterator()
                        repeat(dropCount) { if (iter.hasNext()) { iter.next(); iter.remove() } }
                    }
                    tabCache[key] = items
                    _uiState.update { it.copy(feedState = UiState.Success(items), refreshing = false) }
                    prefetcher.prefetch(items.take(INITIAL_PREFETCH_COUNT).map { it.song })
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            feedState = if (hasExisting) it.feedState else UiState.Error(err.message ?: "Error"),
                            refreshing = false,
                        )
                    }
                },
            )
        }
    }

    /** Called by the LazyColumn viewport tracker so upcoming rows already have heatmaps ready. */
    fun onVisibleRowsChanged(songs: List<Song>) {
        if (songs.isNotEmpty()) prefetcher.prefetch(songs)
    }

    /** Taps a track row: toggles pause if already active, otherwise plays its best-part highlight. */
    fun onTrackTap(song: Song) {
        val currentPlayback = playback.value
        if (currentPlayback.activeVideoId == song.videoId && currentPlayback.error == null) {
            player.togglePause()
            return
        }
        startHighlightPreview(song)
    }

    private fun startHighlightPreview(song: Song) {
        playResolveJob?.cancel()
        val clipLen = _uiState.value.clipDurationMs
        val cached = prefetcher.known(song.videoId)
        if (cached != null) {
            val duration = cached.durationMs.takeIf { it > 0L } ?: song.durationMillis()
            player.playClip(song, cached.start.startMs, duration, clipLen)
            lyricsCache.ensureLoaded(song, duration)
            primeUpcomingAfter(song.videoId)
            return
        }

        playResolveJob = scope.launch {
            val knownDuration = song.durationMillis()
            lyricsCache.ensureLoaded(song, knownDuration)
            val resolved = try {
                prefetcher.resolveNow(song)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val startMs = resolved?.start?.startMs ?: BestPart.fallbackMs(knownDuration)
            val durationMs = resolved?.durationMs?.takeIf { it > 0L } ?: knownDuration
            player.playClip(song, startMs, durationMs, _uiState.value.clipDurationMs)
            if (durationMs > 0L && knownDuration <= 0L) {
                lyricsCache.ensureLoaded(song, durationMs)
            }
            primeUpcomingAfter(song.videoId)
        }
    }

    /** Pre-buffers Song N+1 onto the idle ExoPlayer deck and warms URL for N+2 (U3). */
    private fun primeUpcomingAfter(videoId: String) {
        primeNextJob?.cancel()
        val songs = _uiState.value.displayedSongs
        val idx = songs.indexOfFirst { it.videoId == videoId }
        if (idx < 0) return
        val next1 = songs.getOrNull(idx + 1) ?: return
        val next2 = songs.getOrNull(idx + 2)
        val clipLen = _uiState.value.clipDurationMs

        primeNextJob = scope.launch {
            val resolved = try {
                prefetcher.resolveNow(next1)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val dur = resolved?.durationMs?.takeIf { it > 0L } ?: next1.durationMillis()
            val start = resolved?.start?.startMs ?: BestPart.fallbackMs(dur)
            player.primeNext(next1, start, dur, clipLen)
            lyricsCache.ensureLoaded(next1, dur)
            next2?.let { player.warmStreamUrl(it.videoId) }
        }
    }

    fun seekWindowFraction(fraction: Float) {
        val snapshot = playback.value
        val activeId = snapshot.activeVideoId ?: return
        val duration = snapshot.trackDurationMs.takeIf { it > 0L }
            ?: prefetcher.known(activeId)?.durationMs
            ?: 0L
        if (duration <= 0L) return
        val newStart = ClipWindowMath.startForFraction(
            fraction = fraction,
            trackDurationMs = duration,
            clipLengthMs = snapshot.clipDurationMs,
        )
        player.seekClipWindow(newStart)
        // Exploring the heatmap indicates strong curiosity about this track.
        findItem(activeId)?.let { item ->
            recordTasteAndAdapt(item, TasteSignal.PREVIEW_LONG_DWELL, rerank = false)
        }
    }

    /** Quickly adds [song] to the pinned [ClipDiscoverUiState.targetPlaylist]. Returns false if no target is set. */
    fun quickAddToTarget(song: Song): Boolean {
        val target = _uiState.value.targetPlaylist ?: return false
        return addToSpecificPlaylist(song, target)
    }

    /** Adds [song] directly to an auto-suggested [PlaylistMatch] (A2). */
    fun quickAddToMatch(song: Song, match: PlaylistMatch) {
        val playlist = availablePlaylists.firstOrNull { it.playlistId == match.playlistId }
            ?: UserPlaylist(match.playlistId, match.playlistTitle, "", null)
        addToSpecificPlaylist(song, playlist)
    }

    private fun addToSpecificPlaylist(song: Song, target: UserPlaylist): Boolean {
        if (song.videoId in _uiState.value.addingVideoIds) return true
        val isPinnedTarget = _uiState.value.targetPlaylist?.playlistId == target.playlistId
        if (isPinnedTarget && song.videoId in _uiState.value.inTargetPlaylistIds) {
            onNotice(alreadyThereMessage())
            return true
        }
        _uiState.update { it.copy(addingVideoIds = it.addingVideoIds + song.videoId) }
        onAddSongToPlaylist(target, song) { added, alreadyThere, failed ->
            _uiState.update { state ->
                val marked = if (isPinnedTarget && (added > 0 || alreadyThere > 0)) {
                    state.inTargetPlaylistIds + song.videoId
                } else {
                    state.inTargetPlaylistIds
                }
                state.copy(
                    inTargetPlaylistIds = marked,
                    addingVideoIds = state.addingVideoIds - song.videoId,
                )
            }
            when {
                added > 0 -> {
                    addedThisSession.add(song.videoId)
                    findItem(song.videoId)?.let { item ->
                        recordTasteAndAdapt(item, TasteSignal.ADD_TO_PLAYLIST, rerank = true)
                    } ?: TasteBrain.record(song, TasteSignal.ADD_TO_PLAYLIST)
                    onNotice(addedMessage(target.title))
                }
                alreadyThere > 0 && failed == 0 -> onNotice(alreadyThereMessage())
                else -> onNotice(failedMessage())
            }
        }
        return true
    }

    /** Records full-play promotion from preview (+7 positive signal). */
    fun onPromoteToFullPlay(song: Song) {
        addedThisSession.add(song.videoId)
        findItem(song.videoId)?.let { item ->
            recordTasteAndAdapt(item, TasteSignal.PLAY_FULL_FROM_PREVIEW, rerank = false)
        } ?: TasteBrain.record(song, TasteSignal.PLAY_FULL_FROM_PREVIEW)
        stopPreview()
    }

    /** Records a Like tap from the row menu (+8 positive signal + live rerank). */
    fun onLikedSong(song: Song, becameLiked: Boolean) {
        if (!becameLiked) return
        findItem(song.videoId)?.let { item ->
            recordTasteAndAdapt(item, TasteSignal.LIKE, rerank = true)
        } ?: TasteBrain.record(song, TasteSignal.LIKE)
    }

    /** Dismisses [song] ("Not interested"), learns negative signal, removes it & reranks upcoming tracks. */
    fun dismissSong(song: Song) {
        val item = findItem(song.videoId)
        val wasPlaying = playback.value.activeVideoId == song.videoId
        val nextCandidate = if (wasPlaying) nextSongAfter(song.videoId) else null

        if (item != null) {
            recordTasteAndAdapt(item, TasteSignal.DISMISS_TRACK, rerank = false)
        } else {
            TasteBrain.record(song, TasteSignal.DISMISS_TRACK)
        }
        purgeAndRerank(
            predicate = { it.song.videoId == song.videoId },
            anchorVideoId = nextCandidate?.videoId,
        )
        if (wasPlaying) {
            if (_uiState.value.autoAdvance && nextCandidate != null) {
                startHighlightPreview(nextCandidate)
            } else {
                stopPreview()
            }
        }
        onNotice(dismissedMessage())
    }

    /** Mutes [song]'s primary artist permanently, purges all tracks by them & reranks upcoming tracks. */
    fun muteArtist(song: Song) {
        val item = findItem(song.videoId)
        val mutedKey = normalizePrimaryArtist(song.artist)
        val displayArtist = song.artist.split(",", " & ", " feat", " ft.").first().trim().ifEmpty { song.artist }
        val wasPlaying = playback.value.activeVideoId == song.videoId

        if (item != null) {
            recordTasteAndAdapt(item, TasteSignal.MUTE_ARTIST, rerank = false)
        } else {
            TasteBrain.record(song, TasteSignal.MUTE_ARTIST)
        }
        if (wasPlaying) stopPreview()

        purgeAndRerank(
            predicate = { normalizePrimaryArtist(it.song.artist) == mutedKey || it.song.videoId == song.videoId },
            anchorVideoId = playback.value.activeVideoId,
        )
        onNotice(mutedArtistMessage(displayArtist))
    }

    fun stopPreview() {
        playResolveJob?.cancel()
        primeNextJob?.cancel()
        player.stop()
    }

    fun dispose() {
        feedJob?.cancel()
        searchJob?.cancel()
        playlistSongsJob?.cancel()
        playResolveJob?.cancel()
        primeNextJob?.cancel()
        player.release()
    }

    private fun handlePreviewDwellSettled(videoId: String, dwellMs: Long) {
        if (videoId in addedThisSession) return
        // Heard enough to judge (1.5s..4.5s) and immediately moved away = soft negative signal (A1 + A5).
        if (dwellMs in QUICK_SKIP_MIN_MS..QUICK_SKIP_MAX_MS) {
            findItem(videoId)?.let { item ->
                recordTasteAndAdapt(item, TasteSignal.PREVIEW_QUICK_SKIP, rerank = true)
            }
        }
    }

    private fun handleLongDwellReached(videoId: String) {
        findItem(videoId)?.let { item ->
            recordTasteAndAdapt(item, TasteSignal.PREVIEW_LONG_DWELL, rerank = true)
        }
    }

    private fun recordTasteAndAdapt(
        item: RankedRecommendation,
        signal: TasteSignal,
        rerank: Boolean,
    ) {
        val song = item.song
        val genres = ArtistFacts.genresFor(song.artist)
        val analysis = TasteBrain.cachedAnalysis(song.videoId)
        TasteBrain.record(song, signal, source = item.source)
        session.record(song, signal, genres = genres, analysis = analysis)
        if (rerank && !_uiState.value.isSearching) {
            rerankCurrentFeed(anchorVideoId = song.videoId)
        }
    }

    private fun rerankCurrentFeed(anchorVideoId: String?) {
        val snapshot = _uiState.value
        val current = (snapshot.feedState as? UiState.Success)?.data ?: return
        if (current.isEmpty()) return
        val anchorIndex = anchorVideoId?.let { id -> current.indexOfFirst { it.song.videoId == id } } ?: -1
        val reranked = TasteRanker.rerankTail(
            current = current,
            anchorIndex = anchorIndex,
            engine = TasteBrain.engine,
            session = session,
            mode = snapshot.discoveryMode,
            targetPlaylistDna = targetPlaylistDna,
            hookinessOf = { id -> prefetcher.known(id)?.hookiness ?: BestParts.knownHighlight(id)?.hookiness ?: 0f },
            genresOf = { artist -> ArtistFacts.genresFor(artist) },
            analysisOf = { id -> TasteBrain.cachedAnalysis(id) },
            hourOfDay = LocalDateTime.now().hour,
        )
        val key = cacheKey(snapshot.selectedTab, snapshot.selectedMood, snapshot.discoveryMode)
        tabCache[key] = reranked
        _uiState.update { it.copy(feedState = UiState.Success(reranked)) }
    }

    private fun purgeAndRerank(
        predicate: (RankedRecommendation) -> Boolean,
        anchorVideoId: String?,
    ) {
        val snapshot = _uiState.value
        if (snapshot.isSearching) {
            val currentSearch = (snapshot.searchState as? UiState.Success)?.data ?: return
            _uiState.update { it.copy(searchState = UiState.Success(currentSearch.filterNot(predicate))) }
            return
        }
        val current = (snapshot.feedState as? UiState.Success)?.data ?: return
        val remaining = current.filterNot(predicate)
        val anchorIdx = anchorVideoId?.let { id -> remaining.indexOfFirst { it.song.videoId == id } } ?: -1
        val reranked = TasteRanker.rerankTail(
            current = remaining,
            anchorIndex = anchorIdx,
            engine = TasteBrain.engine,
            session = session,
            mode = snapshot.discoveryMode,
            targetPlaylistDna = targetPlaylistDna,
            hookinessOf = { id -> prefetcher.known(id)?.hookiness ?: BestParts.knownHighlight(id)?.hookiness ?: 0f },
            genresOf = { artist -> ArtistFacts.genresFor(artist) },
            analysisOf = { id -> TasteBrain.cachedAnalysis(id) },
            hourOfDay = LocalDateTime.now().hour,
        )
        tabCache.replaceAll { _, list -> list.filterNot(predicate) }
        val key = cacheKey(snapshot.selectedTab, snapshot.selectedMood, snapshot.discoveryMode)
        tabCache[key] = reranked
        _uiState.update { it.copy(feedState = UiState.Success(reranked)) }
    }

    private fun applyResolvedHookiness(resolved: Map<String, HighlightInfo>) {
        if (resolved.isEmpty()) return
        val current = (_uiState.value.feedState as? UiState.Success)?.data ?: return
        var changed = false
        val updated = current.map { rec ->
            val info = resolved[rec.song.videoId] ?: return@map rec
            if (info.hookiness <= rec.hookiness) return@map rec
            changed = true
            val upgradedReason = if (
                info.hookiness >= 0.70f &&
                rec.reason is RecommendationReason.FreshDiscovery
            ) {
                RecommendationReason.StrongHook
            } else {
                rec.reason
            }
            rec.copy(hookiness = info.hookiness, reason = upgradedReason)
        }
        if (changed) {
            _uiState.update { it.copy(feedState = UiState.Success(updated)) }
        }
    }

    private fun findItem(videoId: String): RankedRecommendation? =
        _uiState.value.displayedItems.firstOrNull { it.song.videoId == videoId }

    private fun nextSongAfter(videoId: String): Song? {
        val list = _uiState.value.displayedSongs
        val idx = list.indexOfFirst { it.videoId == videoId }
        return if (idx >= 0 && idx + 1 < list.size) list[idx + 1] else null
    }

    private fun handleClipFinished(finishedVideoId: String): Boolean {
        if (!_uiState.value.autoAdvance) return false
        val next = nextSongAfter(finishedVideoId) ?: return false
        startHighlightPreview(next)
        val list = _uiState.value.displayedSongs
        val idx = list.indexOfFirst { it.videoId == next.videoId }
        if (idx >= 0) prefetcher.prefetch(list.drop(idx + 1).take(4))
        return true
    }

    private fun cacheKey(tab: ClipDiscoverTab, mood: TopPickMood, mode: DiscoveryMode): String =
        if (tab == ClipDiscoverTab.MOOD) "${tab.name}:${mood.name}:${mode.name}" else "${tab.name}:${mode.name}"

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        const val INITIAL_PREFETCH_COUNT = 8
        const val MAX_SEEN_MEMORY = 250
        const val QUICK_SKIP_MIN_MS = 1_500L
        const val QUICK_SKIP_MAX_MS = 4_500L
        const val DNA_REFRESH_MS = 24L * 3600 * 1000
    }
}
