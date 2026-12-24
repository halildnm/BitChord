package com.music.bitchord.data.ai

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

@Serializable
data class AiReportCacheSnapshot(
    val version: Int = 1,
    val songs: Map<String, SongAiReport> = emptyMap(),
    val artists: Map<String, ArtistAiReport> = emptyMap(),
)

/**
 * Pure, testable LRU cache backing [AiReportCache]. Keeps song and artist
 * reports keyed by stable entity id + normalized language tag.
 */
class AiReportCacheEngine(
    initial: AiReportCacheSnapshot = AiReportCacheSnapshot(),
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val songs = LinkedHashMap<String, SongAiReport>(16, 0.75f, true)
    private val artists = LinkedHashMap<String, ArtistAiReport>(16, 0.75f, true)

    init {
        initial.songs.entries
            .sortedBy { it.value.generatedAtMs }
            .forEach { (k, v) -> songs[k] = v }
        initial.artists.entries
            .sortedBy { it.value.generatedAtMs }
            .forEach { (k, v) -> artists[k] = v }
        evictIfNeeded()
    }

    fun getSong(key: String): SongAiReport? = synchronized(lock) { songs[key] }

    fun putSong(report: SongAiReport) {
        synchronized(lock) {
            val existing = songs[report.cacheKey]
            // Never downgrade a cached Gemini report to a fallback report automatically.
            if (existing != null &&
                existing.source == AiReportSource.GEMINI &&
                report.source == AiReportSource.FALLBACK
            ) {
                return@synchronized
            }
            songs[report.cacheKey] = report
            evictIfNeeded()
        }
    }

    fun getArtist(key: String): ArtistAiReport? = synchronized(lock) { artists[key] }

    fun putArtist(report: ArtistAiReport) {
        synchronized(lock) {
            val existing = artists[report.cacheKey]
            if (existing != null &&
                existing.source == AiReportSource.GEMINI &&
                report.source == AiReportSource.FALLBACK
            ) {
                return@synchronized
            }
            artists[report.cacheKey] = report
            evictIfNeeded()
        }
    }

    fun clear() = synchronized(lock) {
        songs.clear()
        artists.clear()
    }

    fun totalCount(): Int = synchronized(lock) { songs.size + artists.size }

    fun restore(snapshot: AiReportCacheSnapshot) = synchronized(lock) {
        songs.clear()
        artists.clear()
        snapshot.songs.entries
            .sortedBy { it.value.generatedAtMs }
            .forEach { (k, v) -> songs[k] = v }
        snapshot.artists.entries
            .sortedBy { it.value.generatedAtMs }
            .forEach { (k, v) -> artists[k] = v }
        evictIfNeeded()
    }

    fun snapshot(): AiReportCacheSnapshot = synchronized(lock) {
        AiReportCacheSnapshot(
            songs = LinkedHashMap(songs),
            artists = LinkedHashMap(artists),
        )
    }

    private fun evictIfNeeded() {
        while (songs.size + artists.size > maxEntries) {
            val oldestSong = songs.entries.firstOrNull()
            val oldestArtist = artists.entries.firstOrNull()
            when {
                oldestSong == null && oldestArtist == null -> break
                oldestSong == null -> artists.remove(oldestArtist!!.key)
                oldestArtist == null -> songs.remove(oldestSong.key)
                oldestSong.value.generatedAtMs <= oldestArtist.value.generatedAtMs -> {
                    songs.remove(oldestSong.key)
                }
                else -> artists.remove(oldestArtist.key)
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 400

        fun songKey(song: Song, languageTag: String): String {
            val lang = normalizeLang(languageTag)
            val id = if (song.localUri == null && song.videoId.isNotBlank()) {
                song.videoId.trim()
            } else {
                "${normalizeKeyPart(song.artist)}|${normalizeKeyPart(song.title)}"
            }
            return "song:$id:$lang"
        }

        fun artistKey(browseId: String, artistName: String, languageTag: String): String {
            val lang = normalizeLang(languageTag)
            val id = browseId.trim().takeIf { it.isNotBlank() }
                ?: normalizeKeyPart(artistName)
            return "artist:$id:$lang"
        }

        private fun normalizeLang(tag: String): String {
            val clean = tag.trim().lowercase(Locale.ROOT).replace('_', '-')
            return clean.ifBlank { "en" }.let {
                if (it.startsWith("zh-")) it else it.substringBefore('-')
            }
        }

        private fun normalizeKeyPart(raw: String): String =
            raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    }
}

/** Disk-persisted singleton wrapper around [AiReportCacheEngine]. */
object AiReportCache {
    private const val TAG = "BitChordAiCache"
    private const val FILE_NAME = "ai_music_reports_v1.json"
    private const val SAVE_DEBOUNCE_MS = 1_200L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var file: File? = null
    private var saveJob: Job? = null

    val engine = AiReportCacheEngine()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun init(context: Context) {
        if (file != null) return
        val target = File(context.applicationContext.filesDir, FILE_NAME)
        file = target
        scope.launch {
            if (!target.exists()) return@launch
            runCatching {
                json.decodeFromString(AiReportCacheSnapshot.serializer(), target.readText())
            }.onSuccess { snap ->
                engine.restore(snap)
                _revision.value++
            }.onFailure { err ->
                Log.w(TAG, "Discarding unreadable AI report cache", err)
                target.delete()
            }
        }
    }

    fun getSong(key: String): SongAiReport? = engine.getSong(key)

    fun putSong(report: SongAiReport) {
        engine.putSong(report)
        _revision.value++
        scheduleSave()
    }

    fun getArtist(key: String): ArtistAiReport? = engine.getArtist(key)

    fun putArtist(report: ArtistAiReport) {
        engine.putArtist(report)
        _revision.value++
        scheduleSave()
    }

    fun clear() {
        engine.clear()
        _revision.value++
        file?.let { target ->
            scope.launch {
                runCatching { if (target.exists()) target.delete() }
            }
        }
    }

    fun totalCount(): Int = engine.totalCount()

    private fun scheduleSave() {
        val target = file ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            runCatching {
                val tmp = File(target.parentFile, "${target.name}.tmp")
                tmp.writeText(json.encodeToString(AiReportCacheSnapshot.serializer(), engine.snapshot()))
                if (!tmp.renameTo(target)) {
                    target.writeText(tmp.readText())
                    tmp.delete()
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist AI report cache", err)
            }
        }
    }
}
