package com.cadence.music.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(track: TrackEntity)

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun getById(id: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE likeStatus = 'LIKE' ORDER BY lastPlayedAtMs DESC")
    fun observeLikedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY playCount DESC LIMIT :limit")
    suspend fun getTopPlayed(limit: Int): List<TrackEntity>

    @Query("UPDATE tracks SET likeStatus = :status WHERE id = :id")
    suspend fun updateLikeStatus(id: String, status: String)

    @Query("UPDATE tracks SET playCount = playCount + 1, lastPlayedAtMs = :now WHERE id = :id")
    suspend fun incrementPlayCount(id: String, now: Long)
}

@Dao
interface PlayHistoryDao {
    @Insert
    suspend fun insert(event: PlayHistoryEventEntity)

    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<PlayHistoryEventEntity>>

    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC")
    fun observeAll(): Flow<List<PlayHistoryEventEntity>>

    @Query("DELETE FROM play_history")
    suspend fun clearAll()
}

@Dao
interface DataUsageDao {
    @Query("SELECT * FROM daily_data_usage WHERE dateEpochDay = :day")
    suspend fun getDay(day: Long): DailyDataUsageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DailyDataUsageEntity)

    @Query("SELECT * FROM daily_data_usage WHERE dateEpochDay >= :startDay ORDER BY dateEpochDay DESC")
    fun observeSince(startDay: Long): Flow<List<DailyDataUsageEntity>>

    @Query("SELECT * FROM daily_data_usage ORDER BY dateEpochDay DESC LIMIT 30")
    fun observeLast30Days(): Flow<List<DailyDataUsageEntity>>

    @Query("DELETE FROM daily_data_usage")
    suspend fun clearAll()
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun get(trackId: String): LyricsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LyricsCacheEntity)

    @Query("UPDATE lyrics_cache SET offsetMs = :offsetMs WHERE trackId = :trackId")
    suspend fun updateOffset(trackId: String, offsetMs: Long)
}

@Dao
interface DeviceEqDao {
    @Query("SELECT * FROM device_eq_profiles WHERE deviceKey = :key")
    suspend fun get(key: String): DeviceEqProfileEntity?

    @Query("SELECT * FROM device_eq_profiles ORDER BY deviceName ASC")
    fun observeAll(): Flow<List<DeviceEqProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DeviceEqProfileEntity)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_records ORDER BY downloadedAtMs DESC")
    fun observeAll(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM download_records WHERE state = 2 ORDER BY downloadedAtMs DESC")
    fun observeCompleted(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM download_records WHERE trackId = :trackId")
    suspend fun get(trackId: String): DownloadRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadRecordEntity)

    @Query("DELETE FROM download_records WHERE trackId = :trackId")
    suspend fun delete(trackId: String)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM download_records WHERE state = 2")
    fun observeTotalBytes(): Flow<Long>
}

@Dao
interface SponsorBlockDao {
    @Query("SELECT * FROM sponsor_block_cache WHERE videoId = :videoId")
    suspend fun get(videoId: String): SponsorBlockCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SponsorBlockCacheEntity)
}

@Dao
interface QueueStateDao {
    @Query("SELECT * FROM queue_state WHERE id = 1")
    suspend fun get(): QueueStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: QueueStateEntity)
}
