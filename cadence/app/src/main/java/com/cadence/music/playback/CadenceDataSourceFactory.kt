package com.cadence.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.cadence.music.data.model.DataCapAction
import com.cadence.music.data.prefs.SettingsRepository
import com.cadence.music.data.repo.DataCapEvaluator
import com.cadence.music.data.repo.DataUsageRepository
import com.cadence.music.data.repo.NetworkMonitor
import com.cadence.music.network.stream.BandwidthEstimator
import okhttp3.OkHttpClient
import java.io.IOException

class DataCapExceededException(message: String) : IOException(message)

@OptIn(UnstableApi::class)
class CadenceDataSourceFactory(
    private val okHttpClient: OkHttpClient,
    private val settingsRepo: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val dataUsageRepo: DataUsageRepository,
    private val playbackCache: Cache,
    private val downloadCache: Cache,
) {
    private val upstreamOkHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        .setUserAgent("com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)")

    fun createNetworkFactory(isVideoTrack: Boolean): DataSource.Factory = DataSource.Factory {
        MeteredThrottledDataSource(
            upstream = upstreamOkHttpFactory.createDataSource(),
            settingsRepo = settingsRepo,
            networkMonitor = networkMonitor,
            dataUsageRepo = dataUsageRepo,
            isVideoTrack = isVideoTrack,
        )
    }

    fun createCacheReadOnlyFactory(): DataSource.Factory {
        val playbackBacked = CacheDataSource.Factory()
            .setCache(playbackCache)
            .setUpstreamDataSourceFactory(createNetworkFactory(isVideoTrack = false))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    dataUsageRepo.recordCacheSaved(cachedBytesRead)
                }

                override fun onCacheIgnored(reason: Int) = Unit
            })

        return CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(playbackBacked)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    dataUsageRepo.recordCacheSaved(cachedBytesRead)
                }

                override fun onCacheIgnored(reason: Int) = Unit
            })
    }

    fun createCacheWriteFactory(): CacheDataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(playbackCache)
            .setUpstreamDataSourceFactory(createNetworkFactory(isVideoTrack = false))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createVideoCacheFactory(): DataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(playbackCache)
            .setUpstreamDataSourceFactory(createNetworkFactory(isVideoTrack = true))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createDownloadUpstreamFactory(): DataSource.Factory = createNetworkFactory(isVideoTrack = false)
}

@OptIn(UnstableApi::class)
private class MeteredThrottledDataSource(
    private val upstream: DataSource,
    private val settingsRepo: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val dataUsageRepo: DataUsageRepository,
    private val isVideoTrack: Boolean,
) : DataSource {

    private var windowStartMs = 0L
    private var bytesInWindow = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val settings = settingsRepo.settings.value
        if (settings.offlineOnlyMode) {
            throw DataCapExceededException("Offline-only mode is enabled")
        }
        val net = networkMonitor.current()
        val isCell = net.effectiveCellular(settings.treatMeteredWifiAsCellular)
        if (isCell) {
            val capStatus = DataCapEvaluator.evaluate(
                dataUsageRepo.liveCellularTodayBytes.value,
                settings,
            )
            if (capStatus.isCapEnabled && capStatus.isCapExceeded) {
                when (capStatus.activeAction) {
                    DataCapAction.PAUSE_STREAMING, DataCapAction.OFFLINE_ONLY ->
                        throw DataCapExceededException("Cellular data cap reached")
                    DataCapAction.AUDIO_ONLY, DataCapAction.DOWNGRADE_LOW ->
                        if (isVideoTrack) throw DataCapExceededException("Video blocked by data cap")
                }
            }
        }
        windowStartMs = System.currentTimeMillis()
        bytesInWindow = 0L
        val clen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        val fixedSpec = if (dataSpec.position > 0L && dataSpec.length == C.LENGTH_UNSET.toLong() && clen != null && clen > dataSpec.position) {
            dataSpec.buildUpon()
                .setLength(clen - dataSpec.position)
                .build()
        } else {
            dataSpec
        }
        return upstream.open(fixedSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read > 0) {
            val settings = settingsRepo.settings.value
            val isCell = networkMonitor.current().effectiveCellular(settings.treatMeteredWifiAsCellular)
            dataUsageRepo.recordBytes(isCellular = isCell, isVideo = isVideoTrack, bytes = read.toLong())

            bytesInWindow += read
            val elapsed = (System.currentTimeMillis() - windowStartMs).coerceAtLeast(1L)
            if (bytesInWindow >= 64 * 1024L) {
                BandwidthEstimator.recordSample(bytesInWindow, elapsed)
            }

            val maxKbps = settings.maxDataRateKbps
            if (maxKbps > 0) {
                throttleIfNeeded(maxKbps)
            }
        }
        return read
    }

    private fun throttleIfNeeded(maxKbps: Int) {
        val maxBytesPerSec = (maxKbps * 1000L) / 8L
        if (maxBytesPerSec <= 0L) return
        val burstAllowance = maxBytesPerSec * 2L
        if (bytesInWindow <= burstAllowance) return

        val elapsedMs = (System.currentTimeMillis() - windowStartMs).coerceAtLeast(1L)
        val expectedMs = ((bytesInWindow - burstAllowance) * 1000L) / maxBytesPerSec
        val sleepMs = (expectedMs - elapsedMs).coerceIn(0L, 400L)
        if (sleepMs > 5L) {
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()
}
