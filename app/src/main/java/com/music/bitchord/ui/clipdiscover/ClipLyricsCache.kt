package com.music.bitchord.ui.clipdiscover

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Two-line live synced lyric snapshot for an active highlight preview (U2). */
data class ActiveLyricSnippet(
    val currentLine: String,
    val nextLine: String?,
)

/** Pure selection math for pulling the active + upcoming synced lyric line at [positionMs]. */
object ClipLyricMatcher {
    private const val LEAD_MS = 180L
    private const val PRE_INTRO_WINDOW_MS = 4_000L

    fun snippetAt(lines: List<LyricLine>, positionMs: Long): ActiveLyricSnippet? {
        val timed = lines.filter { it.timeMs >= 0L && !it.isGap && it.text.isNotBlank() }
        if (timed.isEmpty()) return null

        val target = positionMs + LEAD_MS
        var activeIdx = -1
        for (i in timed.indices) {
            if (timed[i].timeMs <= target) {
                activeIdx = i
            } else {
                break
            }
        }
        if (activeIdx < 0) {
            // If playback is just before the very first line, preview it as upcoming.
            val first = timed.first()
            return if (first.timeMs - positionMs <= PRE_INTRO_WINDOW_MS) {
                ActiveLyricSnippet(currentLine = first.text, nextLine = timed.getOrNull(1)?.text)
            } else {
                null
            }
        }
        val current = timed[activeIdx]
        val next = timed.getOrNull(activeIdx + 1)
        return ActiveLyricSnippet(
            currentLine = current.text,
            nextLine = next?.text,
        )
    }
}

/**
 * Session-scoped synced lyrics fetcher/cache for Clip Discover previews (U2).
 *
 * Strictly honors the user's [AppSettings.syncedLyrics] toggle and configured
 * provider list/order, caching misses in memory so re-auditioning never repeats
 * network calls.
 */
class ClipLyricsCache(private val scope: CoroutineScope) {
    private val gate = Semaphore(2)
    private val attempted = ConcurrentHashMap.newKeySet<String>()

    private val _lyrics = MutableStateFlow<Map<String, List<LyricLine>>>(emptyMap())
    val lyrics: StateFlow<Map<String, List<LyricLine>>> = _lyrics.asStateFlow()

    fun ensureLoaded(song: Song, resolvedDurationMs: Long = 0L) {
        if (!AppSettings.syncedLyrics.value) return
        val id = song.videoId
        if (id in _lyrics.value || !attempted.add(id)) return

        val durationMs = resolvedDurationMs.takeIf { it > 0L } ?: song.durationMillis()
        scope.launch(Dispatchers.IO) {
            try {
                val lines = gate.withPermit {
                    withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
                        LyricsRepository.lyrics(
                            videoId = id,
                            title = song.title,
                            artist = song.artist,
                            durationMs = durationMs,
                            album = song.albumName,
                            sources = AppSettings.lyricsSources.value,
                            order = AppSettings.lyricsSourceOrder.value,
                        )?.lines
                    }
                }
                val timed = lines?.filter { it.timeMs >= 0L && !it.isGap && it.text.isNotBlank() }.orEmpty()
                if (timed.isNotEmpty()) {
                    _lyrics.update { it + (id to timed) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort enhancement; preview plays cleanly without lyrics.
            }
        }
    }

    private companion object {
        const val LOOKUP_TIMEOUT_MS = 4_500L
    }
}
