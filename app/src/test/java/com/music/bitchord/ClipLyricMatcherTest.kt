package com.music.bitchord

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.clipdiscover.ClipLyricMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClipLyricMatcherTest {

    private val sampleLines = listOf(
        LyricLine(timeMs = 10_000L, text = "First line of the chorus"),
        LyricLine(timeMs = 14_000L, text = ""),
        LyricLine(timeMs = 15_000L, text = "Second line with a hook"),
        LyricLine(timeMs = 20_000L, text = "Final line before drop"),
    )

    @Test
    fun snippetAtReturnsActiveAndUpcomingLinesSkippingGaps() {
        val mid = ClipLyricMatcher.snippetAt(sampleLines, 11_500L)
        assertNotNull(mid)
        assertEquals("First line of the chorus", mid!!.currentLine)
        assertEquals("Second line with a hook", mid.nextLine)

        val end = ClipLyricMatcher.snippetAt(sampleLines, 21_000L)
        assertNotNull(end)
        assertEquals("Final line before drop", end!!.currentLine)
        assertNull(end.nextLine)
    }

    @Test
    fun snippetAtPreviewsFirstLineWithinIntroWindowAndReturnsNullFarBefore() {
        assertNull(ClipLyricMatcher.snippetAt(sampleLines, 2_000L))

        val approaching = ClipLyricMatcher.snippetAt(sampleLines, 7_500L)
        assertNotNull(approaching)
        assertEquals("First line of the chorus", approaching!!.currentLine)
        assertEquals("Second line with a hook", approaching.nextLine)
    }

    @Test
    fun snippetAtReturnsNullForEmptyOrUntimedLines() {
        assertNull(ClipLyricMatcher.snippetAt(emptyList(), 15_000L))
        assertNull(ClipLyricMatcher.snippetAt(listOf(LyricLine(-1L, "Unsynced")), 15_000L))
    }
}
