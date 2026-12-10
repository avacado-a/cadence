package com.cadence.music.network.stream

data class ResolvedAudioFormat(
    val url: String,
    val itag: Int,
    val mimeType: String,
    val codec: String,
    val bitrateKbps: Int,
    val contentLength: Long,
    val sourceClient: String,
)

data class ResolvedVideoFormat(
    val url: String,
    val itag: Int,
    val mimeType: String,
    val codec: String,
    val height: Int,
    val width: Int,
    val fps: Int,
    val bitrateKbps: Int,
    val contentLength: Long,
    val isVideoOnly: Boolean,
    val sourceClient: String,
)

data class ResolvedMediaStreams(
    val videoId: String,
    val audioFormats: List<ResolvedAudioFormat>,
    val videoFormats: List<ResolvedVideoFormat>,
    val loudnessDb: Float? = null,
    val durationMs: Long = 0L,
    val playbackTrackingUrl: String? = null,
    val watchtimeTrackingUrl: String? = null,
    val resolvedAtMs: Long = System.currentTimeMillis(),
) {
    val isExpired: Boolean
        get() = (System.currentTimeMillis() - resolvedAtMs) > 2 * 60 * 60 * 1000L
}

data class SelectedStreamInfo(
    val audio: ResolvedAudioFormat?,
    val video: ResolvedVideoFormat?,
    val isFromCache: Boolean = false,
    val isCellular: Boolean = false,
    val capDowngraded: Boolean = false,
    val blockedReason: String? = null,
) {
    val badgeText: String
        get() {
            if (blockedReason != null) return blockedReason
            val a = audio ?: return "NO STREAM"
            val codecLabel = when {
                a.codec.contains("opus", ignoreCase = true) -> "OPUS"
                a.codec.contains("mp4a", ignoreCase = true) || a.codec.contains("aac", ignoreCase = true) -> "AAC"
                else -> a.codec.uppercase().take(6)
            }
            val net = when {
                isFromCache -> "CACHED"
                isCellular -> "CELL"
                else -> "WI-FI"
            }
            val vidPart = if (video != null) " • ${video.height}p" else ""
            val capPart = if (capDowngraded) " (CAP)" else ""
            return "$codecLabel ${a.bitrateKbps}k$vidPart • $net$capPart"
        }
}
