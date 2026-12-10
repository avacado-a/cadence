package com.cadence.music.network.lyrics

import com.cadence.music.data.model.LyricLine
import com.cadence.music.data.model.LyricWord
import com.cadence.music.data.model.SyncedLyrics

object LrcParser {
    private val lineTimeRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val wordTimeRegex = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>([^<]*)""")

    fun parse(
        trackId: String,
        source: String,
        lrcText: String,
        offsetMs: Long = 0L,
    ): SyncedLyrics {
        val rawLines = lrcText.lines()
        val parsed = mutableListOf<LyricLine>()
        var hasWordSync = false

        for (raw in rawLines) {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) continue
            val timeMatches = lineTimeRegex.findAll(trimmed).toList()
            if (timeMatches.isEmpty()) continue

            val afterTags = trimmed.substring(timeMatches.last().range.last + 1).trim()
            val wordMatches = wordTimeRegex.findAll(afterTags).toList()

            val words = mutableListOf<LyricWord>()
            val cleanText: String
            if (wordMatches.isNotEmpty()) {
                hasWordSync = true
                val sb = StringBuilder()
                wordMatches.forEachIndexed { idx, m ->
                    val startMs = parseTimestamp(m.groupValues[1], m.groupValues[2], m.groupValues[3])
                    val nextStartMs = wordMatches.getOrNull(idx + 1)?.let {
                        parseTimestamp(it.groupValues[1], it.groupValues[2], it.groupValues[3])
                    } ?: (startMs + 600L)
                    val wordText = m.groupValues[4]
                    if (wordText.isNotEmpty()) {
                        words += LyricWord(startTimeMs = startMs, endTimeMs = nextStartMs, text = wordText)
                        sb.append(wordText)
                    }
                }
                cleanText = sb.toString().trim()
            } else {
                cleanText = afterTags
            }

            if (cleanText.isBlank()) continue
            for (match in timeMatches) {
                val startMs = parseTimestamp(match.groupValues[1], match.groupValues[2], match.groupValues[3])
                parsed += LyricLine(
                    startTimeMs = startMs,
                    endTimeMs = startMs + 4000L,
                    text = cleanText,
                    words = words,
                )
            }
        }

        val sorted = parsed.sortedBy { it.startTimeMs }.mapIndexed { idx, line ->
            val nextStart = parsed.sortedBy { it.startTimeMs }.getOrNull(idx + 1)?.startTimeMs
            val computedEnd = if (nextStart != null && nextStart > line.startTimeMs) {
                nextStart
            } else {
                line.startTimeMs + 5000L
            }
            line.copy(endTimeMs = computedEnd)
        }

        return SyncedLyrics(
            trackId = trackId,
            source = source,
            isWordSynced = hasWordSync,
            lines = sorted,
            plainLyrics = if (sorted.isEmpty()) lrcText else null,
            offsetMs = offsetMs,
        )
    }

    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long, offsetMs: Long): Int {
        if (lines.isEmpty()) return -1
        val adjusted = positionMs + offsetMs
        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startTimeMs <= adjusted) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private fun parseTimestamp(minStr: String, secStr: String, fracStr: String): Long {
        val min = minStr.toLongOrNull() ?: 0L
        val sec = secStr.toLongOrNull() ?: 0L
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1_000L + ms
    }
}
