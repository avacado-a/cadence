package com.cadence.music

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.cadence.music.data.auth.AuthStore
import com.cadence.music.data.db.CadenceDatabase
import com.cadence.music.data.prefs.SettingsRepository
import com.cadence.music.data.repo.DataUsageRepository
import com.cadence.music.data.repo.NetworkMonitor
import com.cadence.music.download.AutoDownloadWorker
import com.cadence.music.download.DownloadRepository
import com.cadence.music.network.connect.CadenceConnectClient
import com.cadence.music.network.lyrics.LyricsRepository
import com.cadence.music.network.sponsorblock.SponsorBlockClient
import com.cadence.music.network.stream.NewPipeDownloaderImpl
import com.cadence.music.network.stream.StreamResolver
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.playback.CadenceAudioEffectsManager
import com.cadence.music.playback.CadenceAudioVisualizerSink
import com.cadence.music.playback.CadenceDataSourceFactory
import com.cadence.music.playback.CadenceDownloadService
import com.cadence.music.playback.PlaybackController
import com.cadence.music.service.BluetoothResumeMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class AppContainer(context: Context) {
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val authStore = AuthStore(context)
    val settingsRepository = SettingsRepository(context)
    val database = CadenceDatabase.create(context)
    val networkMonitor = NetworkMonitor(context)
    val dataUsageRepository = DataUsageRepository(database.dataUsageDao())

    val ytmClient = YtmClient(okHttpClient, authStore)
    val connectClient = CadenceConnectClient(context, okHttpClient)
    val streamResolver = StreamResolver(okHttpClient, authStore)
    val lyricsRepository = LyricsRepository(okHttpClient, database.lyricsDao(), ytmClient)
    val sponsorBlockClient = SponsorBlockClient(okHttpClient, database.sponsorBlockDao())

    private val media3DbProvider = StandaloneDatabaseProvider(context)
    val playbackCache: SimpleCache = SimpleCache(
        File(context.cacheDir, "cadence_playback_cache"),
        LeastRecentlyUsedCacheEvictor(4096L * 1024L * 1024L),
        media3DbProvider,
    )
    val downloadCache: SimpleCache = SimpleCache(
        File(context.filesDir, "cadence_downloads"),
        NoOpCacheEvictor(),
        media3DbProvider,
    )

    val dataSourceFactory = CadenceDataSourceFactory(
        okHttpClient = okHttpClient,
        settingsRepo = settingsRepository,
        networkMonitor = networkMonitor,
        dataUsageRepo = dataUsageRepository,
        playbackCache = playbackCache,
        downloadCache = downloadCache,
    )

    val downloadManager: DownloadManager = DownloadManager(
        context,
        media3DbProvider,
        downloadCache,
        dataSourceFactory.createDownloadUpstreamFactory(),
        Executors.newFixedThreadPool(3),
    ).apply {
        maxParallelDownloads = 3
    }

    val downloadRepository = DownloadRepository(
        context = context,
        downloadManager = downloadManager,
        downloadDao = database.downloadDao(),
        trackDao = database.trackDao(),
        streamResolver = streamResolver,
        settingsRepo = settingsRepository,
    )

    val audioEffectsManager = CadenceAudioEffectsManager(
        context = context,
        settingsRepo = settingsRepository,
        deviceEqDao = database.deviceEqDao(),
    )

    val visualizerSink = CadenceAudioVisualizerSink()

    @Volatile
    var hasPlayedColdStartIntro: Boolean = false

    val playbackController = PlaybackController(
        context = context,
        settingsRepo = settingsRepository,
        database = database,
        networkMonitor = networkMonitor,
        ytmClient = ytmClient,
        streamResolver = streamResolver,
        lyricsRepository = lyricsRepository,
        sponsorBlockClient = sponsorBlockClient,
        audioEffectsManager = audioEffectsManager,
        playbackCache = playbackCache,
        dataSourceFactory = dataSourceFactory,
    )

    fun clearPlaybackCache() {
        runCatching {
            val activeKey = playbackController.currentTrack.value?.id?.let { "audio_v3_$it" }
            playbackCache.keys.toList().forEach { key ->
                if (key != activeKey) {
                    playbackCache.removeResource(key)
                }
            }
            streamResolver.clearAll()
        }
    }

    val bluetoothResumeMonitor = BluetoothResumeMonitor(
        context = context,
        settingsRepo = settingsRepository,
        playbackController = playbackController,
    )

    private val connectScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    init {
        connectClient.onReceiveHandoff = { state ->
            val q = state.queue
            val idx = state.queueIndex.coerceIn(0, (q.size - 1).coerceAtLeast(0))
            if (q.isNotEmpty()) {
                playbackController.playTrack(
                    track = q[idx],
                    newQueue = q,
                    startIndex = idx,
                    sourceLabel = state.queueSourceLabel,
                )
                if (state.positionMs > 0L) {
                    playbackController.seekTo(state.positionMs)
                }
            }
        }
        connectClient.onReceiveRemoteCommand = { cmd, posMs ->
            when (cmd) {
                "play" -> if (!playbackController.isPlaying.value) playbackController.togglePlayPause()
                "pause" -> if (playbackController.isPlaying.value) playbackController.togglePlayPause()
                "toggle", "toggle_play" -> playbackController.togglePlayPause()
                "next" -> playbackController.skipNext()
                "prev" -> playbackController.skipPrevious()
                "seek" -> if (posMs != null) playbackController.seekTo(posMs)
            }
        }
        connectScope.launch {
            authStore.session.collect { session ->
                val override = connectClient.getRoomOverride()
                val key = CadenceConnectClient.computeAccountKey(session, override)
                if (key.isNotEmpty()) {
                    connectClient.connect(accountKey = key)
                } else {
                    connectClient.disconnect()
                }
            }
        }
        connectScope.launch {
            playbackController.currentTrack.collect { track ->
                connectClient.publishState(
                    track = track,
                    isPlaying = playbackController.isPlaying.value,
                    positionMs = playbackController.positionMs.value,
                )
            }
        }
        connectScope.launch {
            playbackController.isPlaying.collect { playing ->
                connectClient.publishState(
                    track = playbackController.currentTrack.value,
                    isPlaying = playing,
                    positionMs = playbackController.positionMs.value,
                )
            }
        }
    }
}

class CadenceApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { container.okHttpClient }))
            }
            .build()
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NewPipe.init(NewPipeDownloaderImpl(container.okHttpClient))
        createNotificationChannels()
        appScope.launch {
            container.authStore.initialize()
            container.settingsRepository.initialize()
            runCatching {
                container.playbackCache.keys.toList()
                    .filter { it.startsWith("audio_v2_") }
                    .forEach { container.playbackCache.removeResource(it) }
            }
        }
        AutoDownloadWorker.schedule(this)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CadenceDownloadService.CHANNEL_ID,
                getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }
}
