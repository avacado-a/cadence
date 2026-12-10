package com.cadence.music.data.model

import kotlinx.serialization.Serializable

@Serializable
data class LyricWord(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String,
)

@Serializable
data class LyricLine(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val romanizedText: String? = null,
    val translatedText: String? = null,
)

@Serializable
data class SyncedLyrics(
    val trackId: String,
    val source: String,
    val isWordSynced: Boolean = false,
    val lines: List<LyricLine> = emptyList(),
    val plainLyrics: String? = null,
    val offsetMs: Long = 0L,
) {
    val isSynced: Boolean get() = lines.isNotEmpty()
}
