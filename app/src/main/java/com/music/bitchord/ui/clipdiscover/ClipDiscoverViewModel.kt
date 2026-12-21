package com.music.bitchord.ui.clipdiscover

import android.content.Context
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.ReplayPeriod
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

/** Lightweight persistent preferences for Clip Discover (last target playlist & auto-advance). */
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

    private companion object {
        const val PREFS_NAME = "clip_discover_prefs"
        const val KEY_TARGET_PLAYLIST_ID = "last_target_playlist_id"
        const val KEY_AUTO_ADVANCE = "auto_advance"
    }
}

/** UI state owned by [ClipDiscoverController]. */
data class ClipDiscoverUiState(
    val selectedTab: ClipDiscoverTab = ClipDiscoverTab.FOR_YOU,
    val selectedMood: TopPickMood = TopPickMood.ENERGY,
    val searchQuery: String = "",
    val feedState: UiState<List<Song>> = UiState.Loading,
    val searchState: UiState<List<Song>>? = null,
    val refreshing: Boolean = false,
    val autoAdvance: Boolean = false,
    val targetPlaylist: UserPlaylist? = null,
    val inTargetPlaylistIds: Set<String> = emptySet(),
    val addingVideoIds: Set<String> = emptySet(),
    val hasPlaylistSeeds: Boolean = false,
) {
    val isSearching: Boolean get() = searchQuery.isNotBlank()

    val displayedSongs: List<Song>
        get() = when {
            isSearching -> (searchState as? UiState.Success)?.data.orEmpty()
            else -> (feedState as? UiState.Success)?.data.orEmpty()
        }
}

