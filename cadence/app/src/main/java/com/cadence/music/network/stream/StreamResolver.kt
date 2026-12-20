package com.cadence.music.network.stream

import android.util.Log
import com.cadence.music.data.auth.AuthHashUtil
import com.cadence.music.data.auth.AuthStore
import com.cadence.music.network.ytm.YtmParsers.arr
import com.cadence.music.network.ytm.YtmParsers.obj
import com.cadence.music.network.ytm.YtmParsers.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap

class StreamResolver(
    private val httpClient: OkHttpClient,
    private val authStore: AuthStore,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val cache = ConcurrentHashMap<String, ResolvedMediaStreams>()
    private val failedClientsByTrack = ConcurrentHashMap<String, MutableSet<String>>()

    suspend fun resolve(videoId: String, forceRefresh: Boolean = false): ResolvedMediaStreams? =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                cache[videoId]?.takeIf { !it.isExpired }?.let { return@withContext it }
            }

            val failed = failedClientsByTrack[videoId]?.toSet().orEmpty()
            val isSignedIn = authStore.session.value.isSignedIn

            // 1. Primary: Signed-in IOS InnerTube client (fast ~0.27s resolve + unthrottled CDN + account-gated tracks)
            if ("IOS_AUTH" !in failed && isSignedIn) {
                val fromIosAuth = runCatching {
                    resolveViaInnerTubeClient(
                        videoId = videoId,
                        clientName = "IOS",
                        clientVersion = "20.10.4",
                        userAgent = userAgentForClient("IOS"),
                        osName = "iPhone",
                        osVersion = "18.2.1.22D72",
                        deviceModel = "iPhone16,2",
                        clientIdHeader = "5",
                        useAuth = true,
                    )
                }.getOrNull()
                if (fromIosAuth != null && fromIosAuth.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via IOS_AUTH: ${fromIosAuth.audioFormats.size} audio, ${fromIosAuth.videoFormats.size} video")
                    cache[videoId] = fromIosAuth
                    return@withContext fromIosAuth
                }
            }

            // 2. Signed-in TVHTML5 client (returns plain non-ciphered URLs for LOGIN_REQUIRED / age-restricted tracks)
            if ("TVHTML5" !in failed && isSignedIn) {
                val fromTv = runCatching {
                    resolveViaInnerTubeClient(
                        videoId = videoId,
                        clientName = "TVHTML5",
                        clientVersion = "7.20250101.00.00",
                        userAgent = userAgentForClient("TVHTML5"),
                        osName = "SmartTV",
                        osVersion = "1.0",
                        deviceModel = "SmartTV",
                        clientIdHeader = "7",
                        useAuth = true,
                    )
                }.getOrNull()
                if (fromTv != null && fromTv.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via TVHTML5: ${fromTv.audioFormats.size} audio, ${fromTv.videoFormats.size} video")
                    cache[videoId] = fromTv
                    return@withContext fromTv
                }
            }

            // 3. Fallback: Unauthenticated IOS InnerTube client
            if ("IOS" !in failed) {
                val fromIos = runCatching {
                    resolveViaInnerTubeClient(
                        videoId = videoId,
                        clientName = "IOS",
                        clientVersion = "20.10.4",
                        userAgent = userAgentForClient("IOS"),
                        osName = "iPhone",
                        osVersion = "18.2.1.22D72",
                        deviceModel = "iPhone16,2",
                        clientIdHeader = "5",
                        useAuth = false,
                    )
                }.getOrNull()
                if (fromIos != null && fromIos.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via IOS: ${fromIos.audioFormats.size} audio, ${fromIos.videoFormats.size} video")
                    cache[videoId] = fromIos
                    return@withContext fromIos
                }
            }

            // 2. Fallback: NewPipeExtractor (full JS signature + n-param deobfuscation)
            if ("NewPipe" !in failed) {
                val fromNewPipe = runCatching { resolveViaNewPipe(videoId) }
                    .onFailure { Log.w("StreamResolver", "NewPipe failed for $videoId: ${it.message}") }
                    .getOrNull()

                if (fromNewPipe != null && fromNewPipe.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via NewPipe: ${fromNewPipe.audioFormats.size} audio, ${fromNewPipe.videoFormats.size} video")
                    cache[videoId] = fromNewPipe
                    return@withContext fromNewPipe
                }
            }

            // 3. Fallback: ANDROID_VR InnerTube client
            if ("ANDROID_VR" !in failed) {
                val fromAndroidVr = runCatching {
                    resolveViaInnerTubeClient(
                        videoId = videoId,
                        clientName = "ANDROID_VR",
                        clientVersion = "1.60.19",
                        userAgent = userAgentForClient("ANDROID_VR"),
                        osName = "Android",
                        osVersion = "12L",
                        deviceModel = "Quest 3",
                        clientIdHeader = "28",
                        useAuth = false,
                    )
                }.getOrNull()
                if (fromAndroidVr != null && fromAndroidVr.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via ANDROID_VR: ${fromAndroidVr.audioFormats.size} audio, ${fromAndroidVr.videoFormats.size} video")
                    cache[videoId] = fromAndroidVr
                    return@withContext fromAndroidVr
                }
            }

            // 4. Fallback: Authenticated WEB_REMIX
            if ("WEB_REMIX" !in failed) {
                val fromWebRemix = runCatching {
                    resolveViaInnerTubeClient(
                        videoId = videoId,
                        clientName = "WEB_REMIX",
                        clientVersion = "1.20250101.01.00",
                        userAgent = userAgentForClient("WEB_REMIX"),
                        osName = "Android",
                        osVersion = "15",
                        deviceModel = "Pixel 9",
                        clientIdHeader = "67",
                        useAuth = true,
                    )
                }.getOrNull()
                if (fromWebRemix != null && fromWebRemix.audioFormats.isNotEmpty()) {
                    Log.i("StreamResolver", "Resolved $videoId via WEB_REMIX: ${fromWebRemix.audioFormats.size} audio, ${fromWebRemix.videoFormats.size} video")
                    cache[videoId] = fromWebRemix
                    return@withContext fromWebRemix
                }
            }

            if (failed.size >= 3) {
                Log.w("StreamResolver", "Clearing ${failed.size} failed clients for $videoId after full miss")
                failedClientsByTrack.remove(videoId)
            }
            null
        }

    fun markClientFailed(videoId: String, clientName: String?) {
        if (!clientName.isNullOrBlank()) {
            failedClientsByTrack.getOrPut(videoId) { ConcurrentHashMap.newKeySet() }.add(clientName)
        }
        cache.remove(videoId)
    }

    fun clearFailedClients(videoId: String) {
        failedClientsByTrack.remove(videoId)
    }

    fun userAgentForClient(clientName: String?): String = when (clientName) {
        "IOS", "IOS_AUTH" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)"
        "TVHTML5" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
        "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        "WEB_REMIX" -> "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        else -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    fun invalidate(videoId: String) {
        cache.remove(videoId)
    }

    fun clearAll() {
        cache.clear()
        failedClientsByTrack.clear()
    }

    private fun resolveViaNewPipe(videoId: String): ResolvedMediaStreams {
        val url = "https://www.youtube.com/watch?v=$videoId"
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)

        val audioFormats = info.audioStreams.mapNotNull { stream ->
            val streamUrl = stream.content
            if (streamUrl.isNullOrBlank()) return@mapNotNull null
            val format = stream.format
            ResolvedAudioFormat(
                url = streamUrl,
                itag = stream.itag,
                mimeType = format?.mimeType ?: "audio/mp4",
                codec = stream.codec ?: format?.name ?: "aac",
                bitrateKbps = stream.averageBitrate.takeIf { it > 0 } ?: 128,
                contentLength = stream.itagItem?.contentLength ?: -1L,
                sourceClient = "NewPipe",
            )
        }

        val videoOnly = info.videoOnlyStreams.mapNotNull { stream ->
            val streamUrl = stream.content
            if (streamUrl.isNullOrBlank()) return@mapNotNull null
            ResolvedVideoFormat(
                url = streamUrl,
                itag = stream.itag,
                mimeType = stream.format?.mimeType ?: "video/mp4",
                codec = stream.codec ?: "avc1",
                height = stream.height,
                width = stream.width,
                fps = stream.fps,
                bitrateKbps = stream.bitrate / 1000,
                contentLength = stream.itagItem?.contentLength ?: -1L,
                isVideoOnly = true,
                sourceClient = "NewPipe",
            )
        }

        val muxed = info.videoStreams.mapNotNull { stream ->
            val streamUrl = stream.content
            if (streamUrl.isNullOrBlank()) return@mapNotNull null
            ResolvedVideoFormat(
                url = streamUrl,
                itag = stream.itag,
                mimeType = stream.format?.mimeType ?: "video/mp4",
                codec = stream.codec ?: "avc1",
                height = stream.height,
                width = stream.width,
                fps = stream.fps,
                bitrateKbps = stream.bitrate / 1000,
                contentLength = stream.itagItem?.contentLength ?: -1L,
                isVideoOnly = false,
                sourceClient = "NewPipe",
            )
        }

        return ResolvedMediaStreams(
            videoId = videoId,
            audioFormats = audioFormats,
            videoFormats = (videoOnly + muxed),
            durationMs = info.duration * 1000L,
        )
    }

    private fun resolveViaInnerTubeClient(
        videoId: String,
        clientName: String,
        clientVersion: String,
        userAgent: String,
        osName: String,
        osVersion: String,
        deviceModel: String,
        clientIdHeader: String,
        useAuth: Boolean,
    ): ResolvedMediaStreams? {
        val session = authStore.session.value
        val body = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", clientName)
                    put("clientVersion", clientVersion)
                    put("osName", osName)
                    put("osVersion", osVersion)
                    put("deviceModel", deviceModel)
                    put("hl", "en")
                    put("gl", "US")
                    if (session.visitorData.isNotBlank()) {
                        put("visitorData", session.visitorData)
                    }
                }
            }
        }

        val host = if (clientName == "WEB_REMIX") "music.youtube.com" else "youtubei.googleapis.com"
        val reqBuilder = Request.Builder()
            .url("https://$host/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .header("User-Agent", userAgent)
            .header("X-YouTube-Client-Name", clientIdHeader)
            .header("X-YouTube-Client-Version", clientVersion)

        if (useAuth && session.isSignedIn) {
            reqBuilder.header("Cookie", session.cookie)
            reqBuilder.header("Authorization", AuthHashUtil.computeSapisidHash(session.sapisid))
            reqBuilder.header("Origin", "https://music.youtube.com")
            reqBuilder.header("X-Origin", "https://music.youtube.com")
            reqBuilder.header("X-Goog-AuthUser", "0")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string() ?: return null
            val root = json.parseToJsonElement(raw).jsonObject
            return parsePlayerFormats(videoId, root, clientName)
        }
    }

    private fun parsePlayerFormats(videoId: String, root: JsonObject, clientName: String): ResolvedMediaStreams? {
        val streamingData = root.obj("streamingData") ?: return null
        val adaptive = streamingData.arr("adaptiveFormats").orEmpty()
        val formats = streamingData.arr("formats").orEmpty()

        val audioList = mutableListOf<ResolvedAudioFormat>()
        val videoList = mutableListOf<ResolvedVideoFormat>()

        (adaptive + formats).forEach { el ->
            val f = el.jsonObject
            val url = f.str("url") ?: return@forEach
            val mime = f.str("mimeType").orEmpty()
            val itag = f.str("itag")?.toIntOrNull() ?: 0
            val bitrateKbps = (f.str("bitrate")?.toIntOrNull() ?: 128000) / 1000
            val contentLength = f.str("contentLength")?.toLongOrNull() ?: -1L
            val codec = mime.substringAfter("codecs=\"", "").substringBefore("\"").ifBlank { mime }

            if (mime.startsWith("audio/")) {
                audioList += ResolvedAudioFormat(
                    url = url,
                    itag = itag,
                    mimeType = mime.substringBefore(";"),
                    codec = codec,
                    bitrateKbps = bitrateKbps,
                    contentLength = contentLength,
                    sourceClient = clientName,
                )
            } else if (mime.startsWith("video/")) {
                val height = f.str("height")?.toIntOrNull() ?: 0
                val width = f.str("width")?.toIntOrNull() ?: 0
                val fps = f.str("fps")?.toIntOrNull() ?: 30
                videoList += ResolvedVideoFormat(
                    url = url,
                    itag = itag,
                    mimeType = mime.substringBefore(";"),
                    codec = codec,
                    height = height,
                    width = width,
                    fps = fps,
                    bitrateKbps = bitrateKbps,
                    contentLength = contentLength,
                    isVideoOnly = adaptive.contains(el),
                    sourceClient = clientName,
                )
            }
        }

        val loudness = root.obj("playerConfig")?.obj("audioConfig")?.str("loudnessDb")?.toFloatOrNull()
        val durationMs = (root.obj("videoDetails")?.str("lengthSeconds")?.toLongOrNull() ?: 0L) * 1000L
        val playbackTracking = root.obj("playbackTracking")
        val playbackTrackingUrl = playbackTracking?.obj("videostatsPlaybackUrl")?.str("baseUrl")
        val watchtimeTrackingUrl = playbackTracking?.obj("videostatsWatchtimeUrl")?.str("baseUrl")
        if (audioList.isEmpty()) return null
        return ResolvedMediaStreams(
            videoId = videoId,
            audioFormats = audioList,
            videoFormats = videoList,
            loudnessDb = loudness,
            durationMs = durationMs,
            playbackTrackingUrl = playbackTrackingUrl,
            watchtimeTrackingUrl = watchtimeTrackingUrl,
        )
    }
}
