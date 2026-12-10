package com.cadence.music.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artistsJson: String,
    val artistIdsJson: String,
    val album: String?,
    val albumId: String?,
    val durationMs: Long,
    val thumbnailUrl: String,
    val counterpartVideoId: String?,
    val isVideo: Boolean,
    val isExplicit: Boolean,
    val likeStatus: String,
    val loudnessDb: Float?,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
)

@Entity(tableName = "play_history")
data class PlayHistoryEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val playedAtMs: Long,
    val durationListenedMs: Long,
    val isVideo: Boolean,
)

@Entity(tableName = "daily_data_usage")
data class DailyDataUsageEntity(
    @PrimaryKey val dateEpochDay: Long,
    val cellularAudioBytes: Long = 0L,
    val cellularVideoBytes: Long = 0L,
    val wifiAudioBytes: Long = 0L,
    val wifiVideoBytes: Long = 0L,
    val cacheSavedBytes: Long = 0L,
) {
    val totalCellularBytes: Long get() = cellularAudioBytes + cellularVideoBytes
    val totalWifiBytes: Long get() = wifiAudioBytes + wifiVideoBytes
}

@Entity(tableName = "lyrics_cache")
data class LyricsCacheEntity(
    @PrimaryKey val trackId: String,
    val source: String,
    val rawJson: String,
    val offsetMs: Long = 0L,
    val updatedAtMs: Long,
)

@Entity(tableName = "device_eq_profiles")
data class DeviceEqProfileEntity(
    @PrimaryKey val deviceKey: String,
    val deviceName: String,
    val enabled: Boolean,
    val preset: String,
    val bandsJson: String,
    val bassBoost: Int,
)

@Entity(tableName = "download_records")
data class DownloadRecordEntity(
    @PrimaryKey val trackId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val durationMs: Long,
    val quality: String,
    val sizeBytes: Long,
    val isAutoDownload: Boolean,
    val downloadedAtMs: Long,
    val state: Int, // 0=queued, 1=downloading, 2=completed, 3=failed
)

@Entity(tableName = "sponsor_block_cache")
data class SponsorBlockCacheEntity(
    @PrimaryKey val videoId: String,
    val segmentsJson: String,
    val fetchedAtMs: Long,
)

@Entity(tableName = "queue_state")
data class QueueStateEntity(
    @PrimaryKey val id: Int = 1,
    val tracksJson: String,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleEnabled: Boolean,
    val repeatMode: Int,
    val isVideoMode: Boolean,
    val updatedAtMs: Long,
)
