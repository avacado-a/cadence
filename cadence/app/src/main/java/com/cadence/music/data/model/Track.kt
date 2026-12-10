package com.cadence.music.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class LikeStatus {
    LIKE,
    DISLIKE,
    INDIFFERENT,
}

@Serializable
data class Track(
    val id: String,
    val title: String,
    val artists: List<String>,
    val artistIds: List<String> = emptyList(),
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Long = 0L,
    val thumbnailUrl: String = "",
    val counterpartVideoId: String? = null,
    val isVideo: Boolean = false,
    val isExplicit: Boolean = false,
    val likeStatus: LikeStatus = LikeStatus.INDIFFERENT,
    val loudnessDb: Float? = null,
    val setVideoId: String? = null,
    val subtitleText: String? = null,
) {
    val artistDisplay: String
        get() = if (artists.isNotEmpty()) artists.joinToString(", ") else subtitleText.orEmpty().ifBlank { "Unknown Artist" }

    val highResThumbnailUrl: String
        get() = upscaleYtmThumbnail(thumbnailUrl)
}

fun upscaleYtmThumbnail(url: String): String {
    if (url.isBlank()) return url
    return url
        .replace(Regex("=w\\d+-h\\d+[^&]*"), "=w1080-h1080-l90-rj")
        .replace(Regex("=s\\d+[^&]*"), "=s1080")
}
