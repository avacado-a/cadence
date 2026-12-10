package com.cadence.music.network.lyrics

import android.icu.text.Transliterator
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

object RomanizerTranslator {
    private val transliterator by lazy {
        runCatching { Transliterator.getInstance("Any-Latin; Latin-ASCII") }.getOrNull()
    }
    private val json = Json { ignoreUnknownKeys = true }

    fun needsRomanization(text: String): Boolean {
        return text.any { ch ->
            val block = Character.UnicodeBlock.of(ch)
            block != Character.UnicodeBlock.BASIC_LATIN &&
                block != Character.UnicodeBlock.LATIN_1_SUPPLEMENT &&
                block != Character.UnicodeBlock.LATIN_EXTENDED_A &&
                !ch.isWhitespace() &&
                ch !in '0'..'9' &&
                ch !in ".,!?()'\"-:;/"
        }
    }

    fun romanize(text: String): String? {
        if (!needsRomanization(text)) return null
        return runCatching { transliterator?.transliterate(text) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() && it != text }
    }

    suspend fun translateLines(
        httpClient: OkHttpClient,
        lines: List<String>,
        targetLang: String = "en",
    ): List<String> = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext emptyList()
        val joined = lines.joinToString("\n")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${Uri.encode(targetLang)}&dt=t&q=${Uri.encode(joined)}"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .build()

        val resp = runCatching { httpClient.newCall(req).execute() }.getOrNull() ?: return@withContext emptyList()
        resp.use { r ->
            if (!r.isSuccessful) return@withContext emptyList()
            val raw = r.body?.string() ?: return@withContext emptyList()
            val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return@withContext emptyList()
            val sb = StringBuilder()
            arr.getOrNull(0)?.jsonArray?.forEach { seg ->
                seg.jsonArray.getOrNull(0)?.jsonPrimitive?.content?.let { sb.append(it) }
            }
            val translated = sb.toString().lines()
            if (translated.size == lines.size) translated else emptyList()
        }
    }
}