/**
 * Coordinates recommendation feeds, inline search, highlight prefetching,
 * preview playback, and 1-tap playlist additions for one Clip Discover session.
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
) {
    private val prefs = ClipDiscoverPrefs(context)
    private val prefetcher = HighlightPrefetcher(context, scope)
    val highlights: StateFlow<Map<String, HighlightInfo>> = prefetcher.highlights

    private val seenVideoIds = LinkedHashSet<String>()
    private val tabCache = HashMap<String, List<Song>>()
    private var targetPlaylistSongs: List<Song> = initialSeedSongs
    private var feedJob: Job? = null
    private var searchJob: Job? = null
    private var playlistSongsJob: Job? = null
    private var playResolveJob: Job? = null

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
            autoAdvance = prefs.autoAdvance,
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
    )

    val playback: StateFlow<PreviewPlaybackState> = player.state

    init {
        if (initialPlaylistId != null && initialSeedSongs.isEmpty()) {
            loadTargetPlaylistSongs(initialPlaylistId)
        }
        loadActiveTab(forceRefresh = false)
    }

    /** Reconciles the target playlist object once [MainViewModel.playlists] finishes loading. */
    fun syncPlaylists(playlists: List<UserPlaylist>) {
        if (playlists.isEmpty()) return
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

    fun selectTargetPlaylist(playlist: UserPlaylist?, persist: Boolean = true) {
        if (persist) prefs.lastTargetPlaylistId = playlist?.playlistId
        if (playlist == null) {
            targetPlaylistSongs = emptyList()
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
        tabCache.remove(cacheKey(ClipDiscoverTab.FOR_PLAYLIST, _uiState.value.selectedMood))
        loadTargetPlaylistSongs(playlist.playlistId)
    }

    private fun loadTargetPlaylistSongs(playlistId: String) {
        playlistSongsJob?.cancel()
        playlistSongsJob = scope.launch {
            val songs = YtMusicRepository.allSongs("VL$playlistId").getOrNull().orEmpty()
            targetPlaylistSongs = songs
            _uiState.update {
                it.copy(
                    inTargetPlaylistIds = it.inTargetPlaylistIds + songs.mapTo(HashSet()) { s -> s.videoId },
                    hasPlaylistSeeds = songs.isNotEmpty(),
                )
            }
            if (_uiState.value.selectedTab == ClipDiscoverTab.FOR_PLAYLIST && songs.isNotEmpty()) {
                loadActiveTab(forceRefresh = true)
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

    fun toggleAutoAdvance() {
        val next = !_uiState.value.autoAdvance
        prefs.autoAdvance = next
        _uiState.update { it.copy(autoAdvance = next) }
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
                    _uiState.update { it.copy(searchState = UiState.Success(songs)) }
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
        val key = cacheKey(snapshot.selectedTab, snapshot.selectedMood)
        if (!forceRefresh) {
            tabCache[key]?.let { cached ->
                _uiState.update { it.copy(feedState = UiState.Success(cached), refreshing = false) }
                prefetcher.prefetch(cached.take(INITIAL_PREFETCH_COUNT))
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
            val result = when (snapshot.selectedTab) {
                ClipDiscoverTab.FOR_YOU -> {
                    val localTop = withContext(Dispatchers.IO) {
                        runCatching {
                            ListeningStats.summary(ReplayPeriod.THIS_MONTH)
                                .songs.map { it.song }
                        }.getOrDefault(emptyList())
                    }
                    ClipDiscoverFeed.loadForYou(
                        homeShelves = homeShelvesProvider(),
                        localSongs = localTop,
                        excludeVideoIds = exclude,
                        seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                    )
                }
                ClipDiscoverTab.TRENDING -> ClipDiscoverFeed.loadTrending(
                    excludeVideoIds = exclude,
                    seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                )
                ClipDiscoverTab.MOOD -> ClipDiscoverFeed.loadMood(
                    mood = snapshot.selectedMood,
                    excludeVideoIds = exclude,
                    seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                )
                ClipDiscoverTab.FOR_PLAYLIST -> {
                    if (targetPlaylistSongs.isEmpty()) {
                        Result.success(emptyList())
                    } else {
                        ClipDiscoverFeed.loadForPlaylist(
                            playlistSongs = targetPlaylistSongs,
                            seenVideoIds = if (forceRefresh) seenVideoIds else emptySet(),
                        )
                    }
                }
            }

            result.fold(
                onSuccess = { songs ->
                    songs.forEach { seenVideoIds.add(it.videoId) }
                    if (seenVideoIds.size > MAX_SEEN_MEMORY) {
                        val dropCount = seenVideoIds.size - MAX_SEEN_MEMORY
                        val iter = seenVideoIds.iterator()
                        repeat(dropCount) { if (iter.hasNext()) { iter.next(); iter.remove() } }
                    }
                    tabCache[key] = songs
                    _uiState.update { it.copy(feedState = UiState.Success(songs), refreshing = false) }
                    prefetcher.prefetch(songs.take(INITIAL_PREFETCH_COUNT))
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
        val cached = prefetcher.known(song.videoId)
        if (cached != null) {
            val duration = cached.durationMs.takeIf { it > 0L } ?: song.durationMillis()
            player.playClip(song, cached.start.startMs, duration)
            return
        }

        playResolveJob = scope.launch {
            // Immediately reflect active loading state on the tapped row while resolving heatmap.
            val knownDuration = song.durationMillis()
            val resolved = try {
                prefetcher.resolveNow(song)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val startMs = resolved?.start?.startMs ?: com.music.bitchord.ui.replay.year.BestPart.fallbackMs(knownDuration)
            val durationMs = resolved?.durationMs?.takeIf { it > 0L } ?: knownDuration
            player.playClip(song, startMs, durationMs)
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
    }

    /** Quickly adds [song] to the pinned [ClipDiscoverUiState.targetPlaylist]. Returns false if no target is set. */
    fun quickAddToTarget(song: Song): Boolean {
        val target = _uiState.value.targetPlaylist ?: return false
        if (song.videoId in _uiState.value.addingVideoIds) return true
        if (song.videoId in _uiState.value.inTargetPlaylistIds) {
            onNotice(alreadyThereMessage())
            return true
        }
        _uiState.update { it.copy(addingVideoIds = it.addingVideoIds + song.videoId) }
        onAddSongToPlaylist(target, song) { added, alreadyThere, failed ->
            _uiState.update { state ->
                val marked = if (added > 0 || alreadyThere > 0) {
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
                added > 0 -> onNotice(addedMessage(target.title))
                alreadyThere > 0 && failed == 0 -> onNotice(alreadyThereMessage())
                else -> onNotice(failedMessage())
            }
        }
        return true
    }

    fun markAddedToPlaylist(playlistId: String, videoId: String) {
        if (_uiState.value.targetPlaylist?.playlistId == playlistId) {
            _uiState.update { it.copy(inTargetPlaylistIds = it.inTargetPlaylistIds + videoId) }
        }
    }

    fun stopPreview() {
        playResolveJob?.cancel()
        player.stop()
    }

    fun dispose() {
        feedJob?.cancel()
        searchJob?.cancel()
        playlistSongsJob?.cancel()
        playResolveJob?.cancel()
        player.release()
    }

    private fun handleClipFinished(finishedVideoId: String): Boolean {
        if (!_uiState.value.autoAdvance) return false
        val list = _uiState.value.displayedSongs
        val idx = list.indexOfFirst { it.videoId == finishedVideoId }
        if (idx < 0 || idx + 1 >= list.size) return false
        val next = list[idx + 1]
        startHighlightPreview(next)
        // Prefetch a few tracks ahead while auto-advancing hands-free.
        prefetcher.prefetch(list.drop(idx + 2).take(4))
        return true
    }

    private fun cacheKey(tab: ClipDiscoverTab, mood: TopPickMood): String =
        if (tab == ClipDiscoverTab.MOOD) "${tab.name}:${mood.name}" else tab.name

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        const val INITIAL_PREFETCH_COUNT = 8
        const val MAX_SEEN_MEMORY = 250
    }
}
