package com.cadence.music.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        PlayHistoryEventEntity::class,
        DailyDataUsageEntity::class,
        LyricsCacheEntity::class,
        DeviceEqProfileEntity::class,
        DownloadRecordEntity::class,
        SponsorBlockCacheEntity::class,
        QueueStateEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class CadenceDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playHistoryDao(): PlayHistoryDao
    abstract fun dataUsageDao(): DataUsageDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun deviceEqDao(): DeviceEqDao
    abstract fun downloadDao(): DownloadDao
    abstract fun sponsorBlockDao(): SponsorBlockDao
    abstract fun queueStateDao(): QueueStateDao

    companion object {
        fun create(context: Context): CadenceDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                CadenceDatabase::class.java,
                "cadence.db"
            )
                .fallbackToDestructiveMigration()
                .build()
    }
}
