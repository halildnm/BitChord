package com.music.bitchord.ui.clipdiscover

import android.content.Context
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.replay.year.BestParts
import com.music.bitchord.ui.replay.year.HighlightInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves and caches YouTube "Most replayed" highlights for visible rows of
 * the Clip Discover list with bounded concurrency, so tapping a song starts its
 * highlight clip with minimal latency and immediately draws the heatmap curve.
 */
class HighlightPrefetcher(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val gate = Semaphore(MAX_CONCURRENT_LOOKUPS)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    private val _highlights = MutableStateFlow<Map<String, HighlightInfo>>(emptyMap())
    val highlights: StateFlow<Map<String, HighlightInfo>> = _highlights.asStateFlow()

    fun known(videoId: String): HighlightInfo? =
        _highlights.value[videoId] ?: BestParts.knownHighlight(videoId)

    /** Queues background highlight resolution for [songs], skipping cached and active lookups. */
    fun prefetch(songs: List<Song>) {
        songs.forEach { song ->
            val id = song.videoId
            if (id in _highlights.value) return@forEach
            BestParts.knownHighlight(id)?.let { cached ->
                _highlights.update { it + (id to cached) }
                return@forEach
            }
            if (!inFlight.add(id)) return@forEach
            scope.launch(Dispatchers.IO) {
                try {
                    val info = gate.withPermit {
                        BestParts.resolveFast(context.applicationContext, song)
                    }
                    _highlights.update { it + (id to info) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort prefetch; on-tap resolve will handle fallback.
                } finally {
                    inFlight.remove(id)
                }
            }
        }
    }

    /** Resolves [song] immediately (bypassing the background prefetch queue) when tapped. */
    suspend fun resolveNow(song: Song): HighlightInfo {
        known(song.videoId)?.let { return it }
        val info = BestParts.resolveFast(context.applicationContext, song)
        _highlights.update { it + (song.videoId to info) }
        return info
    }

    private companion object {
        const val MAX_CONCURRENT_LOOKUPS = 3
    }
}
