package com.music.bitchord.data.bookmarks

import android.content.Context
import android.util.Log
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

/** A user-saved timestamp marker and short memory note inside a song (D3). */
@Serializable
data class TrackBookmark(
    val id: String,
    val videoId: String,
    val songTitle: String,
    val artist: String,
    val timestampMs: Long,
    val note: String,
    val createdAtMs: Long,
)

@Serializable
data class TrackBookmarksSnapshot(
    val version: Int = 1,
    val byTrack: Map<String, List<TrackBookmark>> = emptyMap(),
)

/** Pure, testable engine behind [TrackBookmarksStore]. */
class TrackBookmarksEngine(initial: TrackBookmarksSnapshot = TrackBookmarksSnapshot()) {
    private val lock = Any()
    private val map = LinkedHashMap<String, MutableList<TrackBookmark>>().apply {
        initial.byTrack.forEach { (id, list) ->
            put(id, list.sortedBy { it.timestampMs }.toMutableList())
        }
    }

    fun forTrack(videoId: String): List<TrackBookmark> = synchronized(lock) {
        map[videoId]?.toList().orEmpty()
    }

    fun allGrouped(): Map<String, List<TrackBookmark>> = synchronized(lock) {
        map.mapValues { it.value.toList() }
    }

    fun add(
        song: Song,
        timestampMs: Long,
        note: String,
        nowMs: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString(),
    ): TrackBookmark = synchronized(lock) {
        val safeMs = timestampMs.coerceAtLeast(0L)
        val cleanNote = note.trim().take(120)
        val list = map.getOrPut(song.videoId) { ArrayList() }

        // If a bookmark already exists within 1.5s, update its note in place rather than cluttering.
        val nearIdx = list.indexOfFirst { kotlin.math.abs(it.timestampMs - safeMs) <= 1_500L }
        val entry = TrackBookmark(
            id = if (nearIdx >= 0) list[nearIdx].id else id,
            videoId = song.videoId,
            songTitle = song.title,
            artist = song.artist,
            timestampMs = safeMs,
            note = cleanNote,
            createdAtMs = nowMs,
        )
        if (nearIdx >= 0) {
            list[nearIdx] = entry
        } else {
            list.add(entry)
            if (list.size > MAX_PER_TRACK) {
                list.sortByDescending { it.createdAtMs }
                while (list.size > MAX_PER_TRACK) list.removeAt(list.lastIndex)
            }
        }
        list.sortBy { it.timestampMs }
        entry
    }

    fun remove(videoId: String, bookmarkId: String): Boolean = synchronized(lock) {
        val list = map[videoId] ?: return false
        val removed = list.removeAll { it.id == bookmarkId }
        if (list.isEmpty()) map.remove(videoId)
        removed
    }

    fun snapshot(): TrackBookmarksSnapshot = synchronized(lock) {
        TrackBookmarksSnapshot(byTrack = map.mapValues { it.value.toList() })
    }

    fun restore(snap: TrackBookmarksSnapshot) = synchronized(lock) {
        map.clear()
        snap.byTrack.forEach { (id, list) ->
            if (list.isNotEmpty()) map[id] = list.sortedBy { it.timestampMs }.toMutableList()
        }
    }

    companion object {
        private const val MAX_PER_TRACK = 12
    }
}

/**
 * On-device persistent store for favorite song timestamps ("Drop / Memory Notes") (D3).
 * Saved to `filesDir/track_bookmarks.json`.
 */
object TrackBookmarksStore {
    private const val TAG = "TrackBookmarksStore"
    private const val FILE_NAME = "track_bookmarks.json"
    private const val SAVE_DEBOUNCE_MS = 600L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val engine = TrackBookmarksEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var file: File? = null
    private var saveJob: Job? = null

    private val _bookmarks = MutableStateFlow<Map<String, List<TrackBookmark>>>(emptyMap())
    val bookmarks: StateFlow<Map<String, List<TrackBookmark>>> = _bookmarks.asStateFlow()

    fun init(context: Context) {
        val target = File(context.applicationContext.filesDir, FILE_NAME)
        file = target
        scope.launch {
            runCatching {
                if (target.exists()) {
                    val snap = json.decodeFromString(TrackBookmarksSnapshot.serializer(), target.readText())
                    engine.restore(snap)
                    _bookmarks.value = engine.allGrouped()
                }
            }.onFailure { Log.w(TAG, "failed loading track bookmarks: ${it.message}") }
        }
    }

    fun forTrack(videoId: String): List<TrackBookmark> = engine.forTrack(videoId)

    fun add(song: Song, timestampMs: Long, note: String): TrackBookmark {
        val added = engine.add(song, timestampMs, note)
        _bookmarks.value = engine.allGrouped()
        scheduleSave()
        return added
    }

    fun remove(videoId: String, bookmarkId: String) {
        if (engine.remove(videoId, bookmarkId)) {
            _bookmarks.value = engine.allGrouped()
            scheduleSave()
        }
    }

    fun formatTimestamp(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.ROOT, "%d:%02d", mins, secs)
    }

    private fun scheduleSave() {
        val target = file ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            runCatching {
                val payload = json.encodeToString(TrackBookmarksSnapshot.serializer(), engine.snapshot())
                val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(payload)
                tmp.renameTo(target)
            }.onFailure { Log.w(TAG, "failed saving track bookmarks: ${it.message}") }
        }
    }
}
