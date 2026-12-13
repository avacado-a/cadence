package com.cadence.music.network.lyrics

import android.net.Uri
import com.cadence.music.data.db.LyricsCacheEntity
import com.cadence.music.data.db.LyricsDao
import com.cadence.music.data.model.LyricLine
import com.cadence.music.data.model.LyricWord
import com.cadence.music.data.model.SyncedLyrics
import com.cadence.music.data.model.Track
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.network.ytm.YtmParsers.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

class LyricsRepository(
    private val httpClient: OkHttpClient,
    private val lyricsDao: LyricsDao,
    private val ytmClient: YtmClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getLyrics(track: Track, lyricsBrowseId: String? = null, forceRefresh: Boolean = false): SyncedLyrics? =
        withContext(Dispatchers.IO) {
            val cachedEntity = lyricsDao.get(track.id)
            val cachedDecoded = cachedEntity?.let { entity ->
                runCatching { json.decodeFromString<SyncedLyrics>(entity.rawJson) }
                    .getOrNull()
                    ?.copy(offsetMs = entity.offsetMs)
            }
            val isBrokenZeroSync = cachedDecoded != null &&
                cachedDecoded.lines.size > 1 &&
                cachedDecoded.lines.all { it.startTimeMs == 0L }
            if (!forceRefresh && cachedDecoded != null && !isBrokenZeroSync &&
                (cachedDecoded.isWordSynced || cachedDecoded.lines.any { it.words.isNotEmpty() })
            ) {
                return@withContext cachedDecoded
            }

            // 1. LyricsPlus (Apple Music / Musixmatch word-synced)
            val fromPlus = fetchFromLyricsPlus(track)
            if (fromPlus != null && (fromPlus.isWordSynced || fromPlus.lines.isNotEmpty())) {
                val finalPlus = if (fromPlus.isSynced && fromPlus.lines.none { it.words.isNotEmpty() }) {
                    synthesizeWordTiming(fromPlus)
                } else {
                    fromPlus
                }
                cacheLyrics(finalPlus)
                return@withContext finalPlus
            }

            // 2. LRCLIB exact match + search
            val fromLrclib = fetchFromLrclib(track)
            if (fromLrclib != null && (fromLrclib.isSynced || !fromLrclib.plainLyrics.isNullOrBlank())) {
                val finalLrc = if (fromLrclib.isSynced && fromLrclib.lines.none { it.words.isNotEmpty() }) {
                    synthesizeWordTiming(fromLrclib)
                } else {
                    fromLrclib
                }
                cacheLyrics(finalLrc)
                return@withContext finalLrc
            }

            // 3. YouTube Music timed/plain lyrics
            if (!lyricsBrowseId.isNullOrBlank()) {
                val (timed, plain) = ytmClient.getLyrics(lyricsBrowseId)
                if (timed.isNotEmpty()) {
                    val lines = timed.mapIndexed { idx, (startMs, text) ->
                        val next = timed.getOrNull(idx + 1)?.first ?: (startMs + 4000L)
                        LyricLine(startTimeMs = startMs, endTimeMs = next, text = text)
                    }
                    val synced = synthesizeWordTiming(
                        SyncedLyrics(
                            trackId = track.id,
                            source = "YouTube Music",
                            isWordSynced = false,
                            lines = lines,
                        )
                    )
                    cacheLyrics(synced)
                    return@withContext synced
                } else if (!plain.isNullOrBlank()) {
                    val synced = SyncedLyrics(
                        trackId = track.id,
                        source = "YouTube Music",
                        plainLyrics = plain,
                    )
                    cacheLyrics(synced)
                    return@withContext synced
                }
            }

            cachedDecoded
        }

    suspend fun updateOffset(trackId: String, offsetMs: Long) {
        lyricsDao.updateOffset(trackId, offsetMs)
    }

    private suspend fun cacheLyrics(lyrics: SyncedLyrics) {
        val withRomanized = lyrics.copy(
            lines = lyrics.lines.map { line ->
                line.copy(romanizedText = line.romanizedText ?: RomanizerTranslator.romanize(line.text))
            }
        )
        lyricsDao.upsert(
            LyricsCacheEntity(
                trackId = withRomanized.trackId,
                source = withRomanized.source,
                rawJson = json.encodeToString(withRomanized),
                offsetMs = withRomanized.offsetMs,
                updatedAtMs = System.currentTimeMillis(),
            )
        )
    }

    private fun fetchFromLyricsPlus(track: Track): SyncedLyrics? {
        val cleanedTitle = cleanTrackTitle(track.title)
        val primaryArtist = cleanArtistName(track.artists.firstOrNull().orEmpty())
        val durationSec = (track.durationMs / 1000L).takeIf { it > 0 }
        val url = buildString {
            append("https://lyricsplus.binimum.org/v2/lyrics/get?title=").append(Uri.encode(cleanedTitle))
            if (primaryArtist.isNotBlank()) append("&artist=").append(Uri.encode(primaryArtist))
            append("&source=apple,lyricsplus,musixmatch")
            if (durationSec != null) append("&duration=").append(durationSec)
        }
        val client = httpClient.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(url).header("User-Agent", "Cadence/1.0").build()
        val resp = runCatching { client.newCall(req).execute() }.getOrNull() ?: return null
        resp.use { r ->
            if (!r.isSuccessful) return null
            val raw = r.body?.string() ?: return null
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
            val arr = root["lyrics"]?.jsonArray ?: return null
            if (arr.isEmpty()) return null

            val lines = mutableListOf<LyricLine>()
            for (el in arr) {
                val item = runCatching { el.jsonObject }.getOrNull() ?: continue
                val lineStart = item["time"]?.jsonPrimitive?.longOrNull ?: 0L
                val lineDur = item["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                val lineEnd = if (lineDur > 0L) lineStart + lineDur else lineStart + 4000L
                val text = item.str("text").orEmpty().trim()
                if (text.isEmpty()) continue

                val words = mutableListOf<LyricWord>()
                val syllabus = runCatching { item["syllabus"]?.jsonArray }.getOrNull()
                if (syllabus != null && syllabus.isNotEmpty()) {
                    val curWord = StringBuilder()
                    var curStart: Long? = null
                    var curEnd = 0L
                    for (sylEl in syllabus) {
                        val syl = runCatching { sylEl.jsonObject }.getOrNull() ?: continue
                        val sText = syl.str("text").orEmpty()
                        val sStart = syl["time"]?.jsonPrimitive?.longOrNull ?: lineStart
                        val sDur = syl["duration"]?.jsonPrimitive?.longOrNull ?: 250L
                        val trimmed = sText.trim()
                        if (trimmed.isNotEmpty()) {
                            if (curStart == null) curStart = sStart
                            curWord.append(trimmed)
                            curEnd = maxOf(sStart + 50L, sStart + sDur)
                        }
                        if (sText.endsWith(" ") || sText.endsWith("\t")) {
                            val st = curStart
                            if (st != null && curWord.isNotEmpty()) {
                                words.add(LyricWord(startTimeMs = st, endTimeMs = maxOf(st + 50L, curEnd), text = curWord.toString()))
                            }
                            curWord.clear()
                            curStart = null
                            curEnd = 0L
                        }
                    }
                    val st = curStart
                    if (st != null && curWord.isNotEmpty()) {
                        words.add(LyricWord(startTimeMs = st, endTimeMs = maxOf(st + 50L, curEnd), text = curWord.toString()))
                    }
                }
                lines.add(LyricLine(startTimeMs = lineStart, endTimeMs = lineEnd, text = text, words = words))
            }
            if (lines.isEmpty()) return null
            val lyricsType = root.str("type").orEmpty()
            val hasTimestamps = lines.any { it.startTimeMs > 0L }
            if (lyricsType.equals("Unsynced", ignoreCase = true) || (lines.size > 1 && !hasTimestamps)) {
                return null
            }
            val hasWords = lines.any { it.words.isNotEmpty() }
            return SyncedLyrics(
                trackId = track.id,
                source = if (hasWords) "Apple Music (Word-Synced)" else "LyricsPlus",
                isWordSynced = hasWords,
                lines = lines,
            )
        }
    }

    private fun synthesizeWordTiming(lyrics: SyncedLyrics): SyncedLyrics {
        if (!lyrics.isSynced || lyrics.lines.any { it.words.isNotEmpty() }) return lyrics
        val outLines = lyrics.lines.mapIndexed { idx, line ->
            val tokens = line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) {
                line
            } else {
                val nextStart = lyrics.lines.getOrNull(idx + 1)?.startTimeMs ?: (line.startTimeMs + 3500L)
                val rawEnd = if (line.endTimeMs > line.startTimeMs) line.endTimeMs else nextStart
                val windowMs = (rawEnd - line.startTimeMs).coerceIn(600L, maxOf(1200L, tokens.size * 420L))
                val weights = tokens.map { tok ->
                    val base = maxOf(1, tok.length).toDouble()
                    val pause = if (tok.endsWith(",") || tok.endsWith(".") || tok.endsWith("!") || tok.endsWith("?")) 1.5 else 0.0
                    base + pause
                }
                val totalWeight = weights.sum().coerceAtLeast(1.0)
                var cursor = line.startTimeMs.toDouble()
                val words = tokens.mapIndexed { wIdx, tok ->
                    val dur = windowMs.toDouble() * (weights[wIdx] / totalWeight)
                    val wStart = cursor.roundToLong()
                    val wEnd = maxOf(wStart + 60L, (cursor + dur).roundToLong())
                    cursor += dur
                    LyricWord(startTimeMs = wStart, endTimeMs = wEnd, text = tok)
                }
                line.copy(words = words)
            }
        }
        return lyrics.copy(lines = outLines)
    }

    private fun fetchFromLrclib(track: Track): SyncedLyrics? {
        val primaryArtist = cleanArtistName(track.artists.firstOrNull().orEmpty())
        val durationSec = (track.durationMs / 1000L).takeIf { it > 0 }
        val candidates = listOf(cleanTrackTitle(track.title), track.title).distinct()

        for (candidateTitle in candidates) {
            val getUrl = buildString {
                append("https://lrclib.net/api/get?track_name=").append(Uri.encode(candidateTitle))
                if (primaryArtist.isNotBlank()) append("&artist_name=").append(Uri.encode(primaryArtist))
                if (durationSec != null) append("&duration=").append(durationSec)
            }
            val direct = queryLrclibSingle(getUrl, track.id)
            if (direct != null) return direct
        }

        for (candidateTitle in candidates) {
            val query = "$candidateTitle $primaryArtist".trim()
            val searchUrl = "https://lrclib.net/api/search?q=${Uri.encode(query)}"
            val req = Request.Builder().url(searchUrl).header("User-Agent", "Cadence/1.0").build()
            val resp = runCatching { httpClient.newCall(req).execute() }.getOrNull() ?: continue
            resp.use { r ->
                if (!r.isSuccessful) return@use
                val raw = r.body?.string() ?: return@use
                val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return@use
                val objects = arr.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                if (objects.isEmpty()) return@use
                val syncedObjects = objects.filter { !it.str("syncedLyrics").isNullOrBlank() }
                val pool = syncedObjects.ifEmpty { objects }
                val best = if (durationSec != null) {
                    pool.minByOrNull { obj ->
                        val d = obj["duration"]?.jsonPrimitive?.content?.toDoubleOrNull()?.roundToLong() ?: 0L
                        kotlin.math.abs(d - durationSec)
                    } ?: pool.first()
                } else {
                    pool.first()
                }
                val synced = best.str("syncedLyrics")
                val plain = best.str("plainLyrics")
                when {
                    !synced.isNullOrBlank() -> return LrcParser.parse(track.id, "LRCLIB", synced)
                    !plain.isNullOrBlank() -> return SyncedLyrics(track.id, "LRCLIB", plainLyrics = plain)
                }
            }
        }
        return null
    }

    companion object {
        private val noiseSuffixRegex = Regex(
            """\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio)|lyrics?|lyric\s*video|audio|slowed(?:\s*\+\s*reverb)?|sped\s*up|visualizer|hd|4k)[\)\]]""",
            RegexOption.IGNORE_CASE,
        )

        fun cleanTrackTitle(title: String): String =
            title.replace(noiseSuffixRegex, "").trim().ifBlank { title }

        private val artistNoiseRegex = Regex(
            """\s*(?:-\s*topic|vevo|official(?:\s+channel)?)$""",
            RegexOption.IGNORE_CASE,
        )

        fun cleanArtistName(artist: String): String =
            artist.replace(artistNoiseRegex, "").trim().ifBlank { artist }
    }

    private fun queryLrclibSingle(url: String, trackId: String): SyncedLyrics? {
        val req = Request.Builder().url(url).header("User-Agent", "Cadence/1.0").build()
        val resp = runCatching { httpClient.newCall(req).execute() }.getOrNull() ?: return null
        resp.use { r ->
            if (!r.isSuccessful) return null
            val raw = r.body?.string() ?: return null
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
            val synced = obj.str("syncedLyrics")
            val plain = obj.str("plainLyrics")
            return when {
                !synced.isNullOrBlank() -> LrcParser.parse(trackId, "LRCLIB", synced)
                !plain.isNullOrBlank() -> SyncedLyrics(trackId, "LRCLIB", plainLyrics = plain)
                else -> null
            }
        }
    }
}
