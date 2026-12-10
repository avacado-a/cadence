package com.cadence.music.network.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {
    @Test
    fun parsesStandardLineSyncedLrcAndFindsActiveLine() {
        val lrc = """
            [00:10.50]First line
            [00:15.00]Second line
            [00:22.25]Third line
        """.trimIndent()

        val parsed = LrcParser.parse("vid1", "LRCLIB", lrc)
        assertFalse(parsed.isWordSynced)
        assertEquals(3, parsed.lines.size)
        assertEquals(10_500L, parsed.lines[0].startTimeMs)
        assertEquals(15_000L, parsed.lines[0].endTimeMs)
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 12_000L, 0L))
        assertEquals(1, LrcParser.findActiveLineIndex(parsed.lines, 15_500L, 0L))
        assertEquals(2, LrcParser.findActiveLineIndex(parsed.lines, 21_500L, 1_000L))
    }

    @Test
    fun parsesEnhancedWordSyncedLrc() {
        val lrc = "[01:02.00]<01:02.00>Hello <01:02.50>world <01:03.20>now"
        val parsed = LrcParser.parse("vid2", "KuGou", lrc)
        assertTrue(parsed.isWordSynced)
        assertEquals(1, parsed.lines.size)
        assertEquals(3, parsed.lines[0].words.size)
        assertEquals("Hello ", parsed.lines[0].words[0].text)
        assertEquals(62_500L, parsed.lines[0].words[1].startTimeMs)
    }
}
