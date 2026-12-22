package com.music.bitchord.ui.clipdiscover

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.ui.replay.year.BestParts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** Live UI snapshot of the active highlight clip preview. */
data class PreviewPlaybackState(
    val activeVideoId: String? = null,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val clipStartMs: Long = 0L,
    val clipDurationMs: Long = ClipWindowMath.DEFAULT_CLIP_DURATION_MS,
    val elapsedMs: Long = 0L,
    val trackDurationMs: Long = 0L,
    val error: String? = null,
) {
    val progress: Float
        get() = if (clipDurationMs > 0L) {
            (elapsedMs.toFloat() / clipDurationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

/**
 * Traceless dual-deck ExoPlayer for interactive Instagram-Notes-style highlight
 * previews.
 *
 * Adapted from [com.music.bitchord.ui.replay.year.YearClipPlayer]: reads audio
 * straight through [AudioCache.opusShareSource] (with a cold-start fallback to
 * [StreamResolver.resolve]) so previews never touch the main playback queue,
 * listening history, Replay counters, scrobblers, or media notification.
 *
 * Main thread only (matching ExoPlayer's threading model).
 */
@OptIn(UnstableApi::class)
class ClipPreviewPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onWillStartAudio: () -> Unit,
    private val onClipFinished: (finishedVideoId: String) -> Boolean,
    private val onPreviewDwellSettled: (videoId: String, dwellMs: Long) -> Unit = { _, _ -> },
    private val onLongDwellReached: (videoId: String) -> Unit = {},
) {
    private class Deck(val player: ExoPlayer) {
        var videoId: String? = null
        var primedStartMs: Long = -1L
        var isPrimed: Boolean = false
        var fade: Job? = null
        var listener: Player.Listener? = null
    }

    private val decks = Array(2) { Deck(newPlayer()) }
    private var live = 0
    private var loadJob: Job? = null
    private var primeJob: Job? = null
    private var tickerJob: Job? = null
    private var released = false
    private var activeDwellVideoId: String? = null
    private var activeDwellMs: Long = 0L
    private var longDwellNotified: Boolean = false

    private val _state = MutableStateFlow(PreviewPlaybackState())
    val state: StateFlow<PreviewPlaybackState> = _state.asStateFlow()

    private fun newPlayer(): ExoPlayer = ExoPlayer.Builder(context.applicationContext).build().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            false,
        )
        repeatMode = Player.REPEAT_MODE_OFF
        volume = 0f
    }

    /**
     * Pre-buffers [song] at [startMs] on the idle ExoPlayer deck (U3) so
     * swiping/tapping to it starts instantaneously with near-zero latency.
     */
    fun primeNext(
        song: Song,
        startMs: Long,
        trackDurationMs: Long,
        clipDurationMs: Long = ClipWindowMath.DEFAULT_CLIP_DURATION_MS,
    ) {
        if (released) return
        val liveDeck = decks[live]
        if (liveDeck.videoId == song.videoId) return
        val idleIndex = 1 - live
        val idleDeck = decks[idleIndex]
        val window = ClipWindowMath.clampWindow(startMs, trackDurationMs, clipDurationMs)
        if (idleDeck.isPrimed && idleDeck.videoId == song.videoId && idleDeck.primedStartMs == window.startMs) {
            return
        }

        primeJob?.cancel()
        primeJob = scope.launch(Dispatchers.Main.immediate) {
            // Wait for any crossfade-out on the idle deck to finish before loading over it.
            idleDeck.fade?.join()
            if (released || !isActive || decks[live] === idleDeck) return@launch
            try {
                val source = resolveMediaSource(song) ?: return@launch
                if (released || !isActive || decks[live] === idleDeck) return@launch
                detachListener(idleDeck)
                idleDeck.videoId = song.videoId
                idleDeck.primedStartMs = window.startMs
                idleDeck.isPrimed = true
                idleDeck.player.volume = 0f
                idleDeck.player.setMediaSource(source, window.startMs)
                idleDeck.player.playWhenReady = false
                idleDeck.player.prepare()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                idleDeck.isPrimed = false
                idleDeck.primedStartMs = -1L
            }
        }
    }

    /** Warms StreamResolver's in-memory URL cache for an upcoming song beyond the idle deck (U3). */
    fun warmStreamUrl(videoId: String) {
        if (released || !BestParts.isYouTubeId(videoId)) return
        scope.launch(Dispatchers.IO) {
            runCatching { StreamResolver.resolve(videoId) }
        }
    }

    /**
     * Starts playing a [clipDurationMs] highlight window of [song] beginning at
     * [startMs], crossfading out any previously playing preview. Uses the
     * pre-buffered idle deck immediately when already primed for [song].
     */
    fun playClip(
        song: Song,
        startMs: Long,
        trackDurationMs: Long,
        clipDurationMs: Long = ClipWindowMath.DEFAULT_CLIP_DURATION_MS,
    ) {
        if (released) return
        settleActiveDwell()
        activeDwellVideoId = song.videoId
        activeDwellMs = 0L
        longDwellNotified = false
        val window = ClipWindowMath.clampWindow(startMs, trackDurationMs, clipDurationMs)
        loadJob?.cancel()
        primeJob?.cancel()
        tickerJob?.cancel()

        val previous = decks[live]
        val nextIndex = 1 - live
        val next = decks[nextIndex]
        val hitPrimed = next.isPrimed &&
            next.videoId == song.videoId &&
            kotlin.math.abs(next.primedStartMs - window.startMs) <= 1_500L &&
            next.player.playbackState != Player.STATE_IDLE &&
            next.player.playbackState != Player.STATE_ENDED

        _state.value = PreviewPlaybackState(
            activeVideoId = song.videoId,
            isLoading = !hitPrimed || next.player.playbackState == Player.STATE_BUFFERING,
            isPlaying = false,
            clipStartMs = window.startMs,
            clipDurationMs = window.durationMs,
            elapsedMs = 0L,
            trackDurationMs = trackDurationMs,
            error = null,
        )

        onWillStartAudio()
        fadeOutAndStop(previous, CROSSFADE_OUT_MS)
        live = nextIndex

        loadJob = scope.launch(Dispatchers.Main.immediate) {
            try {
                detachListener(next)
                next.fade?.cancel()
                next.videoId = song.videoId
                next.isPrimed = false
                next.primedStartMs = -1L

                val listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (released || decks[live] !== next || next.videoId != song.videoId) return
                        when (playbackState) {
                            Player.STATE_READY -> {
                                val realDuration = next.player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                                if (realDuration != null && _state.value.trackDurationMs <= 0L) {
                                    val reclamped = ClipWindowMath.clampWindow(
                                        requestedStartMs = _state.value.clipStartMs,
                                        trackDurationMs = realDuration,
                                        clipLengthMs = clipDurationMs,
                                    )
                                    _state.update {
                                        it.copy(
                                            trackDurationMs = realDuration,
                                            clipStartMs = reclamped.startMs,
                                            clipDurationMs = reclamped.durationMs,
                                        )
                                    }
                                    if (reclamped.startMs != window.startMs) {
                                        next.player.seekTo(reclamped.startMs)
                                    }
                                }
                                if (next.player.playWhenReady) {
                                    _state.update { it.copy(isLoading = false, isPlaying = true, error = null) }
                                    fadeVolume(next, 1f, if (hitPrimed) PRIMED_FADE_IN_MS else FADE_IN_MS)
                                    startTicker(next, song.videoId)
                                }
                            }
                            Player.STATE_BUFFERING -> {
                                _state.update { it.copy(isLoading = true) }
                            }
                            Player.STATE_ENDED -> {
                                handleWindowEnd(next, song.videoId)
                            }
                            else -> Unit
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (released || decks[live] !== next || next.videoId != song.videoId) return
                        _state.update {
                            it.copy(
                                isPlaying = isPlaying,
                                isLoading = if (isPlaying) false else it.isLoading,
                            )
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (released || decks[live] !== next || next.videoId != song.videoId) return
                        Log.w(TAG, "Preview playback error for ${song.videoId}: ${error.message}")
                        tickerJob?.cancel()
                        _state.update {
                            it.copy(isLoading = false, isPlaying = false, error = error.localizedMessage ?: "Error")
                        }
                    }
                }
                next.listener = listener
                next.player.addListener(listener)

                if (hitPrimed) {
                    next.player.volume = 0f
                    next.player.playWhenReady = true
                    next.player.play()
                    if (next.player.playbackState == Player.STATE_READY) {
                        val realDuration = next.player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isPlaying = true,
                                trackDurationMs = realDuration ?: it.trackDurationMs,
                                error = null,
                            )
                        }
                        fadeVolume(next, 1f, PRIMED_FADE_IN_MS)
                        startTicker(next, song.videoId)
                    }
                    return@launch
                }

                val source = resolveMediaSource(song)
                if (released || !isActive) return@launch
                if (source == null) {
                    _state.update { it.copy(isLoading = false, isPlaying = false, error = "Stream unavailable") }
                    return@launch
                }
                next.player.volume = 0f
                next.player.setMediaSource(source, window.startMs)
                next.player.playWhenReady = true
                next.player.prepare()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start preview for ${song.videoId}: ${e.message}")
                _state.update {
                    it.copy(isLoading = false, isPlaying = false, error = e.message ?: "Error")
                }
            }
        }
    }

    /** Toggles play/pause on the currently active preview without losing its clip window. */
    fun togglePause() {
        if (released) return
        val current = decks[live]
        val activeId = _state.value.activeVideoId ?: return
        if (current.videoId != activeId) return
        if (current.player.isPlaying || current.player.playWhenReady) {
            tickerJob?.cancel()
            current.fade?.cancel()
            current.player.playWhenReady = false
            current.player.pause()
            _state.update { it.copy(isPlaying = false, isLoading = false) }
        } else {
            onWillStartAudio()
            current.player.volume = 0f
            current.player.playWhenReady = true
            current.player.play()
            fadeVolume(current, 1f, RESUME_FADE_MS)
            _state.update { it.copy(isPlaying = true) }
            startTicker(current, activeId)
        }
    }

    /** Moves the active 20-second clip window to start at [newStartMs] (heatmap scrubber). */
    fun seekClipWindow(newStartMs: Long) {
        if (released) return
        val current = decks[live]
        val snapshot = _state.value
        val activeId = snapshot.activeVideoId ?: return
        if (current.videoId != activeId) return

        val realDuration = current.player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            ?: snapshot.trackDurationMs
        val clamped = ClipWindowMath.clampWindow(
            requestedStartMs = newStartMs,
            trackDurationMs = realDuration,
            clipLengthMs = snapshot.clipDurationMs,
        )
        _state.update {
            it.copy(
                clipStartMs = clamped.startMs,
                clipDurationMs = clamped.durationMs,
                elapsedMs = 0L,
                trackDurationMs = realDuration,
            )
        }
        onWillStartAudio()
        current.player.seekTo(clamped.startMs)
        if (!current.player.isPlaying) {
            current.player.volume = 1f
            current.player.playWhenReady = true
            current.player.play()
        }
        startTicker(current, activeId)
    }

    /** Stops and fades out active preview playback cleanly. */
    fun stop() {
        if (released) return
        settleActiveDwell()
        loadJob?.cancel()
        primeJob?.cancel()
        tickerJob?.cancel()
        decks.forEach { fadeOutAndStop(it, STOP_FADE_MS) }
        _state.value = PreviewPlaybackState()
    }

    /** Releases both ExoPlayer decks permanently using an independent scope for fade-out. */
    fun release() {
        if (released) return
        settleActiveDwell()
        released = true
        loadJob?.cancel()
        primeJob?.cancel()
        tickerJob?.cancel()
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        decks.forEach { deck ->
            detachListener(deck)
            deck.fade?.cancel()
            val player = deck.player
            if (!player.isPlaying) {
                player.release()
                return@forEach
            }
            cleanupScope.launch {
                try {
                    ramp(player, 0f, STOP_FADE_MS)
                } finally {
                    player.release()
                }
            }
        }
    }

    private fun startTicker(deck: Deck, videoId: String) {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive && !released && decks[live] === deck && deck.videoId == videoId) {
                val snapshot = _state.value
                if (deck.player.isPlaying) {
                    if (activeDwellVideoId == videoId) {
                        activeDwellMs += TICK_MS
                        if (!longDwellNotified && activeDwellMs >= LONG_DWELL_MS) {
                            longDwellNotified = true
                            onLongDwellReached(videoId)
                        }
                    }
                    val pos = deck.player.currentPosition
                    val elapsed = (pos - snapshot.clipStartMs).coerceAtLeast(0L)
                    if (elapsed >= snapshot.clipDurationMs) {
                        handleWindowEnd(deck, videoId)
                        return@launch
                    }
                    _state.update { it.copy(elapsedMs = elapsed, isPlaying = true, isLoading = false) }
                }
                delay(TICK_MS)
            }
        }
    }

    private fun handleWindowEnd(deck: Deck, videoId: String) {
        if (released || decks[live] !== deck || deck.videoId != videoId) return
        tickerJob?.cancel()
        if (onClipFinished(videoId)) return

        // Loop seamlessly within the highlight window.
        val startMs = _state.value.clipStartMs
        deck.fade?.cancel()
        deck.fade = scope.launch(Dispatchers.Main.immediate) {
            ramp(deck.player, 0f, LOOP_FADE_OUT_MS)
            if (released || decks[live] !== deck || deck.videoId != videoId) return@launch
            deck.player.seekTo(startMs)
            deck.player.playWhenReady = true
            deck.player.play()
            _state.update { it.copy(elapsedMs = 0L, isPlaying = true) }
            ramp(deck.player, 1f, LOOP_FADE_IN_MS)
            startTicker(deck, videoId)
        }
    }

    private suspend fun resolveMediaSource(song: Song): MediaSource? {
        val id = song.videoId
        if (song.localUri != null || id.startsWith("content://") || id.startsWith("file://")) {
            val uri = Uri.parse(song.localUri ?: id)
            return DefaultMediaSourceFactory(context.applicationContext)
                .createMediaSource(MediaItem.fromUri(uri))
        }
        if (!BestParts.isYouTubeId(id)) return null

        // Primary path: BitChord's shared AudioCache opus source (zero trace in player state).
        AudioCache.opusShareSource(id)?.let { (factory, uri) ->
            return DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.fromUri(uri))
        }

        // Brief wait if PlaybackService is still initializing upstreamFactory right after cold launch.
        repeat(4) {
            delay(150)
            AudioCache.opusShareSource(id)?.let { (factory, uri) ->
                return DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.fromUri(uri))
            }
        }

        // Cold-start fallback: direct StreamResolver URL via HTTP data source.
        val resolvedUrl = withContext(Dispatchers.IO) {
            runCatching { StreamResolver.resolve(id) }.getOrNull()
        } ?: return null
        val headers = StreamResolver.mediaHeadersFor(resolvedUrl)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .apply { if (headers.isNotEmpty()) setDefaultRequestProperties(headers) }
        return DefaultMediaSourceFactory(httpFactory).createMediaSource(MediaItem.fromUri(resolvedUrl))
    }

    private fun detachListener(deck: Deck) {
        deck.listener?.let { deck.player.removeListener(it) }
        deck.listener = null
    }

    private fun fadeOutAndStop(deck: Deck, millis: Long) {
        detachListener(deck)
        deck.isPrimed = false
        deck.primedStartMs = -1L
        if (deck.videoId == null && !deck.player.isPlaying) return
        deck.videoId = null
        deck.fade?.cancel()
        deck.fade = scope.launch(Dispatchers.Main.immediate) {
            if (deck.player.isPlaying) {
                ramp(deck.player, 0f, millis)
            }
            deck.player.playWhenReady = false
            deck.player.pause()
            deck.player.stop()
        }
    }

    private fun fadeVolume(deck: Deck, target: Float, millis: Long) {
        deck.fade?.cancel()
        deck.fade = scope.launch(Dispatchers.Main.immediate) {
            ramp(deck.player, target, millis)
        }
    }

    private suspend fun ramp(player: ExoPlayer, to: Float, millis: Long) {
        val from = player.volume
        val steps = (millis / STEP_MS).coerceAtLeast(1)
        for (i in 1..steps) {
            delay(STEP_MS)
            val t = i.toFloat() / steps
            val eased = if (to > from) sqrt(t) else t * t
            player.volume = (from + (to - from) * eased).coerceIn(0f, 1f)
        }
        player.volume = to.coerceIn(0f, 1f)
    }

    private companion object {
        const val TAG = "BitChordClipPreview"
        const val FADE_IN_MS = 300L
        const val PRIMED_FADE_IN_MS = 180L
        const val RESUME_FADE_MS = 180L
        const val CROSSFADE_OUT_MS = 260L
        const val STOP_FADE_MS = 220L
        const val LOOP_FADE_OUT_MS = 200L
        const val LOOP_FADE_IN_MS = 240L
        const val STEP_MS = 16L
        const val TICK_MS = 50L
        const val LONG_DWELL_MS = 12_000L
    }

    private fun settleActiveDwell() {
        val id = activeDwellVideoId ?: return
        val dwell = activeDwellMs
        activeDwellVideoId = null
        activeDwellMs = 0L
        longDwellNotified = false
        if (dwell > 0L) onPreviewDwellSettled(id, dwell)
    }
}
