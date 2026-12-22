package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.taste.BanditArm
import com.music.bitchord.data.taste.CandidateSource
import com.music.bitchord.data.taste.DiscoveryCandidate
import com.music.bitchord.data.taste.DiscoveryMode
import com.music.bitchord.data.taste.DiscoverySources
import com.music.bitchord.data.taste.PlaylistDnaBuilder
import com.music.bitchord.data.taste.RecommendationReason
import com.music.bitchord.data.taste.SessionTasteState
import com.music.bitchord.data.taste.TasteBrainEngine
import com.music.bitchord.data.taste.TasteRanker
import com.music.bitchord.data.taste.TasteSignal
import com.music.bitchord.data.taste.TimeSlot
import com.music.bitchord.playback.smart.EnergySample
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.ui.replay.year.BestPart
import com.music.bitchord.ui.replay.year.Heatmap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TasteBrainTest {

    private fun song(id: String, title: String, artist: String) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
    )

    private fun analysis(
        id: String,
        bpm: Double,
        energy: Double,
        lowEnergy: Double = energy * 0.8,
        vocal: Double = 0.6,
        key: String = "A minor",
    ) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = id,
        duration = 200.0,
        bpm = bpm,
        key = key,
        vocalProbability = vocal,
        energyCurve = listOf(EnergySample(10.0, energy), EnergySample(60.0, energy)),
        lowEnergyCurve = listOf(EnergySample(10.0, lowEnergy), EnergySample(60.0, lowEnergy)),
    )

    @Test
    fun a1_implicitSignalsDecayAndSuppression() {
        val engine = TasteBrainEngine()
        val now = 1_750_000_000_000L
        val liked = song("track000001", "Starlight", "Muse")
        val skipped = song("track000002", "Skip Me", "Boring Band")
        val muted = song("track000003", "Nope", "Blocked Artist")
        val mutedOther = song("track000004", "Another Track", "Blocked Artist, Feat")

        engine.recordSignal(liked, TasteSignal.ADD_TO_PLAYLIST, genres = listOf("alt rock"), nowMs = now)
        engine.recordSignal(skipped, TasteSignal.PREVIEW_QUICK_SKIP, genres = listOf("country"), nowMs = now)
        engine.recordSignal(skipped, TasteSignal.DISMISS_TRACK, nowMs = now)
        engine.recordSignal(muted, TasteSignal.MUTE_ARTIST, nowMs = now)

        assertTrue(engine.artistScore("Muse", nowMs = now) > 8.0)
        assertTrue(engine.artistScore("Boring Band", nowMs = now) < -10.0)
        assertTrue(engine.isSuppressed(skipped, nowMs = now))
        assertTrue(engine.isSuppressed(muted, nowMs = now))
        assertTrue(engine.isSuppressed(mutedOther, nowMs = now))
        assertFalse(engine.isSuppressed(liked, nowMs = now))

        // Verify weekly exponential decay: 4 weeks later score is lower than at `now`.
        val fourWeeksLater = now + 28L * 24 * 3600 * 1000
        assertTrue(engine.artistScore("Muse", nowMs = fourWeeksLater) < engine.artistScore("Muse", nowMs = now))
    }

    @Test
    fun a2_playlistDnaMatchesAcousticAndGenreProfileAndHandlesHalfDoubleBpm() {
        val gymSongs = listOf(
            song("gym00000001", "Run Fast", "DJ Pulse"),
            song("gym00000002", "Sprint", "Electro Kid"),
            song("gym00000003", "Power Up", "DJ Pulse"),
        )
        val chillSongs = listOf(
            song("chl00000001", "Rainy Window", "Soft Acoustic"),
            song("chl00000002", "Quiet Tea", "Indie Folk"),
        )
        val analyses = mapOf(
            "gym00000001" to analysis("gym00000001", bpm = 128.0, energy = 0.90, vocal = 0.4, key = "F minor"),
            "gym00000002" to analysis("gym00000002", bpm = 132.0, energy = 0.88, vocal = 0.35, key = "F minor"),
            "gym00000003" to analysis("gym00000003", bpm = 126.0, energy = 0.92, vocal = 0.45, key = "C minor"),
            "chl00000001" to analysis("chl00000001", bpm = 76.0, energy = 0.22, vocal = 0.8, key = "G major"),
            "chl00000002" to analysis("chl00000002", bpm = 80.0, energy = 0.25, vocal = 0.85, key = "D major"),
        )
        val genres = mapOf(
            "DJ Pulse" to listOf("electronic", "house"),
            "Electro Kid" to listOf("electronic", "edm"),
            "Soft Acoustic" to listOf("acoustic", "indie folk"),
            "Indie Folk" to listOf("indie folk"),
        )

        val gymDna = PlaylistDnaBuilder.build("pl_gym", "Gym", gymSongs, { genres[it].orEmpty() }, { analyses[it] })
        val chillDna = PlaylistDnaBuilder.build("pl_chill", "Chill", chillSongs, { genres[it].orEmpty() }, { analyses[it] })

        val candidate = song("cand0000001", "Nightclub Drop", "New DJ")
        val candAnalysis = analysis("cand0000001", bpm = 130.0, energy = 0.89, vocal = 0.4, key = "F minor")
        val gymFit = PlaylistDnaBuilder.compatibilityScore(candidate, listOf("electronic", "house"), candAnalysis, gymDna)
        val chillFit = PlaylistDnaBuilder.compatibilityScore(candidate, listOf("electronic", "house"), candAnalysis, chillDna)

        assertTrue("Expected Gym fit ($gymFit) > Chill fit ($chillFit)", gymFit > chillFit + 0.25)

        val best = PlaylistDnaBuilder.bestMatchingPlaylist(
            song = candidate,
            songGenres = listOf("electronic", "house"),
            songAnalysis = candAnalysis,
            dnas = listOf(gymDna, chillDna),
        )
        assertNotNull(best)
        assertEquals("pl_gym", best!!.playlistId)

        // Half-time BPM (65 BPM vs 130 BPM) should still score high BPM similarity.
        assertTrue(PlaylistDnaBuilder.bpmSimilarity(65.0, 130.0, 12.0) > 0.95)
    }

    @Test
    fun a3_deezerJsonParsingAndMultiSourceConsensusBoost() {
        val json = Json { ignoreUnknownKeys = true }
        val artistJson = json.parseToJsonElement(
            """{"data":[{"id":123,"name":"Daft Punk"},{"id":999,"name":"Daft Tribute"}]}""",
        ).jsonObject
        assertEquals(123L, DiscoverySources.pickDeezerArtistId(artistJson, "Daft Punk"))

        val topJson = json.parseToJsonElement(
            """{"data":[{"title_short":"Instant Crush","artist":{"name":"Daft Punk"}}]}""",
        ).jsonObject
        assertEquals(listOf("Instant Crush" to "Daft Punk"), DiscoverySources.parseDeezerTopTracks(topJson))

        // Multi-source consensus: track recommended by TWO independent sources outranks single-source track.
        val engine = TasteBrainEngine()
        val consensusSong = song("cons0000001", "Consensus Hit", "Artist Alpha")
        val singleSong = song("sing0000002", "Single Source", "Artist Beta")
        val ranked = TasteRanker.rank(
            candidates = listOf(
                DiscoveryCandidate(singleSong, CandidateSource.YTM_RADIO, sourceRank = 0),
                DiscoveryCandidate(consensusSong, CandidateSource.YTM_RADIO, sourceRank = 1),
                DiscoveryCandidate(consensusSong, CandidateSource.DEEZER_RELATED, seedLabel = "Seed", sourceRank = 2),
            ),
            engine = engine,
            session = SessionTasteState(),
            mode = DiscoveryMode.BALANCED,
            random = Random(7),
        )
        assertEquals("cons0000001", ranked.first().song.videoId)
    }

    @Test
    fun a4_heatmapHookinessScoresSharpChorusSpikeOverFlatCurve() {
        val flat = Heatmap(segmentMs = 2_000L, intensity = List(100) { 0.30f })
        val spiky = Heatmap(
            segmentMs = 2_000L,
            intensity = List(100) { i ->
                when (i) {
                    in 0..2 -> 0.50f // normal playhead opening
                    in 35..44 -> 0.95f // unmistakable chorus peak
                    else -> 0.22f
                }
            },
        )
        assertEquals(0f, BestPart.hookiness(flat, 200_000L), 0.001f)
        assertTrue(BestPart.hookiness(spiky, 200_000L) > 0.70f)
    }

    @Test
    fun a5_sessionRerankTailFreezesHeadPurgesDismissedAndElevatesCurrentVibe() {
        val engine = TasteBrainEngine()
        val session = SessionTasteState()
        val playing = song("play0000001", "Current Song", "Synth Hero")
        val dismissed = song("dism0000002", "Bad Fit", "Country Guy")
        val neutral = song("neut0000003", "Neutral Track", "Pop Singer")
        val matchingVibe = song("vibe0000004", "Neon Drive", "Synth Ally")

        val genreMap = mapOf(
            "Synth Hero" to listOf("synthwave", "electronic"),
            "Synth Ally" to listOf("synthwave", "electronic"),
            "Country Guy" to listOf("country"),
            "Pop Singer" to listOf("pop"),
        )

        val initial = TasteRanker.rank(
            candidates = listOf(
                DiscoveryCandidate(playing, CandidateSource.YTM_MIX, sourceRank = 0),
                DiscoveryCandidate(dismissed, CandidateSource.YTM_MIX, sourceRank = 1),
                DiscoveryCandidate(neutral, CandidateSource.YTM_MIX, sourceRank = 2),
                DiscoveryCandidate(matchingVibe, CandidateSource.YTM_MIX, sourceRank = 8),
            ),
            engine = engine,
            session = session,
            mode = DiscoveryMode.BALANCED,
            genresOf = { genreMap[it].orEmpty() },
            random = Random(1),
        )

        // User adds the Synthwave song & dismisses the Country track mid-session!
        engine.recordSignal(playing, TasteSignal.ADD_TO_PLAYLIST, genres = genreMap["Synth Hero"]!!)
        session.record(playing, TasteSignal.ADD_TO_PLAYLIST, genres = genreMap["Synth Hero"]!!)
        engine.recordSignal(dismissed, TasteSignal.DISMISS_TRACK, genres = genreMap["Country Guy"]!!)
        session.record(dismissed, TasteSignal.DISMISS_TRACK, genres = genreMap["Country Guy"]!!)

        val anchorIdx = initial.indexOfFirst { it.song.videoId == playing.videoId }
        val reranked = TasteRanker.rerankTail(
            current = initial,
            anchorIndex = anchorIdx,
            engine = engine,
            session = session,
            mode = DiscoveryMode.BALANCED,
            genresOf = { genreMap[it].orEmpty() },
        )

        assertTrue(reranked.none { it.song.videoId == dismissed.videoId })
        assertEquals(playing.videoId, reranked[anchorIdx].song.videoId)
        val tail = reranked.drop(anchorIdx + 1)
        assertEquals("vibe0000004", tail.first().song.videoId)
        assertEquals(RecommendationReason.SessionAdapted, tail.first().reason)
    }

    @Test
    fun a6_circadianTimeSlotBoostsMatchingHourTaste() {
        assertEquals(TimeSlot.MORNING, TimeSlot.forHour(8))
        assertEquals(TimeSlot.DAY, TimeSlot.forHour(14))
        assertEquals(TimeSlot.EVENING, TimeSlot.forHour(20))
        assertEquals(TimeSlot.NIGHT, TimeSlot.forHour(2))

        val engine = TasteBrainEngine()
        val now = 1_750_000_000_000L
        val nightSong = song("nite0000001", "Midnight Fog", "Night Owl")
        val morningSong = song("morn0000002", "Sunny Run", "Morning Bird")

        repeat(3) {
            engine.recordSignal(nightSong, TasteSignal.ADD_TO_PLAYLIST, nowMs = now, hourOfDay = 1)
            engine.recordSignal(morningSong, TasteSignal.ADD_TO_PLAYLIST, nowMs = now, hourOfDay = 8)
        }

        val rankedAtNight = TasteRanker.rank(
            candidates = listOf(
                DiscoveryCandidate(song("nite0000009", "Late Echo", "Night Owl"), CandidateSource.YTM_RADIO, sourceRank = 2),
                DiscoveryCandidate(song("morn0000009", "Early Light", "Morning Bird"), CandidateSource.YTM_RADIO, sourceRank = 2),
            ),
            engine = engine,
            session = SessionTasteState(),
            mode = DiscoveryMode.PRECISE,
            nowMs = now,
            hourOfDay = 2,
            random = Random(3),
        )
        assertEquals("nite0000009", rankedAtNight.first().song.videoId)

        val rankedAtMorning = TasteRanker.rank(
            candidates = listOf(
                DiscoveryCandidate(song("nite0000009", "Late Echo", "Night Owl"), CandidateSource.YTM_RADIO, sourceRank = 2),
                DiscoveryCandidate(song("morn0000009", "Early Light", "Morning Bird"), CandidateSource.YTM_RADIO, sourceRank = 2),
            ),
            engine = engine,
            session = SessionTasteState(),
            mode = DiscoveryMode.PRECISE,
            nowMs = now,
            hourOfDay = 8,
            random = Random(3),
        )
        assertEquals("morn0000009", rankedAtMorning.first().song.videoId)
    }

    @Test
    fun a7_a8_banditLearnsConversionAndExplainsReasons() {
        val engine = TasteBrainEngine()
        val now = 1_750_000_000_000L
        repeat(8) {
            engine.recordSignal(
                song("dz00000000$it", "Gem $it", "Artist $it"),
                TasteSignal.ADD_TO_PLAYLIST,
                source = CandidateSource.DEEZER_RELATED,
                nowMs = now,
            )
            engine.recordSignal(
                song("tr00000000$it", "Trend $it", "Trendy $it"),
                TasteSignal.DISMISS_TRACK,
                source = CandidateSource.TRENDING,
                nowMs = now,
            )
        }
        assertTrue(
            engine.banditArm(CandidateSource.DEEZER_RELATED).mean() >
                engine.banditArm(CandidateSource.TRENDING).mean() + 0.35,
        )

        val arm = BanditArm(alpha = 12.0, beta = 3.0)
        val samples = List(30) { arm.sample(Random(it)) }
        assertTrue(samples.all { it in 0.0..1.0 })
        assertTrue(samples.average() > 0.65)

        val hookTrack = song("hook0000001", "Hook Monster", "Newcomer")
        val ranked = TasteRanker.rank(
            candidates = listOf(DiscoveryCandidate(hookTrack, CandidateSource.YTM_RADIO)),
            engine = TasteBrainEngine(),
            session = SessionTasteState(),
            mode = DiscoveryMode.BALANCED,
            hookinessOf = { 0.85f },
            random = Random(5),
        )
        assertEquals(RecommendationReason.StrongHook, ranked.first().reason)
    }
}
