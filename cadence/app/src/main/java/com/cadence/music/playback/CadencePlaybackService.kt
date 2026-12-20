package com.cadence.music.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.cadence.music.CadenceApplication
import com.cadence.music.MainActivity
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.SearchFilter
import com.cadence.music.data.model.Track
import com.cadence.music.data.repo.DataCapEvaluator
import com.cadence.music.network.stream.SelectedStreamInfo
import com.cadence.music.network.stream.StreamSelector
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
class CadencePlaybackService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var crossfadePlayer: ExoPlayer
    private var mediaLibrarySession: MediaLibrarySession? = null
    private val retryCountByTrack = ConcurrentHashMap<String, Int>()
    private val videoRetryCountByTrack = ConcurrentHashMap<String, Int>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val appContainer by lazy { (application as CadenceApplication).container }

    companion object {
        const val CMD_SET_VIDEO_ENABLED = "com.cadence.music.SET_VIDEO_ENABLED"
        const val ARG_VIDEO_ENABLED = "video_enabled"
        const val ROOT_ID = "cadence_root"
        const val HOME_ID = "cadence_home"
        const val LIKED_ID = "cadence_liked"
        const val DOWNLOADS_ID = "cadence_downloads"

        val selectedStreamsByTrack = ConcurrentHashMap<String, SelectedStreamInfo>()
    }

    override fun onCreate() {
        super.onCreate()
        val settings = appContainer.settingsRepository.settings.value
        val bp = settings.bufferProfile

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bp.minBufferMs,
                bp.maxBufferMs,
                bp.playbackBufferMs,
                bp.rebufferMs,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioDataSourceFactory = ResolvingDataSource.Factory(
            appContainer.dataSourceFactory.createCacheReadOnlyFactory()
        ) { dataSpec ->
            resolveDataSpec(dataSpec, isVideo = false)
        }

        val videoDataSourceFactory = ResolvingDataSource.Factory(
            appContainer.dataSourceFactory.createVideoCacheFactory()
        ) { dataSpec ->
            resolveDataSpec(dataSpec, isVideo = true)
        }

        val fastFailLoadPolicy = object : DefaultLoadErrorHandlingPolicy(1) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val cause = loadErrorInfo.exception
                if (cause is HttpDataSource.InvalidResponseCodeException && cause.responseCode == 403) {
                    return C.TIME_UNSET
                }
                return if (loadErrorInfo.errorCount <= 1) 400L else C.TIME_UNSET
            }
        }

        val audioSourceFactory = ProgressiveMediaSource.Factory(audioDataSourceFactory)
            .setLoadErrorHandlingPolicy(fastFailLoadPolicy)
        val videoSourceFactory = ProgressiveMediaSource.Factory(videoDataSourceFactory)
            .setLoadErrorHandlingPolicy(fastFailLoadPolicy)

        val mediaSourceFactory = object : MediaSource.Factory {
            private val defaultFactory = DefaultMediaSourceFactory(audioDataSourceFactory)

            override fun setDrmSessionManagerProvider(
                drmSessionManagerProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider,
            ) = apply { defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider) }

            override fun setLoadErrorHandlingPolicy(
                loadErrorHandlingPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy,
            ) = apply { defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy) }

            override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_OTHER)

            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val videoId = mediaItem.mediaId
                val isVideoRequest = mediaItem.localConfiguration?.uri?.host == "video"
                val audioItem = mediaItem.buildUpon()
                    .setUri(if (isVideoRequest) "cadence://video/$videoId" else "cadence://audio/$videoId")
                    .setCustomCacheKey("audio_v3_$videoId")
                    .build()
                val audioSource = audioSourceFactory.createMediaSource(audioItem)

                val settings = appContainer.settingsRepository.settings.value
                val netState = appContainer.networkMonitor.current()
                val isCell = netState.effectiveCellular(settings.treatMeteredWifiAsCellular)
                val wantVideo = isVideoRequest &&
                    !(isCell && settings.audioOnlyOnCellular) &&
                    !settings.offlineOnlyMode
                if (!wantVideo) return audioSource

                val videoItem = mediaItem.buildUpon()
                    .setUri("cadence://video/$videoId")
                    .setCustomCacheKey("video_$videoId")
                    .build()
                val videoSource = videoSourceFactory.createMediaSource(videoItem)
                return MergingMediaSource(audioSource, videoSource)
            }
        }

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val delegate = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(appContainer.visualizerSink)))
                    .build()
                return object : ForwardingAudioSink(delegate) {
                    override fun handleBuffer(
                        buffer: java.nio.ByteBuffer,
                        presentationTimeUs: Long,
                        encodedAccessUnitCount: Int,
                    ): Boolean {
                        appContainer.visualizerSink.updateLatencyEstimate(
                            presentationTimeUs = presentationTimeUs,
                            heardPositionUs = super.getCurrentPositionUs(false),
                        )
                        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                    }

                    override fun flush() {
                        appContainer.visualizerSink.clearBuffer()
                        super.flush()
                    }

                    override fun reset() {
                        appContainer.visualizerSink.clearBuffer()
                        super.reset()
                    }
                }
            }
        }

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        crossfadePlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                appContainer.audioEffectsManager.attachToSession(audioSessionId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET && player.audioSessionId > 0) {
                    appContainer.audioEffectsManager.attachToSession(player.audioSessionId)
                }
                updatePlaybackLocks(
                    isPlaying ||
                        player.playbackState == Player.STATE_BUFFERING ||
                        (player.playbackState == Player.STATE_ENDED && appContainer.settingsRepository.settings.value.endlessRadioEnabled)
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET && player.audioSessionId > 0) {
                    appContainer.audioEffectsManager.attachToSession(player.audioSessionId)
                }
                if (playbackState == Player.STATE_READY) {
                    player.currentMediaItem?.mediaId?.let {
                        retryCountByTrack.remove(it)
                        videoRetryCountByTrack.remove(it)
                        appContainer.streamResolver.clearFailedClients(it)
                    }
                }
                updatePlaybackLocks(
                    player.isPlaying ||
                        playbackState == Player.STATE_BUFFERING ||
                        (playbackState == Player.STATE_ENDED && appContainer.settingsRepository.settings.value.endlessRadioEnabled)
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                val mediaId = player.currentMediaItem?.mediaId ?: return
                Log.e("CadencePlayback", "Playback error on $mediaId (${error.errorCodeName}): ${error.cause?.message}", error)

                val isCurrentItemVideo = player.currentMediaItem?.localConfiguration?.uri?.host == "video" ||
                    appContainer.playbackController.isVideoMode.value
                if (isCurrentItemVideo) {
                    val videoAttempts = videoRetryCountByTrack[mediaId] ?: 0
                    val failedVideoClient = selectedStreamsByTrack[mediaId]?.video?.sourceClient
                        ?: selectedStreamsByTrack[mediaId]?.audio?.sourceClient
                    appContainer.streamResolver.markClientFailed(mediaId, failedVideoClient)
                    runCatching { appContainer.playbackCache.removeResource("video_$mediaId") }
                    selectedStreamsByTrack.remove(mediaId)

                    if (videoAttempts < 3) {
                        videoRetryCountByTrack[mediaId] = videoAttempts + 1
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        player.seekTo(pos)
                        player.prepare()
                        player.play()
                    } else {
                        videoRetryCountByTrack.remove(mediaId)
                        appContainer.playbackController.fallbackToAudioOnlyAndRetry()
                    }
                    return
                }

                val attempts = retryCountByTrack[mediaId] ?: 0
                val failedClient = selectedStreamsByTrack[mediaId]?.audio?.sourceClient
                appContainer.streamResolver.markClientFailed(mediaId, failedClient)
                runCatching { appContainer.playbackCache.removeResource("audio_v3_$mediaId") }
                selectedStreamsByTrack.remove(mediaId)

                if (attempts < 3) {
                    retryCountByTrack[mediaId] = attempts + 1
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    player.seekTo(pos)
                    player.prepare()
                    player.play()
                } else {
                    retryCountByTrack.remove(mediaId)
                    val isAutoAdvanceError = error.errorCode != PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
                        error.errorCode != PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
                    if (isAutoAdvanceError && player.hasNextMediaItem()) {
                        Log.w("CadencePlayback", "Exhausted retries on $mediaId; skipping to next track")
                        player.seekToNextMediaItem()
                        player.playWhenReady = true
                        player.prepare()
                        player.play()
                    } else {
                        Log.w("CadencePlayback", "Exhausted retries on $mediaId; stopping instead of skipping unresolved track")
                    }
                }
            }
        })

        // Apply live playback parameters when settings change
        serviceScope.launch {
            appContainer.settingsRepository.settings.collect { s ->
                player.skipSilenceEnabled = s.skipSilence
                player.playbackParameters = PlaybackParameters(s.playbackSpeed, s.playbackPitch)
                crossfadePlayer.skipSilenceEnabled = false
                crossfadePlayer.playbackParameters = PlaybackParameters(s.playbackSpeed, s.playbackPitch)
            }
        }

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(sessionActivityIntent)
            .build()

        appContainer.playbackController.bindPlayer(player, crossfadePlayer)
    }

    private fun resolveDataSpec(dataSpec: DataSpec, isVideo: Boolean): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != "cadence") return dataSpec
        val videoId = uri.lastPathSegment ?: return dataSpec

        // Fast-path: play directly from DownloadCache (only when 100% completed) or PlaybackCache when offline
        val cacheKey = "audio_v3_$videoId"
        val downloadKey = "audio_v2_$videoId"
        val isCompletedDownload = !isVideo && runBlocking(Dispatchers.IO) {
            appContainer.database.downloadDao().get(videoId)?.state == 2
        }
        val inDownloadCache = isCompletedDownload && runCatching { appContainer.downloadCache.getCachedBytes(downloadKey, 0L, 1L) > 0L }.getOrDefault(false)
        val inPlaybackCache = !isVideo && runCatching { appContainer.playbackCache.getCachedBytes(cacheKey, 0L, 1L) > 0L }.getOrDefault(false)
        val settings = appContainer.settingsRepository.settings.value
        val netState = appContainer.networkMonitor.current()
        val isOffline = !netState.isConnected || settings.offlineOnlyMode

        if (inDownloadCache || (isOffline && inPlaybackCache)) {
            appContainer.playbackController.onStreamSelected(
                videoId,
                SelectedStreamInfo(
                    audio = null,
                    video = null,
                    isFromCache = true,
                    blockedReason = if (inDownloadCache) "OFFLINE • DOWNLOADED" else "OFFLINE • CACHED",
                ),
                null,
            )
            return dataSpec.buildUpon()
                .setUri(Uri.parse("https://cached.cadence.local/audio/$videoId"))
                .setKey(if (inDownloadCache) downloadKey else cacheKey)
                .build()
        }

        val forceRefresh = selectedStreamsByTrack[videoId] == null || (retryCountByTrack[videoId] ?: 0) > 0
        val streams = runBlocking(Dispatchers.IO) {
            appContainer.streamResolver.resolve(videoId, forceRefresh = forceRefresh)
                ?: run {
                    appContainer.streamResolver.clearFailedClients(videoId)
                    appContainer.streamResolver.resolve(videoId, forceRefresh = true)
                }
        } ?: throw java.io.IOException("No playable stream resolved for $videoId")

        val periodBytes = if (settings.cellularCapPeriod != com.cadence.music.data.model.DataCapPeriod.OFF) {
            runBlocking(Dispatchers.IO) {
                appContainer.dataUsageRepository.getPeriodCellularBytes(settings.cellularCapPeriod)
            }
        } else {
            0L
        }
        val capStatus = DataCapEvaluator.evaluate(periodBytes, settings)
        val wantVideo = isVideo || appContainer.playbackController.isVideoMode.value

        val selected = StreamSelector.select(
            streams = streams,
            settings = settings,
            networkState = netState,
            capStatus = capStatus,
            wantVideo = wantVideo,
        )
        selectedStreamsByTrack[videoId] = selected
        appContainer.playbackController.onStreamSelected(videoId, selected, streams.loudnessDb)

        val targetUrl = if (isVideo) {
            selected.video?.url ?: run {
                appContainer.playbackController.fallbackToAudioOnly()
                return dataSpec
            }
        } else {
            selected.audio?.url ?: return dataSpec
        }

        val sourceClient = if (isVideo) selected.video?.sourceClient else selected.audio?.sourceClient
        val ua = appContainer.streamResolver.userAgentForClient(sourceClient)
        val contentLen = if (!isVideo) {
            selected.audio?.contentLength?.takeIf { it > 0L }
                ?: Uri.parse(targetUrl).getQueryParameter("clen")?.toLongOrNull()
                ?: -1L
        } else {
            -1L
        }
        if (!isVideo && contentLen > 0L) {
            runCatching {
                val mutations = ContentMetadataMutations()
                ContentMetadataMutations.setContentLength(mutations, contentLen)
                appContainer.playbackCache.applyContentMetadataMutations(cacheKey, mutations)
            }
        }

        val builder = dataSpec.buildUpon()
            .setUri(Uri.parse(targetUrl))
            .setHttpRequestHeaders(mapOf("User-Agent" to ua))
        if (!isVideo && dataSpec.position > 0L && dataSpec.length == C.LENGTH_UNSET.toLong() && contentLen > dataSpec.position) {
            builder.setLength(contentLen - dataSpec.position)
        }
        return builder.build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = mediaLibrarySession?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        updatePlaybackLocks(false)
        appContainer.dataUsageRepository.flushAsync()
        runCatching { crossfadePlayer.release() }
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updatePlaybackLocks(acquire: Boolean) {
        if (acquire) {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Cadence::PlaybackWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Cadence::PlaybackWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            runCatching { if (wakeLock?.isHeld == false) wakeLock?.acquire(60 * 60 * 1000L) }
            runCatching { if (wifiLock?.isHeld == false) wifiLock?.acquire() }
        } else {
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
            runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        }
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(SessionCommand(CMD_SET_VIDEO_ENABLED, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == CMD_SET_VIDEO_ENABLED) {
                val enabled = args.getBoolean(ARG_VIDEO_ENABLED, false)
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
                    .build()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder()
                .setMediaId(ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Cadence")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return serviceScope.future(Dispatchers.IO) {
                val items = when (parentId) {
                    ROOT_ID -> listOf(
                        browsableFolder(HOME_ID, "Quick Picks & Home"),
                        browsableFolder(LIKED_ID, "Liked Songs"),
                        browsableFolder(DOWNLOADS_ID, "Offline Downloads"),
                    )
                    HOME_ID -> {
                        val feed = appContainer.ytmClient.getHome()
                        feed.sections.flatMap { it.items }.mapNotNull { item ->
                            when (item) {
                                is BrowseItem.SongItem -> item.track.toPlayableMediaItem()
                                is BrowseItem.VideoItem -> item.track.toPlayableMediaItem()
                                else -> null
                            }
                        }
                    }
                    LIKED_ID -> {
                        val detail = appContainer.ytmClient.getPlaylist("VLLM")
                        detail.tracks.map { it.toPlayableMediaItem() }
                    }
                    DOWNLOADS_ID -> {
                        val downloads = appContainer.database.downloadDao().observeCompleted().first()
                        downloads.map { dl ->
                            Track(
                                id = dl.trackId,
                                title = dl.title,
                                artists = listOf(dl.artist),
                                durationMs = dl.durationMs,
                                thumbnailUrl = dl.thumbnailUrl,
                            ).toPlayableMediaItem()
                        }
                    }
                    else -> emptyList()
                }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            session.notifySearchResultChanged(browser, query, 10, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return serviceScope.future(Dispatchers.IO) {
                val res = appContainer.ytmClient.search(query, SearchFilter.SONGS)
                val items = res.sections.flatMap { it.items }.mapNotNull { item ->
                    when (item) {
                        is BrowseItem.SongItem -> item.track.toPlayableMediaItem()
                        is BrowseItem.VideoItem -> item.track.toPlayableMediaItem()
                        else -> null
                    }
                }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
        }
    }
}

fun Track.toPlayableMediaItem(videoMode: Boolean = false): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artistDisplay)
        .setAlbumTitle(album)
        .setArtworkUri(Uri.parse(highResThumbnailUrl))
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(if (videoMode) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
        .build()

    val host = if (videoMode) "video" else "audio"
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri("cadence://$host/$id")
        .setCustomCacheKey("audio_v3_$id")
        .setMediaMetadata(meta)
        .build()
}

private fun browsableFolder(id: String, title: String): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setIsBrowsable(true)
        .setIsPlayable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(meta)
        .build()
}
