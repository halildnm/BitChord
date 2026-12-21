package com.music.bitchord

import com.music.bitchord.ui.clipdiscover.ClipWindowMath
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipWindowMathTest {

    @Test
    fun clampWindowKeepsMidTrackHighlightUntouched() {
        val window = ClipWindowMath.clampWindow(
            requestedStartMs = 54_000L,
            trackDurationMs = 210_000L,
            clipLengthMs = 20_000L,
        )
        assertEquals(54_000L, window.startMs)
        assertEquals(20_000L, window.durationMs)
        assertEquals(74_000L, window.endMs)
    }

    @Test
    fun clampWindowPullsBackNearEndOfTrack() {
        val window = ClipWindowMath.clampWindow(
            requestedStartMs = 195_000L,
            trackDurationMs = 200_000L,
            clipLengthMs = 20_000L,
        )
        assertEquals(180_000L, window.startMs)
        assertEquals(20_000L, window.durationMs)
    }

    @Test
    fun clampWindowHandlesShortTracksAndUnknownDuration() {
        val shortTrack = ClipWindowMath.clampWindow(
            requestedStartMs = 5_000L,
            trackDurationMs = 14_000L,
            clipLengthMs = 20_000L,
        )
        assertEquals(0L, shortTrack.startMs)
        assertEquals(14_000L, shortTrack.durationMs)

        val unknownDuration = ClipWindowMath.clampWindow(
            requestedStartMs = 45_000L,
            trackDurationMs = 0L,
            clipLengthMs = 20_000L,
        )
        assertEquals(45_000L, unknownDuration.startMs)
        assertEquals(20_000L, unknownDuration.durationMs)
    }

    @Test
    fun startForFractionMapsAcrossTrackAndClampsAtEnd() {
        assertEquals(0L, ClipWindowMath.startForFraction(0f, 200_000L, 20_000L))
        assertEquals(100_000L, ClipWindowMath.startForFraction(0.5f, 200_000L, 20_000L))
        assertEquals(180_000L, ClipWindowMath.startForFraction(1f, 200_000L, 20_000L))
        assertEquals(0L, ClipWindowMath.startForFraction(0.5f, 0L, 20_000L))
    }
}
