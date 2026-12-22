package com.music.bitchord.ui.player

import android.content.Context
import com.music.bitchord.data.bookmarks.TrackBookmarksStore
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.replay.year.BestParts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Builds a ready-to-export 15-second vertical Highlight Video [LyricsShareRequest]
 * from a song's YouTube Most Replayed peak (or user's saved Drop Bookmark) plus
 * its synced lyrics (D2).
 */
object HighlightShareBuilder {

    const val DEFAULT_HIGHLIGHT_WINDOW_MS = 15_000L
    private const val MAX_LINES_PER_CARD = 5
    private const val FALLBACK_LINE_DURATION_MS = 4_000L
    private const val LYRICS_TIMEOUT_MS = 4_000L

    /**
     * Pure selection math: slices up to 5 synced lyric lines falling inside
     * `[startMs, startMs + windowMs]` while staying within [SHARE_CARD_CHAR_BUDGET].
     * Falls back to a timed title card when synced lyrics are unavailable so
     * the 15-second Opus audio clip + animated backdrop still exports as MP4.
     */
    fun buildLines(
        song: Song,
        syncedLines: List<LyricLine>,
        startMs: Long,
        windowMs: Long = DEFAULT_HIGHLIGHT_WINDOW_MS,
    ): List<LyricsShareLine> {
        val safeStart = startMs.coerceAtLeast(0L)
        val safeWindow = windowMs.coerceIn(5_000L, 25_000L)
        val windowEnd = safeStart + safeWindow

        val timed = syncedLines
            .filter { it.timeMs >= 0L && !it.isGap && it.text.isNotBlank() }
            .sortedBy { it.timeMs }

        if (timed.isNotEmpty()) {
            val picked = ArrayList<LyricsShareLine>(MAX_LINES_PER_CARD)
            var chars = 0

            // Find the first line overlapping or starting near safeStart.
            val firstIdx = timed.indexOfFirst { line ->
                val idx = timed.indexOf(line)
                val nextStart = timed.getOrNull(idx + 1)?.timeMs ?: (line.timeMs + FALLBACK_LINE_DURATION_MS)
                nextStart > safeStart && line.timeMs < windowEnd
            }

            if (firstIdx >= 0) {
                for (i in firstIdx until timed.size) {
                    val line = timed[i]
                    if (line.timeMs >= windowEnd) break
                    val rawEnd = timed.getOrNull(i + 1)?.timeMs ?: (line.timeMs + FALLBACK_LINE_DURATION_MS)
                    val lineStart = line.timeMs.coerceAtLeast(safeStart)
                    val lineEnd = rawEnd.coerceAtMost(windowEnd)
                    if (lineEnd - lineStart < 600L) continue
                    if (!fitsOnCard(chars, line.text) && picked.isNotEmpty()) break

                    picked += LyricsShareLine(
                        text = line.text,
                        subText = null,
                        isGap = false,
                        startMs = lineStart,
                        endMs = lineEnd,
                        timing = line,
                    )
                    chars += line.text.length
                    if (picked.size >= MAX_LINES_PER_CARD) break
                }
            }

            if (picked.isNotEmpty()) return picked
        }

        // Fallback for instrumental / unsynced tracks: still plays the exact 15s highlight audio!
        return listOf(
            LyricsShareLine(
                text = "♫ ${song.title}",
                subText = song.artist.takeIf { it.isNotBlank() },
                isGap = false,
                startMs = safeStart,
                endMs = windowEnd,
                timing = null,
            ),
        )
    }

    /**
     * Resolves the highlight anchor (custom -> saved drop bookmark -> Most Replayed peak)
     * and synced lyrics, returning a [LyricsShareRequest] ready for [AndroidLyricsShareSheet].
     */
    suspend fun buildRequest(
        context: Context,
        song: Song,
        customStartMs: Long? = null,
        cachedLyrics: List<LyricLine>? = null,
        windowMs: Long = DEFAULT_HIGHLIGHT_WINDOW_MS,
    ): LyricsShareRequest = withContext(Dispatchers.IO) {
        val durationMs = song.durationMillis()
        val resolvedStartMs = customStartMs
            ?: TrackBookmarksStore.forTrack(song.videoId).firstOrNull()?.timestampMs
            ?: runCatching { BestParts.resolveFast(context, song).start.startMs }.getOrDefault(0L)

        val clampedStart = if (durationMs > windowMs) {
            resolvedStartMs.coerceIn(0L, (durationMs - windowMs).coerceAtLeast(0L))
        } else {
            resolvedStartMs.coerceAtLeast(0L)
        }

        val lyrics = cachedLyrics?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                withTimeoutOrNull(LYRICS_TIMEOUT_MS) {
                    LyricsRepository.lyrics(
                        videoId = song.videoId,
                        title = song.title,
                        artist = song.artist,
                        durationMs = durationMs,
                        album = song.albumName,
                        sources = AppSettings.lyricsSources.value,
                        order = AppSettings.lyricsSourceOrder.value,
                    )?.lines.orEmpty()
                }
            }.getOrNull().orEmpty()

        val shareLines = buildLines(song, lyrics, clampedStart, windowMs)
        LyricsShareRequest(
            song = song,
            artworkUrl = song.thumbnailUrl,
            lines = shareLines,
        )
    }
}
