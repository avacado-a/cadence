package com.cadence.music.network.ytm

import com.cadence.music.data.auth.AuthHashUtil
import com.cadence.music.data.auth.AuthStore
import com.cadence.music.data.model.AlbumDetail
import com.cadence.music.data.model.ArtistDetail
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.HomeFeed
import com.cadence.music.data.model.LikeStatus
import com.cadence.music.data.model.PlaylistDetail
import com.cadence.music.data.model.SearchFilter
import com.cadence.music.data.model.SearchResults
import com.cadence.music.data.model.UpNextResult
import com.cadence.music.network.ytm.YtmParsers.obj
import com.cadence.music.network.ytm.YtmParsers.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

data class PlaybackTrackingInfo(
    val playbackUrl: String?,
    val watchtimeUrl: String?,
    val loudnessDb: Float?,
)

class YtmClient(
    private val httpClient: OkHttpClient,
    private val authStore: AuthStore,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildContext(visitorData: String): JsonObject {
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        return buildJsonObject {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", "1.20250101.01.00")
                put("hl", hl)
                put("gl", gl)
                if (visitorData.isNotBlank()) put("visitorData", visitorData)
            }
            putJsonObject("user") {
                put("lockedSafetyMode", false)
            }
        }
    }

    private suspend fun postInnerTube(
        endpoint: String,
        extraBody: Map<String, JsonElementBuilderValue> = emptyMap(),
        ctoken: String? = null,
    ): JsonObject? = withContext(Dispatchers.IO) {
        val session = authStore.session.value
        val bodyObj = buildJsonObject {
            put("context", buildContext(session.visitorData))
            extraBody.forEach { (k, v) ->
                when (v) {
                    is JsonElementBuilderValue.Str -> put(k, v.value)
                    is JsonElementBuilderValue.Bool -> put(k, v.value)
                    is JsonElementBuilderValue.Arr -> put(k, v.value)
                    is JsonElementBuilderValue.Obj -> put(k, v.value)
                }
            }
        }
        val url = buildString {
            append("https://music.youtube.com/youtubei/v1/")
            append(endpoint)
            append("?prettyPrint=false")
            if (!ctoken.isNullOrBlank()) {
                append("&ctoken=").append(ctoken)
                append("&continuation=").append(ctoken)
            }
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyObj.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20250101.01.00")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )

        if (session.visitorData.isNotBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", session.visitorData)
        }
        if (session.isSignedIn) {
            reqBuilder.header("Cookie", session.cookie)
            reqBuilder.header("Authorization", AuthHashUtil.computeSapisidHash(session.sapisid))
            reqBuilder.header("X-Goog-AuthUser", session.authUser.ifBlank { "0" })
        }

        val resp = runCatching { httpClient.newCall(reqBuilder.build()).execute() }.getOrNull()
            ?: return@withContext null
        resp.use { r ->
            if (!r.isSuccessful) return@withContext null
            val raw = r.body?.string() ?: return@withContext null
            val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@withContext null
            val visitor = parsed.obj("responseContext")?.str("visitorData")
            if (!visitor.isNullOrBlank() && visitor != session.visitorData) {
                authStore.updateVisitorData(visitor)
            }
            parsed
        }
    }

    suspend fun getAccountInfo(): Triple<String, String, String>? {
        val root = postInnerTube("account/account_menu") ?: return null
        return YtmParsers.parseAccountInfo(root)
    }

    suspend fun getHome(continuation: String? = null, moodParams: String? = null): HomeFeed {
        val extra = mutableMapOf<String, JsonElementBuilderValue>()
        if (continuation == null) {
            extra["browseId"] = JsonElementBuilderValue.Str("FEmusic_home")
            if (!moodParams.isNullOrBlank()) {
                extra["params"] = JsonElementBuilderValue.Str(moodParams)
            }
        }
        val root = postInnerTube("browse", extra, ctoken = continuation) ?: return HomeFeed()
        return YtmParsers.parseHomeFeed(root)
    }

    suspend fun getExplore(): HomeFeed {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str("FEmusic_explore"))
        ) ?: return HomeFeed()
        return YtmParsers.parseHomeFeed(root)
    }

    suspend fun getLibrary(browseId: String): List<BrowseItem> {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(browseId))
        ) ?: return emptyList()
        val feed = YtmParsers.parseHomeFeed(root)
        return feed.sections.flatMap { it.items }
    }

    suspend fun getSearchSuggestions(query: String): List<String> {
        if (query.isBlank()) return emptyList()
        val root = postInnerTube(
            "music/get_search_suggestions",
            mapOf("input" to JsonElementBuilderValue.Str(query))
        ) ?: return emptyList()
        return YtmParsers.parseSearchSuggestions(root)
    }

    suspend fun search(query: String, filter: SearchFilter = SearchFilter.ALL): SearchResults {
        val extra = mutableMapOf<String, JsonElementBuilderValue>(
            "query" to JsonElementBuilderValue.Str(query)
        )
        filter.params?.let { extra["params"] = JsonElementBuilderValue.Str(it) }
        val root = postInnerTube("search", extra) ?: return SearchResults()
        return YtmParsers.parseSearchResults(root)
    }

    suspend fun getPlaylist(browseId: String): PlaylistDetail {
        val normalized = if (browseId.startsWith("PL")) "VL$browseId" else browseId
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(normalized))
        ) ?: return PlaylistDetail(normalized, "Playlist", "", null, "")
        return YtmParsers.parsePlaylistDetail(root, normalized)
    }

    suspend fun getAlbum(browseId: String): AlbumDetail {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(browseId))
        ) ?: return AlbumDetail(browseId, "Album", "Unknown Artist", null, null, "")
        return YtmParsers.parseAlbumDetail(root, browseId)
    }

    suspend fun getArtist(browseId: String): ArtistDetail {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(browseId))
        ) ?: return ArtistDetail(browseId, "Artist", null, null, false, "")
        return YtmParsers.parseArtistDetail(root, browseId)
    }

    suspend fun getUpNext(
        videoId: String,
        playlistId: String? = null,
        continuation: String? = null,
    ): UpNextResult {
        val effectivePlaylistId = playlistId?.takeIf { it.isNotBlank() } ?: "RDAMVM$videoId"
        val extra = mutableMapOf<String, JsonElementBuilderValue>(
            "videoId" to JsonElementBuilderValue.Str(videoId),
            "playlistId" to JsonElementBuilderValue.Str(effectivePlaylistId),
            "isAudioOnly" to JsonElementBuilderValue.Bool(true),
        )
        if (!continuation.isNullOrBlank()) {
            extra["continuation"] = JsonElementBuilderValue.Str(continuation)
        }
        val root = postInnerTube("next", extra) ?: return UpNextResult()
        return YtmParsers.parseUpNext(root)
    }

    suspend fun getLyrics(lyricsBrowseId: String): Pair<List<Pair<Long, String>>, String?> {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(lyricsBrowseId))
        ) ?: return emptyList<Pair<Long, String>>() to null
        return YtmParsers.parseYtmLyrics(root)
    }

    suspend fun getRelated(relatedBrowseId: String): HomeFeed {
        val root = postInnerTube(
            "browse",
            mapOf("browseId" to JsonElementBuilderValue.Str(relatedBrowseId))
        ) ?: return HomeFeed()
        return YtmParsers.parseHomeFeed(root)
    }

    suspend fun setLikeStatus(videoId: String, status: LikeStatus): Boolean {
        if (!authStore.session.value.isSignedIn) return false
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.INDIFFERENT -> "like/removelike"
        }
        val target = buildJsonObject { put("videoId", videoId) }
        return postInnerTube(endpoint, mapOf("target" to JsonElementBuilderValue.Obj(target))) != null
    }

    suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean {
        if (!authStore.session.value.isSignedIn) return false
        val cleanId = playlistId.removePrefix("VL")
        val actions = buildJsonArray {
            add(buildJsonObject {
                put("action", "ACTION_ADD_VIDEO")
                put("addedVideoId", videoId)
            })
        }
        return postInnerTube(
            "browse/edit_playlist",
            mapOf(
                "playlistId" to JsonElementBuilderValue.Str(cleanId),
                "actions" to JsonElementBuilderValue.Arr(actions),
            )
        ) != null
    }

    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String): Boolean {
        if (!authStore.session.value.isSignedIn) return false
        val cleanId = playlistId.removePrefix("VL")
        val actions = buildJsonArray {
            add(buildJsonObject {
                put("action", "ACTION_REMOVE_VIDEO")
                put("removedVideoId", videoId)
                put("setVideoId", setVideoId)
            })
        }
        return postInnerTube(
            "browse/edit_playlist",
            mapOf(
                "playlistId" to JsonElementBuilderValue.Str(cleanId),
                "actions" to JsonElementBuilderValue.Arr(actions),
            )
        ) != null
    }

    suspend fun createPlaylist(title: String, description: String = "", privacy: String = "PRIVATE"): String? {
        if (!authStore.session.value.isSignedIn) return null
        val root = postInnerTube(
            "playlist/create",
            mapOf(
                "title" to JsonElementBuilderValue.Str(title),
                "description" to JsonElementBuilderValue.Str(description),
                "privacyStatus" to JsonElementBuilderValue.Str(privacy),
            )
        ) ?: return null
        return root.str("playlistId")
    }

    suspend fun subscribeArtist(channelId: String, subscribe: Boolean): Boolean {
        if (!authStore.session.value.isSignedIn) return false
        val endpoint = if (subscribe) "subscription/subscribe" else "subscription/unsubscribe"
        val channelIds = buildJsonArray { add(JsonPrimitive(channelId)) }
        return postInnerTube(endpoint, mapOf("channelIds" to JsonElementBuilderValue.Arr(channelIds))) != null
    }

    suspend fun getPlaybackTracking(videoId: String, cpn: String? = null): PlaybackTrackingInfo? {
        val extra = mutableMapOf<String, JsonElementBuilderValue>(
            "videoId" to JsonElementBuilderValue.Str(videoId),
        )
        if (!cpn.isNullOrBlank()) {
            extra["cpn"] = JsonElementBuilderValue.Str(cpn)
        }
        val root = postInnerTube("player", extra) ?: return null
        val playbackUrl = root.obj("playbackTracking")?.obj("videostatsPlaybackUrl")?.str("baseUrl")
        val watchtimeUrl = root.obj("playbackTracking")?.obj("videostatsWatchtimeUrl")?.str("baseUrl")
        val loudness = root.obj("playerConfig")?.obj("audioConfig")?.str("loudnessDb")?.toFloatOrNull()
        android.util.Log.i("YtmTracking", "getPlaybackTracking($videoId): playback=${playbackUrl != null}, watchtime=${watchtimeUrl != null}")
        return PlaybackTrackingInfo(playbackUrl, watchtimeUrl, loudness)
    }

    suspend fun pingTrackingUrl(baseUrl: String, cpn: String, extraParams: Map<String, String> = emptyMap()) {
        val session = authStore.session.value
        if (!session.isSignedIn) return
        val normalizedUrl = baseUrl.replace("https://s.youtube.com", "https://music.youtube.com")
        val httpUrlBuilder = normalizedUrl.toHttpUrlOrNull()?.newBuilder() ?: return
        httpUrlBuilder
            .setQueryParameter("ver", "2")
            .setQueryParameter("c", "WEB_REMIX")
            .setQueryParameter("cver", "1.20250101.01.00")
            .setQueryParameter("cpn", cpn)
            .setQueryParameter("muted", "0")
            .setQueryParameter("volume", "100")
            .setQueryParameter("lact", "1000")
        extraParams.forEach { (k, v) -> httpUrlBuilder.setQueryParameter(k, v) }

        val reqBuilder = Request.Builder()
            .url(httpUrlBuilder.build())
            .get()
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Cookie", session.cookie)
            .header("Authorization", AuthHashUtil.computeSapisidHash(session.sapisid))
            .header("Origin", "https://music.youtube.com")
            .header("X-Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Goog-AuthUser", session.authUser.ifBlank { "0" })
        if (session.visitorData.isNotBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", session.visitorData)
        }

        val req = reqBuilder.build()
        withContext(Dispatchers.IO) {
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    android.util.Log.i("YtmTracking", "ping ${req.url.encodedPath} -> HTTP ${resp.code}")
                }
            }.onFailure {
                android.util.Log.w("YtmTracking", "ping failed: ${it.message}")
            }
        }
    }

    private sealed interface JsonElementBuilderValue {
        data class Str(val value: String) : JsonElementBuilderValue
        data class Bool(val value: Boolean) : JsonElementBuilderValue
        data class Arr(val value: kotlinx.serialization.json.JsonArray) : JsonElementBuilderValue
        data class Obj(val value: JsonObject) : JsonElementBuilderValue
    }
}
