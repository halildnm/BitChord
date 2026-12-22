package com.music.bitchord

import com.music.bitchord.data.bookmarks.TrackBookmarksEngine
import com.music.bitchord.data.bookmarks.TrackBookmarksStore
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.playlist.CamelotKey
import com.music.bitchord.data.playlist.DjFlowMode
import com.music.bitchord.data.playlist.DuplicateReason
import com.music.bitchord.data.playlist.MissingLinkGap
import com.music.bitchord.data.playlist.PlaylistCurator
import com.music.bitchord.data.playlist.SmartPlaylistEngine
import com.music.bitchord.data.playlist.SmartPlaylistKind
import com.music.bitchord.data.stats.RankedSong
import com.music.bitchord.data.taste.TasteProfileSnapshot
import com.music.bitchord.data.taste.TimeSlot
import com.music.bitchord.data.taste.TrackTasteRecord
import com.music.bitchord.playback.SleepTimer
import com.music.bitchord.playback.smart.EnergySample
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.ui.player.HighlightShareBuilder
import com.music.bitchord.ui.player.SHARE_CARD_CHAR_BUDGET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistCuratorAndSmartFeaturesTest {

    private fun song(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        albumId: String? = "alb_$id",
        isVideo: Boolean = false,
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        albumId = albumId,
        isVideo = isVideo,
        setVideoId = "set_$id",
    )

    private fun analysis(id: String, bpm: Double, energy: Double, key: String) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = id,
        duration = 200.0,
        bpm = bpm,
        key = key,
        energyCurve = listOf(EnergySample(10.0, energy)),
        lowEnergyCurve = listOf(EnergySample(10.0, energy * 0.7)),
        vocalProbability = 0.6,
    )

    // ── P1: Camelot Wheel & DJ Flow Ordering ─────────────────────────────────

    @Test
    fun camelotKeyParsesMusicalAndWheelFormatsAndComputesHarmonicDistance() {
        val aMin = CamelotKey.parse("A minor")
        val cMaj = CamelotKey.parse("C major")
        val eMin = CamelotKey.parse("Em")
        val bMaj = CamelotKey.parse("1B")
        val eMaj = CamelotKey.parse("12B")

        assertEquals(CamelotKey(8, 'A'), aMin)
        assertEquals(CamelotKey(8, 'B'), cMaj)
        assertEquals(CamelotKey(9, 'A'), eMin)
        assertNotNull(bMaj)
        assertNotNull(eMaj)

        assertEquals(0, aMin!!.distanceTo(CamelotKey(8, 'A')))
        assertEquals(1, aMin.distanceTo(cMaj!!)) // Relative major/minor
        assertEquals(1, aMin.distanceTo(eMin!!)) // Adjacent step
        assertEquals(1, bMaj!!.distanceTo(eMaj!!)) // Circular 1B <-> 12B wrap
    }

    @Test
    fun djFlowSortsRisingTempoWarmupArcAndHarmonicPath() {
        val slow = song("s1")
        val mid = song("s2")
        val fast = song("s3")
        val peak = song("s4")
        val map = mapOf(
            "s1" to analysis("s1", bpm = 92.0, energy = 0.30, key = "8A"),
            "s2" to analysis("s2", bpm = 114.0, energy = 0.58, key = "9A"),
            "s3" to analysis("s3", bpm = 128.0, energy = 0.78, key = "9B"),
            "s4" to analysis("s4", bpm = 142.0, energy = 0.96, key = "10B"),
        )

        val rising = PlaylistCurator.orderForDjFlow(listOf(peak, slow, fast, mid), DjFlowMode.RISING_TEMPO, map::get)
        assertEquals(listOf("s1", "s2", "s3", "s4"), rising.ordered.map { it.videoId })

        val arc = PlaylistCurator.orderForDjFlow(listOf(peak, slow, fast, mid), DjFlowMode.WARMUP_PEAK_COOLDOWN, map::get)
        // Highest intensity track sits near the peak (~65% position), not index 0.
        assertTrue(arc.ordered.indexOfFirst { it.videoId == "s4" } in 1..2)
        assertEquals("s1", arc.ordered.first().videoId)

        val harmonic = PlaylistCurator.orderForDjFlow(listOf(peak, slow, fast, mid), DjFlowMode.HARMONIC_CAMELOT, map::get)
        assertEquals(3, harmonic.harmonicTransitions)
    }

    // ── P3: Playlist Health Cleaner ──────────────────────────────────────────

    @Test
    fun healthScannerDetectsExactDuplicatesTitleMatchesAndBrokenRows() {
        val official = song("v1", title = "Blinding Lights", artist = "The Weeknd", albumId = "alb1", isVideo = false)
        val videoDup = song("v2", title = "Blinding Lights (Official Video)", artist = "The Weeknd", albumId = null, isVideo = true)
        val exactDup = song("v1", title = "Blinding Lights", artist = "The Weeknd")
        val broken = song("v3", title = "[Deleted video]", artist = "")

        val report = PlaylistCurator.scanLocalHealth(listOf(videoDup, official, exactDup, broken))
        assertEquals(2, report.duplicates.size)
        assertEquals(1, report.brokenEntries.size)
        assertEquals("v3", report.brokenEntries.first().song.videoId)

        val titleDup = report.duplicates.first { it.reason == DuplicateReason.SAME_TITLE_ARTIST }
        assertEquals("v1", titleDup.kept.videoId)
        assertEquals("v2", titleDup.duplicate.videoId)
        assertTrue(PlaylistCurator.looksLikeVideoUpload(videoDup))
        assertFalse(PlaylistCurator.looksLikeVideoUpload(official))
    }

    // ── P4: Missing Link Diagnosis ───────────────────────────────────────────

    @Test
    fun missingLinkDiagnosesMidTempoGapAndArtistConcentration() {
        val concentrated = (1..6).map { song("c$it", artist = "Same Artist") }
        val varietyDiag = PlaylistCurator.analyzeMissingLink(concentrated, { null }, { emptyList() })
        assertEquals(MissingLinkGap.ARTIST_VARIETY, varietyDiag.gap)

        val polarized = listOf(song("p1"), song("p2"), song("p3"), song("p4"))
        val pMap = mapOf(
            "p1" to analysis("p1", bpm = 85.0, energy = 0.35, key = "5A"),
            "p2" to analysis("p2", bpm = 88.0, energy = 0.40, key = "6A"),
            "p3" to analysis("p3", bpm = 140.0, energy = 0.90, key = "7A"),
            "p4" to analysis("p4", bpm = 144.0, energy = 0.92, key = "8A"),
        )
        val midDiag = PlaylistCurator.analyzeMissingLink(polarized, pMap::get, { listOf("pop") })
        assertEquals(MissingLinkGap.MID_TEMPO_BRIDGE, midDiag.gap)
    }

    // ── P2: Dynamic Smart Playlists ──────────────────────────────────────────

    @Test
    fun smartPlaylistsSeparateNeverSkippedForgottenGemsNightAndMorning() {
        val now = 1_800_000_000_000L
        val faithful = song("n1", artist = "Calm Artist")
        val skipped = song("n2", artist = "Skipped Artist")
        val forgotten = song("f1", artist = "Old Favorite")
        val upbeat = song("m1", artist = "Morning Runner")

        val month = listOf(
            RankedSong(faithful, ms = 600_000L, plays = 4),
            RankedSong(skipped, ms = 120_000L, plays = 1),
            RankedSong(upbeat, ms = 480_000L, plays = 3),
        )
        val allTime = month + listOf(
            RankedSong(forgotten, ms = 3_600_000L, plays = 25),
        )
        val snap = TasteProfileSnapshot(
            trackRecords = mapOf(
                "n1" to TrackTasteRecord("n1", faithful.title, faithful.artist, completions = 5, quickSkips = 0, positives = 5, slotHits = mapOf(TimeSlot.NIGHT to 4), lastInteractedMs = now - 10_000L),
                "n2" to TrackTasteRecord("n2", skipped.title, skipped.artist, completions = 0, quickSkips = 4, positives = 0, lastInteractedMs = now - 10_000L),
                "m1" to TrackTasteRecord("m1", upbeat.title, upbeat.artist, completions = 3, quickSkips = 0, positives = 3, slotHits = mapOf(TimeSlot.MORNING to 4), lastInteractedMs = now - 10_000L),
            ),
        )
        val analyses = mapOf(
            "n1" to analysis("n1", bpm = 86.0, energy = 0.30, key = "8A"),
            "m1" to analysis("m1", bpm = 136.0, energy = 0.90, key = "10B"),
        )

        val lists = SmartPlaylistEngine.buildAll(month, allTime, snap, analyses::get, nowMs = now)
        val byKind = lists.associateBy { it.kind }

        val neverSkippedIds = byKind[SmartPlaylistKind.NEVER_SKIPPED]!!.songs.map { it.videoId }
        assertTrue("n1" in neverSkippedIds)
        assertFalse("n2" in neverSkippedIds)

        val forgottenIds = byKind[SmartPlaylistKind.FORGOTTEN_GEMS]!!.songs.map { it.videoId }
        assertEquals("f1", forgottenIds.first())

        val nightIds = byKind[SmartPlaylistKind.NIGHT_MODE]!!.songs.map { it.videoId }
        assertEquals("n1", nightIds.first())

        val morningIds = byKind[SmartPlaylistKind.MORNING_ENERGY]!!.songs.map { it.videoId }
        assertEquals("m1", morningIds.first())
    }

    // ── D3: Track Bookmarks & D2: Highlight Video Share ──────────────────────

    @Test
    fun trackBookmarksSortDeduplicateNearTimestampsAndFormatCleanly() {
        val engine = TrackBookmarksEngine()
        val track = song("b1", title = "Drop Track", artist = "DJ")

        engine.add(track, timestampMs = 74_000L, note = "Drop!", id = "id1")
        engine.add(track, timestampMs = 20_000L, note = "Intro", id = "id2")
        // Within 1.5s updates note in place instead of creating a duplicate bookmark.
        engine.add(track, timestampMs = 74_800L, note = "Huge Drop!", id = "id3")

        val saved = engine.forTrack("b1")
        assertEquals(2, saved.size)
        assertEquals("Intro", saved[0].note)
        assertEquals("Huge Drop!", saved[1].note)
        assertEquals("1:14", TrackBookmarksStore.formatTimestamp(74_000L))

        assertTrue(engine.remove("b1", saved[0].id))
        assertEquals(1, engine.forTrack("b1").size)
    }

    @Test
    fun highlightShareBuilderSlices15sSyncedWindowAndProvidesInstrumentalFallback() {
        val track = song("h1", title = "Chorus Hit", artist = "Singer")
        val lyrics = listOf(
            LyricLine(5_000L, "Early verse"),
            LyricLine(40_000L, "Chorus line one"),
            LyricLine(44_000L, "Chorus line two"),
            LyricLine(48_000L, "Chorus line three"),
            LyricLine(52_000L, "Chorus line four"),
            LyricLine(65_000L, "Late outro"),
        )

        val picked = HighlightShareBuilder.buildLines(track, lyrics, startMs = 40_000L, windowMs = 15_000L)
        assertEquals(4, picked.size)
        assertEquals("Chorus line one", picked.first().text)
        assertTrue(picked.sumOf { it.text.length } <= SHARE_CARD_CHAR_BUDGET)
        assertEquals(40_000L, picked.first().startMs)
        assertEquals(55_000L, picked.last().endMs)

        // Instrumental fallback still carries the exact 15s audio timing window.
        val fallback = HighlightShareBuilder.buildLines(track, emptyList(), startMs = 30_000L, windowMs = 15_000L)
        assertEquals(1, fallback.size)
        assertEquals(30_000L, fallback.first().startMs)
        assertEquals(45_000L, fallback.first().endMs)
    }

    // ── D4: Smart Sleep Timer ────────────────────────────────────────────────

    @Test
    fun smartSleepTimerFinishesNormalSongsButStopsLongPodcasts() {
        assertTrue(SleepTimer.shouldFinishCurrentTrack(finishTrackEnabled = true, trackRemainingMs = 45_000L))
        assertFalse(SleepTimer.shouldFinishCurrentTrack(finishTrackEnabled = false, trackRemainingMs = 45_000L))
        assertFalse(SleepTimer.shouldFinishCurrentTrack(finishTrackEnabled = true, trackRemainingMs = 500L))
        assertFalse(SleepTimer.shouldFinishCurrentTrack(finishTrackEnabled = true, trackRemainingMs = 30L * 60_000L))
    }
}
