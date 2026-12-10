package com.cadence.music.network.sponsorblock

import com.cadence.music.data.db.SponsorBlockCacheEntity
import com.cadence.music.data.db.SponsorBlockDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class SkipSegment(
    val startMs: Long,
    val endMs: Long,
    val category: String,
)

class SponsorBlockClient(
    private val httpClient: OkHttpClient,
    private val dao: SponsorBlockDao,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getSegments(videoId: String, categories: Set<String>): List<SkipSegment> =
        withContext(Dispatchers.IO) {
            if (categories.isEmpty()) return@withContext emptyList()
            dao.get(videoId)?.let { cached ->
                if (System.currentTimeMillis() - cached.fetchedAtMs < 24 * 60 * 60 * 1000L) {
                    runCatching { json.decodeFromString<List<SkipSegment>>(cached.segmentsJson) }
                        .getOrNull()
                        ?.filter { it.category in categories }
                        ?.let { return@withContext it }
                }
            }

            val catsParam = categories.joinToString(",") { "\"$it\"" }
            val url = "https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&categories=[$catsParam]"
            val req = Request.Builder().url(url).header("User-Agent", "Cadence/1.0").build()
            val resp = runCatching { httpClient.newCall(req).execute() }.getOrNull()
                ?: return@withContext emptyList()

            resp.use { r ->
                if (!r.isSuccessful) return@withContext emptyList()
                val raw = r.body?.string() ?: return@withContext emptyList()
                val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull()
                    ?: return@withContext emptyList()
                val segments = arr.mapNotNull { el ->
                    val obj = el.jsonObject
                    val cat = obj["category"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    val seg = obj["segment"]?.jsonArray ?: return@mapNotNull null
                    val startSec = seg.getOrNull(0)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
                    val endSec = seg.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
                    SkipSegment(
                        startMs = (startSec * 1000.0).toLong(),
                        endMs = (endSec * 1000.0).toLong(),
                        category = cat,
                    )
                }
                dao.upsert(
                    SponsorBlockCacheEntity(
                        videoId = videoId,
                        segmentsJson = json.encodeToString(segments),
                        fetchedAtMs = System.currentTimeMillis(),
                    )
                )
                segments
            }
        }
}
