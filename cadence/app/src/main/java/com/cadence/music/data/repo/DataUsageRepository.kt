package com.cadence.music.data.repo

import com.cadence.music.data.db.DailyDataUsageEntity
import com.cadence.music.data.db.DataUsageDao
import com.cadence.music.data.model.CadenceSettings
import com.cadence.music.data.model.DataCapPeriod
import com.cadence.music.data.model.DataCapStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

object DataCapEvaluator {
    fun evaluate(periodBytesUsed: Long, settings: CadenceSettings): DataCapStatus {
        if (settings.cellularCapPeriod == DataCapPeriod.OFF || settings.cellularCapMb <= 0L) {
            return DataCapStatus(
                periodBytesUsed = periodBytesUsed,
                capBytes = 0L,
                isCapEnabled = false,
                isWarningReached = false,
                isCapExceeded = false,
                activeAction = settings.cellularCapAction,
            )
        }
        val capBytes = settings.cellularCapMb * 1024L * 1024L
        val warnBytes = (capBytes * settings.cellularCapWarnPercent) / 100L
        return DataCapStatus(
            periodBytesUsed = periodBytesUsed,
            capBytes = capBytes,
            isCapEnabled = true,
            isWarningReached = periodBytesUsed >= warnBytes,
            isCapExceeded = periodBytesUsed >= capBytes,
            activeAction = settings.cellularCapAction,
        )
    }

    fun startEpochDayForPeriod(period: DataCapPeriod, today: LocalDate = LocalDate.now()): Long {
        return when (period) {
            DataCapPeriod.OFF -> today.toEpochDay()
            DataCapPeriod.DAILY -> today.toEpochDay()
            DataCapPeriod.WEEKLY -> today.minusDays(6).toEpochDay()
            DataCapPeriod.MONTHLY -> today.withDayOfMonth(1).toEpochDay()
        }
    }
}

class DataUsageRepository(private val dao: DataUsageDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val pendingCellAudio = AtomicLong(0L)
    private val pendingCellVideo = AtomicLong(0L)
    private val pendingWifiAudio = AtomicLong(0L)
    private val pendingWifiVideo = AtomicLong(0L)
    private val pendingCacheSaved = AtomicLong(0L)

    private val _liveCellularTodayBytes = MutableStateFlow(0L)
    val liveCellularTodayBytes: StateFlow<Long> = _liveCellularTodayBytes.asStateFlow()

    val last30Days: Flow<List<DailyDataUsageEntity>> = dao.observeLast30Days()

    init {
        scope.launch {
            val today = LocalDate.now().toEpochDay()
            val existing = dao.getDay(today)
            if (existing != null) {
                _liveCellularTodayBytes.value = existing.totalCellularBytes
            }
        }
    }

    fun recordBytes(isCellular: Boolean, isVideo: Boolean, bytes: Long) {
        if (bytes <= 0L) return
        when {
            isCellular && isVideo -> {
                pendingCellVideo.addAndGet(bytes)
                _liveCellularTodayBytes.value += bytes
            }
            isCellular && !isVideo -> {
                pendingCellAudio.addAndGet(bytes)
                _liveCellularTodayBytes.value += bytes
            }
            !isCellular && isVideo -> pendingWifiVideo.addAndGet(bytes)
            else -> pendingWifiAudio.addAndGet(bytes)
        }
        maybeFlush()
    }

    fun recordCacheSaved(bytes: Long) {
        if (bytes <= 0L) return
        pendingCacheSaved.addAndGet(bytes)
        maybeFlush()
    }

    @Volatile
    private var lastFlushMs = 0L

    private fun maybeFlush() {
        val now = System.currentTimeMillis()
        if (now - lastFlushMs < 2000L) return
        lastFlushMs = now
        flushAsync()
    }

    fun flushAsync() {
        val ca = pendingCellAudio.getAndSet(0L)
        val cv = pendingCellVideo.getAndSet(0L)
        val wa = pendingWifiAudio.getAndSet(0L)
        val wv = pendingWifiVideo.getAndSet(0L)
        val cs = pendingCacheSaved.getAndSet(0L)
        if (ca == 0L && cv == 0L && wa == 0L && wv == 0L && cs == 0L) return

        scope.launch {
            val today = LocalDate.now().toEpochDay()
            val cur = dao.getDay(today) ?: DailyDataUsageEntity(dateEpochDay = today)
            val updated = cur.copy(
                cellularAudioBytes = cur.cellularAudioBytes + ca,
                cellularVideoBytes = cur.cellularVideoBytes + cv,
                wifiAudioBytes = cur.wifiAudioBytes + wa,
                wifiVideoBytes = cur.wifiVideoBytes + wv,
                cacheSavedBytes = cur.cacheSavedBytes + cs,
            )
            dao.upsert(updated)
            _liveCellularTodayBytes.value = updated.totalCellularBytes
        }
    }

    suspend fun getPeriodCellularBytes(period: DataCapPeriod): Long {
        val today = LocalDate.now()
        val startDay = DataCapEvaluator.startEpochDayForPeriod(period, today)
        var sum = 0L
        for (d in startDay..today.toEpochDay()) {
            sum += dao.getDay(d)?.totalCellularBytes ?: 0L
        }
        sum += pendingCellAudio.get() + pendingCellVideo.get()
        return sum
    }

    suspend fun resetAll() {
        pendingCellAudio.set(0L)
        pendingCellVideo.set(0L)
        pendingWifiAudio.set(0L)
        pendingWifiVideo.set(0L)
        pendingCacheSaved.set(0L)
        dao.clearAll()
        _liveCellularTodayBytes.value = 0L
    }
}
