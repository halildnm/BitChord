package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.clipdiscover.ClipDiscoverFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ClipDiscoverFeedTest {

    private fun song(
        id: String,
        title: String,
        artist: String,
        isVideo: Boolean = false,
        isPodcast: Boolean = false,
        localUri: String? = null,
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        isVideo = isVideo,
        isPodcast = isPodcast,
        localUri = localUri,
    )

    @Test
    fun blendBucketsInterleavesRoundRobinAndEnforcesArtistCap() {
        val bucketA = listOf(
            song("aaaaaaaaaa1", "Track A1", "Artist One"),
            song("aaaaaaaaaa2", "Track A2", "Artist One"),
            song("aaaaaaaaaa3", "Track A3", "Artist One"),
            song("aaaaaaaaaa4", "Track A4", "Artist Two"),
        )
        val bucketB = listOf(
            song("bbbbbbbbbb1", "Track B1", "Artist Three"),
            song("bbbbbbbbbb2", "Track B2", "Artist Four"),
        )

        val blended = ClipDiscoverFeed.blendBuckets(
            buckets = listOf(bucketA, bucketB),
            limit = 10,
            maxPerArtist = 2,
        )

        // Round-robin interleaving: A1, B1, A2, B2, (A3 dropped by artist cap), A4
        assertEquals(
            listOf("aaaaaaaaaa1", "bbbbbbbbbb1", "aaaaaaaaaa2", "bbbbbbbbbb2", "aaaaaaaaaa4"),
            blended.map { it.videoId },
        )
    }

    @Test
    fun blendBucketsFiltersVideosPodcastsLocalAndDuplicatesBySignature() {
        val bucket = listOf(
            song("video123456", "Video Song", "Artist V", isVideo = true),
            song("podcast1234", "Episode 1", "Host", isPodcast = true),
            song("local123456", "Local File", "Artist L", localUri = "content://media/1"),
            song("shortid", "Short Id", "Artist S"),
            song("track000001", "Midnight City (Remastered)", "M83"),
            song("track000002", "Midnight City", "M83, Someone Else"),
            song("track000003", "Already Excluded", "Artist X"),
            song("track000004", "Keep Me", "Artist Y"),
        )

        val result = ClipDiscoverFeed.blendBuckets(
            buckets = listOf(bucket),
            excludeVideoIds = setOf("track000003"),
            limit = 10,
            maxPerArtist = 2,
        )

        // Only first "Midnight City" and "Keep Me" survive.
        assertEquals(listOf("track000001", "track000004"), result.map { it.videoId })
    }

    @Test
    fun pickPlaylistSeedsLeadsWithNewestAndSkipsUnplayable() {
        val playlist = listOf(
            song("local000001", "Local", "A", localUri = "file:///a.mp3"),
            song("yt000000001", "Old 1", "A"),
            song("yt000000002", "Old 2", "B"),
            song("yt000000003", "Old 3", "C"),
            song("yt000000004", "Old 4", "D"),
            song("yt000000005", "Old 5", "E"),
            song("yt000000006", "Newest", "F"),
        )

        val seeds = ClipDiscoverFeed.pickPlaylistSeeds(playlist, maxSeeds = 4, random = Random(42))

        assertEquals(4, seeds.size)
        assertEquals("yt000000006", seeds.first().videoId)
        assertTrue(seeds.none { it.localUri != null })
        assertEquals(seeds.size, seeds.map { it.videoId }.distinct().size)
    }
}
