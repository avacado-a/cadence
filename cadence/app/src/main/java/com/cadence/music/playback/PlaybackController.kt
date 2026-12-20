package com.cadence.music.playback

import android.content.ComponentName
import android.content.Context
import androidx.annotation.OptIn
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.cadence.music.data.db.CadenceDatabase
import com.cadence.music.data.db.PlayHistoryEventEntity
import com.cadence.music.data.db.QueueStateEntity
import com.cadence.music.data.db.TrackEntity
import com.cadence.music.data.model.LikeStatus
import com.cadence.music.data.model.SyncedLyrics
import com.cadence.music.data.model.Track
import com.cadence.music.data.prefs.SettingsRepository
import com.cadence.music.data.repo.DataCapEvaluator
import com.cadence.music.data.repo.NetworkMonitor
import com.cadence.music.network.lyrics.LyricsRepository
import com.cadence.music.network.sponsorblock.SkipSegment
import com.cadence.music.network.sponsorblock.SponsorBlockClient
import com.cadence.music.network.stream.SelectedStreamInfo
import com.cadence.music.network.stream.StreamResolver
import com.cadence.music.network.stream.StreamSelector
import com.cadence.music.network.ytm.PlaybackTrackingInfo
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.widget.CadenceWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class SleepTimerState(
    val active: Boolean = false,
    val endOfTrack: Boolean = false,
    val remainingMs: Long = 0L,
)

@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val database: CadenceDatabase,
    private val networkMonitor: NetworkMonitor,
    private val ytmClient: YtmClient,
    private val streamResolver: StreamResolver,
    private val lyricsRepository: LyricsRepository,
    private val sponsorBlockClient: SponsorBlockClient,
    private val audioEffectsManager: CadenceAudioEffectsManager,
    private val playbackCache: SimpleCache,
    private val dataSourceFactory: CadenceDataSourceFactory,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true }

    private var exoPlayer: ExoPlayer? = null
    private var crossfadePlayer: ExoPlayer? = null
    private var mediaController: MediaController? = null
    private var crossfadeJob: Job? = null
    private var prewarmedNextIndex: Int = -1
    private var prewarmedNextTrackId: String? = null
    private var isCrossfading: Boolean = false
    private var isHandingOffCrossfade: Boolean = false
    private var prefetchJob: Job? = null
    @Volatile private var activeCacheWriter: CacheWriter? = null
    @Volatile private var activePrefetchVideoId: String? = null

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _bufferedPositionMs = MutableStateFlow(0L)
    val bufferedPositionMs: StateFlow<Long> = _bufferedPositionMs.asStateFlow()

    private val _cachedPercent = MutableStateFlow(0)
    val cachedPercent: StateFlow<Int> = _cachedPercent.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _isVideoMode = MutableStateFlow(false)
    val isVideoMode: StateFlow<Boolean> = _isVideoMode.asStateFlow()

    private val _streamInfo = MutableStateFlow<SelectedStreamInfo?>(null)
    val streamInfo: StateFlow<SelectedStreamInfo?> = _streamInfo.asStateFlow()

    private val _lyrics = MutableStateFlow<SyncedLyrics?>(null)
    val lyrics: StateFlow<SyncedLyrics?> = _lyrics.asStateFlow()

    private val _relatedTracks = MutableStateFlow<List<Track>>(emptyList())
    val relatedTracks: StateFlow<List<Track>> = _relatedTracks.asStateFlow()

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    private val _skippedSegmentUndo = MutableStateFlow<SkipSegment?>(null)
    val skippedSegmentUndo: StateFlow<SkipSegment?> = _skippedSegmentUndo.asStateFlow()

    private val _queueSourceLabel = MutableStateFlow("Radio")
    val queueSourceLabel: StateFlow<String> = _queueSourceLabel.asStateFlow()

    private val _autoplayStartIndex = MutableStateFlow<Int?>(null)
    val autoplayStartIndex: StateFlow<Int?> = _autoplayStartIndex.asStateFlow()

    private val _isRefreshingRadio = MutableStateFlow(false)
    val isRefreshingRadio: StateFlow<Boolean> = _isRefreshingRadio.asStateFlow()

    private val _isPipMode = MutableStateFlow(false)
    val isInPipModeFlow: StateFlow<Boolean> = _isPipMode.asStateFlow()
    var isInPipMode: Boolean
        get() = _isPipMode.value
        set(value) { _isPipMode.value = value }

    private var activeSegments: List<SkipSegment> = emptyList()
    private val skippedSegmentStarts = mutableSetOf<Long>()
    private var currentTrackingInfo: PlaybackTrackingInfo? = null
    private var currentCpn: String = ""
    private var watchtimeReported = false
    private var lastWatchtimeBucket = 0
    private var watchtimeFinalSent = false
    private var radioSeedTrackId: String? = null
    private var radioPlaylistId: String? = null
    private var radioContinuation: String? = null
    private var sleepJob: Job? = null
    private var wasVideoBeforeBackground = false
    private var pendingAutoPlay = false
    private var lastActivatedId: String? = null
    private var lastActivatedTimeMs: Long = 0L

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                if (settingsRepo.settings.value.autoDropVideoOnBackground && !isInPipMode && _isVideoMode.value) {
                    wasVideoBeforeBackground = true
                    setVideoTrackDisabled(true)
                }
            }

            override fun onStart(owner: LifecycleOwner) {
                if (wasVideoBeforeBackground && _isVideoMode.value) {
                    wasVideoBeforeBackground = false
                    setVideoTrackDisabled(false)
                }
            }
        })

        scope.launch {
            while (isActive) {
                exoPlayer?.let { p ->
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    _positionMs.value = pos
                    val dur = p.duration.takeIf { it > 0 } ?: _currentTrack.value?.durationMs ?: 0L
                    _durationMs.value = dur
                    val buf = p.bufferedPosition.coerceAtLeast(pos)
                    _bufferedPositionMs.value = buf
                    val trackId = _currentTrack.value?.id
                    val contentLen = _streamInfo.value?.audio?.contentLength ?: -1L
                    _cachedPercent.value = computeCachedPercent(trackId, contentLen, buf, dur)
                    checkSponsorBlock(pos)
                    checkWatchtimeSync(pos, dur)
                    applyCrossfadeIfNeeded(p, pos, dur)
                }
                delay(250L)
            }
        }
    }

    fun getPlayerForVideoSurface(): Player? = exoPlayer

    fun ensureServiceConnected() {
        if (mediaController != null) return
        scope.launch {
            val token = SessionToken(context, ComponentName(context, CadencePlaybackService::class.java))
            mediaController = runCatching {
                MediaController.Builder(context, token).buildAsync().await()
            }.getOrNull()
        }
    }

    fun bindPlayer(player: ExoPlayer, secondaryPlayer: ExoPlayer? = null) {
        exoPlayer = player
        crossfadePlayer = secondaryPlayer
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
                if (!isPlaying && !isHandingOffCrossfade && player.playbackState != Player.STATE_BUFFERING) {
                    cancelCrossfade()
                }
                CadenceWidgetUpdater.updateAll(context)
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (!isHandingOffCrossfade) {
                    cancelCrossfade()
                }
                if (!_sleepTimer.value.active && player.volume != 1f) {
                    player.volume = 1f
                }
                player.skipSilenceEnabled = settingsRepo.settings.value.skipSilence
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    reportCurrentWatchtimeFinal(state = "ended")
                }
                val isItemVideo = mediaItem?.localConfiguration?.uri?.host == "video"
                _isVideoMode.value = isItemVideo
                setVideoTrackDisabled(!isItemVideo)
                val idx = player.currentMediaItemIndex
                _currentIndex.value = idx
                val track = _queue.value.getOrNull(idx)
                _currentTrack.value = track
                if (track != null) {
                    onTrackBecameActive(track)
                }
                if (_sleepTimer.value.active && _sleepTimer.value.endOfTrack &&
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                ) {
                    player.pause()
                    cancelSleepTimer()
                } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && player.playWhenReady) {
                    player.play()
                }
                CadenceWidgetUpdater.updateAll(context)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _isBuffering.value = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY && (pendingAutoPlay || (player.playWhenReady && !player.isPlaying))) {
                    pendingAutoPlay = false
                    player.playWhenReady = true
                    player.play()
                }
                if (playbackState == Player.STATE_ENDED) {
                    reportCurrentWatchtimeFinal(state = "ended")
                    if (settingsRepo.settings.value.endlessRadioEnabled) {
                        loadMoreRadioIfNeeded()
                    }
                }
            }
        })
        restoreSavedQueue()
    }

    fun playTrack(
        track: Track,
        newQueue: List<Track> = listOf(track),
        startIndex: Int = 0,
        sourceLabel: String? = null,
    ) {
        ensureServiceConnected()
        cancelPrefetch()
        cancelCrossfade()
        val list = if (newQueue.isEmpty()) listOf(track) else newQueue
        val idx = startIndex.coerceIn(0, list.lastIndex)
        radioSeedTrackId = list[idx].id
        radioPlaylistId = null
        radioContinuation = null
        if (list.size <= 1) {
            _queueSourceLabel.value = sourceLabel ?: "Radio • ${track.title}"
            _autoplayStartIndex.value = 1
            if (_shuffleEnabled.value) {
                _shuffleEnabled.value = false
                exoPlayer?.shuffleModeEnabled = false
            }
        } else {
            _queueSourceLabel.value = sourceLabel ?: "Playlist"
            _autoplayStartIndex.value = list.size
        }
        _queue.value = list
        _currentIndex.value = idx
        _currentTrack.value = list[idx]
        _isVideoMode.value = false
        _isBuffering.value = true
        pendingAutoPlay = true

        val p = exoPlayer
        if (p != null) {
            p.setMediaItems(list.map { it.toPlayableMediaItem(videoMode = false) }, idx, 0L)
            p.playWhenReady = true
            p.prepare()
            p.play()
        } else {
            scope.launch {
                val token = SessionToken(context, ComponentName(context, CadencePlaybackService::class.java))
                mediaController = runCatching {
                    MediaController.Builder(context, token).buildAsync().await()
                }.getOrNull()
                delay(200)
                exoPlayer?.let { bound ->
                    bound.setMediaItems(list.map { it.toPlayableMediaItem(videoMode = false) }, idx, 0L)
                    bound.playWhenReady = true
                    bound.prepare()
                    bound.play()
                }
            }
        }
        onTrackBecameActive(list[idx])
        persistQueue()
    }

    fun togglePlayPause() {
        ensureServiceConnected()
        val p = exoPlayer ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_IDLE || p.playerError != null) {
                _currentTrack.value?.id?.let { streamResolver.clearFailedClients(it) }
                p.prepare()
            }
            p.playWhenReady = true
            p.play()
        }
    }

    fun skipNext() {
        reportCurrentWatchtimeFinal(state = "paused")
        cancelPrefetch()
        cancelCrossfade()
        exoPlayer?.let { p ->
            if (p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                if (p.playbackState == Player.STATE_IDLE || p.playerError != null) {
                    p.prepare()
                }
                p.playWhenReady = true
                p.play()
            } else if (settingsRepo.settings.value.endlessRadioEnabled) {
                loadMoreRadioIfNeeded()
            }
        }
    }

    fun skipPrevious() {
        cancelPrefetch()
        cancelCrossfade()
        exoPlayer?.let { p ->
            if (p.currentPosition > 4000L || !p.hasPreviousMediaItem()) {
                p.seekTo(0L)
            } else {
                p.seekToPreviousMediaItem()
            }
            if (p.playbackState == Player.STATE_IDLE || p.playerError != null) {
                p.prepare()
            }
            p.playWhenReady = true
            p.play()
        }
    }

    fun seekTo(posMs: Long) {
        cancelCrossfade()
        exoPlayer?.seekTo(posMs.coerceAtLeast(0L))
        _positionMs.value = posMs
    }

    fun toggleShuffle() {
        val next = !_shuffleEnabled.value
        _shuffleEnabled.value = next
        exoPlayer?.shuffleModeEnabled = next
        persistQueue()
    }

    fun cycleRepeatMode() {
        val next = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatMode.value = next
        exoPlayer?.repeatMode = next
        persistQueue()
    }

    fun jumpToQueueIndex(index: Int) {
        if (index !in _queue.value.indices) return
        if (index != _currentIndex.value) {
            reportCurrentWatchtimeFinal(state = "paused")
        }
        cancelPrefetch()
        cancelCrossfade()
        exoPlayer?.let { p ->
            p.seekTo(index, 0L)
            p.playWhenReady = true
            if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
                p.prepare()
            }
            p.play()
        }
    }

    fun addToQueueNext(track: Track) {
        val p = exoPlayer ?: return
        cancelPrefetch(track.id)
        cancelCrossfade()
        val cur = _queue.value.toMutableList()
        val insertAt = (_currentIndex.value + 1).coerceIn(0, cur.size)
        _autoplayStartIndex.value?.let { autoStart ->
            if (insertAt <= autoStart) {
                _autoplayStartIndex.value = autoStart + 1
            }
        }
        cur.add(insertAt, track)
        _queue.value = cur
        p.addMediaItem(insertAt, track.toPlayableMediaItem(videoMode = false))
        persistQueue()

        val nearEnd = p.duration > 0 && (p.duration - p.currentPosition) in 0..1200L
        if (p.playbackState == Player.STATE_ENDED || p.playbackState == Player.STATE_IDLE || nearEnd) {
            p.seekTo(insertAt, 0L)
            p.playWhenReady = true
            p.prepare()
            p.play()
        } else {
            prefetchUpcoming()
        }
    }

    fun addToQueueEnd(track: Track) {
        val p = exoPlayer ?: return
        cancelPrefetch(track.id)
        val cur = _queue.value.toMutableList()
        val autoStart = _autoplayStartIndex.value
        val minInsert = (_currentIndex.value + 1).coerceIn(0, cur.size)
        val insertAt = if (autoStart != null) autoStart.coerceIn(minInsert, cur.size) else cur.size
        cur.add(insertAt, track)
        _queue.value = cur
        p.addMediaItem(insertAt, track.toPlayableMediaItem(videoMode = false))
        _autoplayStartIndex.value = (insertAt + 1).coerceAtMost(cur.size)
        persistQueue()
    }

    fun moveQueueItem(from: Int, to: Int) {
        val p = exoPlayer ?: return
        val cur = _queue.value.toMutableList()
        if (from !in cur.indices || to !in cur.indices || from == to) return
        cancelPrefetch()
        cancelCrossfade()
        _autoplayStartIndex.value?.let { autoStart ->
            when {
                from >= autoStart && to < autoStart -> _autoplayStartIndex.value = (autoStart + 1).coerceAtMost(cur.size)
                from < autoStart && to >= autoStart -> _autoplayStartIndex.value = (autoStart - 1).coerceAtLeast(1)
            }
        }
        val item = cur.removeAt(from)
        cur.add(to, item)
        _queue.value = cur
        p.moveMediaItem(from, to)
        _currentIndex.value = p.currentMediaItemIndex
        persistQueue()
    }

    fun removeQueueItem(index: Int) {
        val p = exoPlayer ?: return
        val cur = _queue.value.toMutableList()
        if (index !in cur.indices || cur.size <= 1) return
        _autoplayStartIndex.value?.let { autoStart ->
            if (index < autoStart) {
                _autoplayStartIndex.value = (autoStart - 1).coerceAtLeast(1)
            }
        }
        cur.removeAt(index)
        _queue.value = cur
        p.removeMediaItem(index)
        _currentIndex.value = p.currentMediaItemIndex
        persistQueue()
    }

    fun toggleVideoMode(enableVideo: Boolean) {
        val track = _currentTrack.value ?: return
        val p = exoPlayer ?: return
        if (_isVideoMode.value == enableVideo) return

        if (enableVideo) {
            _isVideoMode.value = true
            scope.launch {
                val counterpartId = track.counterpartVideoId?.takeIf { it.isNotBlank() && it != track.id }
                val counterpartStreams = counterpartId?.let {
                    withContext(Dispatchers.IO) { streamResolver.resolve(it) }
                }
                if (_currentTrack.value?.id != track.id || !_isVideoMode.value) return@launch
                if (counterpartStreams != null && counterpartStreams.videoFormats.isNotEmpty()) {
                    applyVideoModeSwitch(track, p, enableVideo = true, useCounterpart = true)
                    return@launch
                }

                val sameStreams = withContext(Dispatchers.IO) { streamResolver.resolve(track.id) }
                if (_currentTrack.value?.id != track.id || !_isVideoMode.value) return@launch
                if (sameStreams != null && sameStreams.videoFormats.isNotEmpty()) {
                    applyVideoModeSwitch(track, p, enableVideo = true, useCounterpart = false)
                } else {
                    _isVideoMode.value = false
                }
            }
            return
        }

        _isVideoMode.value = false
        applyVideoModeSwitch(track, p, enableVideo = false, useCounterpart = true)
    }

    private fun applyVideoModeSwitch(
        track: Track,
        p: ExoPlayer,
        enableVideo: Boolean,
        useCounterpart: Boolean = true,
    ) {
        val pos = p.currentPosition.coerceAtLeast(0L)
        val wasPlaying = p.isPlaying
        setVideoTrackDisabled(!enableVideo)

        val counterpartId = track.counterpartVideoId
        if (useCounterpart && !counterpartId.isNullOrBlank() && counterpartId != track.id) {
            val swapped = track.copy(
                id = counterpartId,
                counterpartVideoId = track.id,
                isVideo = enableVideo,
            )
            val updatedQueue = _queue.value.toMutableList()
            val idx = _currentIndex.value
            if (idx in updatedQueue.indices) {
                updatedQueue[idx] = swapped
                _queue.value = updatedQueue
                _currentTrack.value = swapped
                p.replaceMediaItem(idx, swapped.toPlayableMediaItem(videoMode = enableVideo))
                p.seekTo(idx, pos)
                p.prepare()
                if (wasPlaying) {
                    p.playWhenReady = true
                    p.play()
                }
                onTrackBecameActive(swapped)
                return
            }
        }

        // Same stream video toggle: rebuild MergingMediaSource with cadence://video or cadence://audio
        val idx = _currentIndex.value
        if (idx in _queue.value.indices) {
            val updated = track.copy(isVideo = enableVideo)
            _currentTrack.value = updated
            p.replaceMediaItem(idx, updated.toPlayableMediaItem(videoMode = enableVideo))
            p.seekTo(idx, pos)
            p.prepare()
            if (wasPlaying) {
                p.playWhenReady = true
                p.play()
            }
        }
    }

    fun fallbackToAudioOnly() {
        fallbackToAudioOnlyAndRetry()
    }

    fun fallbackToAudioOnlyAndRetry() {
        scope.launch(Dispatchers.Main.immediate) {
            val track = _currentTrack.value ?: return@launch
            val p = exoPlayer ?: return@launch
            val idx = _currentIndex.value
            val pos = p.currentPosition.coerceAtLeast(0L)
            _isVideoMode.value = false
            setVideoTrackDisabled(true)
            if (idx in _queue.value.indices) {
                val updated = track.copy(isVideo = false)
                _currentTrack.value = updated
                p.replaceMediaItem(idx, updated.toPlayableMediaItem(videoMode = false))
                p.seekTo(idx, pos)
                p.playWhenReady = true
                p.prepare()
                p.play()
            }
        }
    }

    private fun cancelPrefetch(onlyIfVideoId: String? = null) {
        if (onlyIfVideoId == null || activePrefetchVideoId == onlyIfVideoId) {
            runCatching { activeCacheWriter?.cancel() }
            activeCacheWriter = null
            prefetchJob?.cancel()
            prefetchJob = null
            activePrefetchVideoId = null
        }
    }

    private fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        isCrossfading = false
        isHandingOffCrossfade = false
        prewarmedNextIndex = -1
        prewarmedNextTrackId = null
        crossfadePlayer?.let { cp ->
            cp.stop()
            cp.clearMediaItems()
            cp.volume = 0f
        }
        if (!_sleepTimer.value.active) {
            exoPlayer?.let {
                if (it.volume != 1f) it.volume = 1f
                it.skipSilenceEnabled = settingsRepo.settings.value.skipSilence
            }
        }
    }

    private fun applyCrossfadeIfNeeded(player: ExoPlayer, posMs: Long, durMs: Long) {
        if (_sleepTimer.value.active || !player.isPlaying) return
        val cfSec = settingsRepo.settings.value.crossfadeSeconds
        val cfMs = cfSec * 1000L
        if (cfSec <= 0 || durMs <= cfMs + 3000L || !player.hasNextMediaItem()) {
            if (!isCrossfading && player.volume != 1f) player.volume = 1f
            return
        }

        val cp = crossfadePlayer ?: return
        val nextIdx = player.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET) return
        val nextTrack = _queue.value.getOrNull(nextIdx) ?: return
        val remaining = durMs - posMs

        // 1. Pre-warm next track on crossfadePlayer 5 seconds before crossfade starts
        if (remaining <= cfMs + 5000L && (prewarmedNextIndex != nextIdx || prewarmedNextTrackId != nextTrack.id) && !isCrossfading) {
            cancelPrefetch(nextTrack.id)
            prewarmedNextIndex = nextIdx
            prewarmedNextTrackId = nextTrack.id
            cp.skipSilenceEnabled = false
            cp.setMediaItem(nextTrack.toPlayableMediaItem(videoMode = false))
            cp.volume = 0f
            cp.prepare()
        }

        // 2. Start true overlapping equal-power crossfade once next track is ready
        if (remaining in 300L..cfMs && !isCrossfading &&
            prewarmedNextIndex == nextIdx && prewarmedNextTrackId == nextTrack.id &&
            cp.playbackState == Player.STATE_READY
        ) {
            isCrossfading = true
            player.skipSilenceEnabled = false
            val actualFadeMs = remaining.coerceIn(500L, cfMs)
            crossfadeJob = scope.launch {
                cp.volume = 0f
                cp.play()
                val startTime = System.currentTimeMillis()
                while (isActive && isCrossfading) {
                    val elapsed = System.currentTimeMillis() - startTime
                    val t = (elapsed.toFloat() / actualFadeMs.toFloat()).coerceIn(0f, 1f)
                    val angle = t * (Math.PI / 2.0)
                    player.volume = kotlin.math.cos(angle).toFloat().coerceIn(0f, 1f)
                    cp.volume = kotlin.math.sin(angle).toFloat().coerceIn(0f, 1f)
                    if (t >= 1f) break
                    delay(30L)
                }
                if (isActive && isCrossfading) {
                    isHandingOffCrossfade = true
                    val handoffPos = cp.currentPosition.coerceAtLeast(0L)
                    cp.stop()
                    cp.clearMediaItems()
                    cp.volume = 0f
                    player.volume = 1f
                    player.seekTo(nextIdx, handoffPos)
                    player.playWhenReady = true
                    player.play()
                    player.skipSilenceEnabled = settingsRepo.settings.value.skipSilence
                    isCrossfading = false
                    prewarmedNextIndex = -1
                    isHandingOffCrossfade = false
                }
            }
        }
    }

    private fun setVideoTrackDisabled(disabled: Boolean) {
        val p = exoPlayer ?: return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disabled)
            .build()
    }

    fun toggleLikeCurrentTrack() {
        val track = _currentTrack.value ?: return
        val next = if (track.likeStatus == LikeStatus.LIKE) LikeStatus.INDIFFERENT else LikeStatus.LIKE
        setTrackLikeStatus(track, next)
    }

    fun setTrackLikeStatus(track: Track, nextStatus: LikeStatus) {
        val updated = track.copy(likeStatus = nextStatus)
        if (_currentTrack.value?.id == track.id) {
            _currentTrack.value = updated
        }
        _queue.value = _queue.value.map { if (it.id == track.id) updated else it }
        scope.launch(Dispatchers.IO) {
            database.trackDao().updateLikeStatus(track.id, nextStatus.name)
            ytmClient.setLikeStatus(track.id, nextStatus)
        }
        CadenceWidgetUpdater.updateAll(context)
    }

    fun startSleepTimer(minutes: Int, endOfTrack: Boolean = false) {
        sleepJob?.cancel()
        if (endOfTrack) {
            _sleepTimer.value = SleepTimerState(active = true, endOfTrack = true, remainingMs = 0L)
            return
        }
        val totalMs = minutes * 60_000L
        _sleepTimer.value = SleepTimerState(active = true, endOfTrack = false, remainingMs = totalMs)
        sleepJob = scope.launch {
            var remaining = totalMs
            while (remaining > 0L) {
                delay(1000L)
                remaining -= 1000L
                _sleepTimer.value = SleepTimerState(active = true, endOfTrack = false, remainingMs = remaining.coerceAtLeast(0L))
                if (remaining in 1..10_000L) {
                    exoPlayer?.volume = (remaining / 10_000f).coerceIn(0.05f, 1f)
                }
            }
            exoPlayer?.pause()
            exoPlayer?.volume = 1f
            _sleepTimer.value = SleepTimerState()
        }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        exoPlayer?.volume = 1f
        _sleepTimer.value = SleepTimerState()
    }

    fun undoLastSponsorSkip() {
        val seg = _skippedSegmentUndo.value ?: return
        _skippedSegmentUndo.value = null
        seekTo((seg.startMs - 500L).coerceAtLeast(0L))
    }

    fun nudgeLyricsOffset(deltaMs: Long) {
        val cur = _lyrics.value ?: return
        val nextOffset = cur.offsetMs + deltaMs
        _lyrics.value = cur.copy(offsetMs = nextOffset)
        scope.launch(Dispatchers.IO) {
            lyricsRepository.updateOffset(cur.trackId, nextOffset)
        }
    }

    fun onStreamSelected(videoId: String, info: SelectedStreamInfo, loudnessDb: Float?) {
        if (_currentTrack.value?.id == videoId) {
            _streamInfo.value = info
            audioEffectsManager.setTrackLoudness(loudnessDb)
        }
    }

    private fun onTrackBecameActive(track: Track) {
        val nowMs = System.currentTimeMillis()
        if (track.id == lastActivatedId && (nowMs - lastActivatedTimeMs) < 2500L) {
            return
        }
        cancelPrefetch(track.id)
        lastActivatedId = track.id
        lastActivatedTimeMs = nowMs

        _lyrics.value = null
        _streamInfo.value = CadencePlaybackService.selectedStreamsByTrack[track.id]
        activeSegments = emptyList()
        skippedSegmentStarts.clear()
        _skippedSegmentUndo.value = null
        currentCpn = generateCpn()
        watchtimeReported = false
        lastWatchtimeBucket = 0
        watchtimeFinalSent = false
        currentTrackingInfo = null

        val sNow = settingsRepo.settings.value
        if (!sNow.incognitoMode && sNow.syncHistoryToYtm) {
            scope.launch(Dispatchers.IO) {
                val resolved = runCatching { streamResolver.resolve(track.id) }.getOrNull()
                val tracking = if (resolved?.playbackTrackingUrl != null || resolved?.watchtimeTrackingUrl != null) {
                    PlaybackTrackingInfo(
                        playbackUrl = resolved.playbackTrackingUrl,
                        watchtimeUrl = resolved.watchtimeTrackingUrl,
                        loudnessDb = resolved.loudnessDb,
                    )
                } else {
                    ytmClient.getPlaybackTracking(track.id, currentCpn)
                }
                if (_currentTrack.value?.id == track.id) {
                    currentTrackingInfo = tracking
                    tracking?.loudnessDb?.let { audioEffectsManager.setTrackLoudness(it) }
                    tracking?.playbackUrl?.let { url ->
                        ytmClient.pingTrackingUrl(url, currentCpn, mapOf("state" to "playing", "rt" to "0", "cmt" to "0"))
                    }
                }
            }
        }

        scope.launch(Dispatchers.IO) {
            // 1. Save local history + play count (preserve existing playCount & likeStatus)
            val now = System.currentTimeMillis()
            val existing = database.trackDao().getById(track.id)
            val preservedLike = if (track.likeStatus != LikeStatus.INDIFFERENT) {
                track.likeStatus.name
            } else {
                existing?.likeStatus ?: LikeStatus.INDIFFERENT.name
            }
            if (preservedLike != track.likeStatus.name) {
                val parsedLike = runCatching { LikeStatus.valueOf(preservedLike) }.getOrDefault(LikeStatus.INDIFFERENT)
                if (_currentTrack.value?.id == track.id) {
                    _currentTrack.value = track.copy(likeStatus = parsedLike)
                }
            }
            database.trackDao().upsert(
                TrackEntity(
                    id = track.id,
                    title = track.title,
                    artistsJson = track.artistDisplay,
                    artistIdsJson = track.artistIds.joinToString(","),
                    album = track.album,
                    albumId = track.albumId,
                    durationMs = track.durationMs,
                    thumbnailUrl = track.thumbnailUrl,
                    counterpartVideoId = track.counterpartVideoId ?: existing?.counterpartVideoId,
                    isVideo = track.isVideo,
                    isExplicit = track.isExplicit,
                    likeStatus = preservedLike,
                    loudnessDb = track.loudnessDb ?: existing?.loudnessDb,
                    playCount = (existing?.playCount ?: 0) + 1,
                    lastPlayedAtMs = now,
                )
            )
            database.playHistoryDao().insert(
                PlayHistoryEventEntity(
                    trackId = track.id,
                    title = track.title,
                    artist = track.artistDisplay,
                    thumbnailUrl = track.thumbnailUrl,
                    playedAtMs = now,
                    durationListenedMs = track.durationMs,
                    isVideo = track.isVideo,
                )
            )

            // 2. Fetch Up Next / Counterpart / Lyrics / Related
            val seedId = radioSeedTrackId ?: track.id
            val upNext = ytmClient.getUpNext(
                videoId = seedId,
                playlistId = radioPlaylistId,
                continuation = if (seedId == track.id) null else radioContinuation,
            )
            if (radioPlaylistId == null && !upNext.automixPlaylistId.isNullOrBlank()) {
                radioPlaylistId = upNext.automixPlaylistId
            }
            if (!upNext.continuation.isNullOrBlank()) {
                radioContinuation = upNext.continuation
            }
            if (upNext.currentCounterpartId != null && _currentTrack.value?.id == track.id) {
                val updated = track.copy(counterpartVideoId = upNext.currentCounterpartId)
                _currentTrack.value = updated
            }
            if (settingsRepo.settings.value.endlessRadioEnabled) {
                val autoStart = _autoplayStartIndex.value
                val needsInitialRadio = _queue.value.size <= 1
                val needsAutoplayAppend = (autoStart != null && _queue.value.size <= autoStart) ||
                    (_currentIndex.value >= _queue.value.size - 3)
                if (needsInitialRadio) {
                    val extra = upNext.tracks.filter { it.id != track.id }
                    if (extra.isNotEmpty()) {
                        scope.launch(Dispatchers.Main.immediate) {
                            val combined = _queue.value + extra
                            _queue.value = combined
                            _autoplayStartIndex.value = 1
                            exoPlayer?.addMediaItems(extra.map { it.toPlayableMediaItem(videoMode = false) })
                            if (_relatedTracks.value.isEmpty()) _relatedTracks.value = extra
                            prefetchUpcoming()
                        }
                    }
                } else if (needsAutoplayAppend) {
                    val seedUpNext = if (!radioContinuation.isNullOrBlank() || !radioPlaylistId.isNullOrBlank()) {
                        val more = ytmClient.getUpNext(
                            videoId = seedId,
                            playlistId = radioPlaylistId,
                            continuation = radioContinuation,
                        )
                        if (!more.continuation.isNullOrBlank()) radioContinuation = more.continuation
                        more
                    } else {
                        upNext
                    }
                    val existingIds = _queue.value.map { it.id }.toSet()
                    val extra = seedUpNext.tracks.filter { it.id !in existingIds }
                    if (extra.isNotEmpty()) {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (_autoplayStartIndex.value == null) {
                                _autoplayStartIndex.value = _queue.value.size
                            }
                            _queue.value = _queue.value + extra
                            exoPlayer?.addMediaItems(extra.map { it.toPlayableMediaItem(videoMode = false) })
                            prefetchUpcoming()
                        }
                    }
                }
            }
            if (upNext.tracks.isNotEmpty() && _relatedTracks.value.isEmpty()) {
                _relatedTracks.value = upNext.tracks.filter { it.id != track.id }
            }

            if (!upNext.relatedBrowseId.isNullOrBlank()) {
                val relatedFeed = ytmClient.getRelated(upNext.relatedBrowseId)
                val relTracks = relatedFeed.sections.flatMap { it.items }.mapNotNull { item ->
                    when (item) {
                        is com.cadence.music.data.model.BrowseItem.SongItem -> item.track
                        is com.cadence.music.data.model.BrowseItem.VideoItem -> item.track
                        else -> null
                    }
                }
                if (relTracks.isNotEmpty() && _currentTrack.value?.id == track.id) {
                    _relatedTracks.value = relTracks
                }
            }

            // 3. Fetch Synced Lyrics
            val fetchedLyrics = lyricsRepository.getLyrics(track, upNext.lyricsBrowseId)
            if (_currentTrack.value?.id == track.id) {
                _lyrics.value = fetchedLyrics
            }

            // 4. Fetch SponsorBlock if video mode or video track
            val s = settingsRepo.settings.value
            if (s.sponsorBlockEnabled && (track.isVideo || _isVideoMode.value)) {
                activeSegments = sponsorBlockClient.getSegments(track.id, s.sponsorBlockCategories)
            }

            // 5. Preload upcoming tracks on Wi-Fi & Cellular (ExoPlayer caches the active track)
            prefetchUpcoming()
        }
    }

    fun setAutoplayEnabled(enabled: Boolean) {
        scope.launch {
            settingsRepo.update { it.copy(endlessRadioEnabled = enabled) }
        }
        if (!enabled) {
            val cur = _queue.value
            val curIdx = _currentIndex.value.coerceAtLeast(0)
            val autoStart = _autoplayStartIndex.value ?: cur.size
            val trimFrom = maxOf(autoStart, curIdx + 1).coerceIn(0, cur.size)
            if (trimFrom < cur.size) {
                _queue.value = cur.take(trimFrom)
                exoPlayer?.removeMediaItems(trimFrom, cur.size)
                persistQueue()
            }
        } else {
            loadMoreRadioIfNeeded()
        }
    }

    fun refreshRadioRecommendations() {
        val current = _currentTrack.value ?: return
        if (_isRefreshingRadio.value) return
        _isRefreshingRadio.value = true
        radioSeedTrackId = current.id
        radioPlaylistId = null
        radioContinuation = null
        scope.launch(Dispatchers.IO) {
            val upNext = ytmClient.getUpNext(current.id)
            if (!upNext.automixPlaylistId.isNullOrBlank()) radioPlaylistId = upNext.automixPlaylistId
            if (!upNext.continuation.isNullOrBlank()) radioContinuation = upNext.continuation
            val fresh = upNext.tracks.filter { it.id != current.id }
            scope.launch(Dispatchers.Main.immediate) {
                if (fresh.isNotEmpty()) {
                    val cur = _queue.value
                    val curIdx = _currentIndex.value.coerceAtLeast(0)
                    val autoStart = _autoplayStartIndex.value
                    val inRadioSection = autoStart == null || autoStart <= 1 || curIdx >= autoStart
                    val keepCount = if (inRadioSection) {
                        (curIdx + 1).coerceIn(1, cur.size)
                    } else {
                        maxOf(curIdx + 1, autoStart.coerceAtMost(cur.size))
                    }
                    val kept = cur.take(keepCount)
                    val keptIds = kept.map { it.id }.toSet()
                    val filteredFresh = fresh.filter { it.id !in keptIds }
                    if (keepCount < cur.size) {
                        exoPlayer?.removeMediaItems(keepCount, cur.size)
                    }
                    _queue.value = kept + filteredFresh
                    _autoplayStartIndex.value = keepCount
                    exoPlayer?.addMediaItems(filteredFresh.map { it.toPlayableMediaItem(videoMode = false) })
                    prefetchUpcoming()
                    persistQueue()
                }
                _isRefreshingRadio.value = false
            }
        }
    }

    private fun loadMoreRadioIfNeeded() {
        val current = _currentTrack.value ?: return
        scope.launch(Dispatchers.IO) {
            val seedId = radioSeedTrackId ?: current.id
            val upNext = ytmClient.getUpNext(
                videoId = seedId,
                playlistId = radioPlaylistId,
                continuation = radioContinuation,
            )
            if (!upNext.continuation.isNullOrBlank()) {
                radioContinuation = upNext.continuation
            }
            if (radioPlaylistId == null && !upNext.automixPlaylistId.isNullOrBlank()) {
                radioPlaylistId = upNext.automixPlaylistId
            }
            val existingIds = _queue.value.map { it.id }.toSet()
            val fresh = upNext.tracks.filter { it.id !in existingIds }
            if (fresh.isNotEmpty()) {
                scope.launch(Dispatchers.Main.immediate) {
                    if (_autoplayStartIndex.value == null) {
                        _autoplayStartIndex.value = _queue.value.size
                    }
                    _queue.value = _queue.value + fresh
                    exoPlayer?.addMediaItems(fresh.map { it.toPlayableMediaItem(videoMode = false) })
                    prefetchUpcoming()
                }
            }
        }
    }

    private fun computeCachedPercent(trackId: String?, contentLen: Long, bufferedMs: Long, durMs: Long): Int {
        if (trackId != null && contentLen > 0L) {
            val cachedBytes = runCatching { playbackCache.getCachedBytes("audio_v3_$trackId", 0L, contentLen) }.getOrDefault(0L)
            if (cachedBytes > 0L) {
                return ((cachedBytes * 100L) / contentLen).toInt().coerceIn(0, 100)
            }
        }
        return if (durMs > 0L) ((bufferedMs * 100L) / durMs).toInt().coerceIn(0, 100) else 0
    }

    private fun prefetchUpcoming() {
        val s = settingsRepo.settings.value
        val count = if (s.smartHeadCaching) s.prefetchCount.coerceAtLeast(3) else s.prefetchCount
        if (count <= 0) return
        val net = networkMonitor.current()
        if (!net.isConnected || s.offlineOnlyMode) return
        if (s.prefetchWifiOnly && net.effectiveCellular(s.treatMeteredWifiAsCellular)) return
        val idx = _currentIndex.value
        val activeId = _currentTrack.value?.id
        val prewarmedId = if (prewarmedNextIndex >= 0) _queue.value.getOrNull(prewarmedNextIndex)?.id else null
        val upcoming = _queue.value.drop((idx + 1).coerceAtLeast(0))
            .filter { it.id != activeId && it.id != prewarmedId }
            .take(count)
        if (upcoming.isEmpty()) return

        cancelPrefetch()
        prefetchJob = scope.launch(Dispatchers.IO) {
            val cacheDsFactory = dataSourceFactory.createCacheWriteFactory()
            // Download each upcoming track 100% completely in order (zero partial fragments)
            upcoming.forEach { t ->
                if (!isActive || t.id == _currentTrack.value?.id) return@forEach
                val preId = if (prewarmedNextIndex >= 0) _queue.value.getOrNull(prewarmedNextIndex)?.id else null
                if (t.id == preId) return@forEach
                cacheTrackFully(cacheDsFactory, t.id, s, net)
            }
        }
    }

    private suspend fun cacheTrackFully(
        cacheDsFactory: androidx.media3.datasource.cache.CacheDataSource.Factory,
        trackId: String,
        s: com.cadence.music.data.model.CadenceSettings,
        net: com.cadence.music.data.model.NetworkState,
    ) {
        val key = "audio_v3_$trackId"
        repeat(2) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return
            val resolved = streamResolver.resolve(trackId) ?: return
            val selected = StreamSelector.select(
                streams = resolved,
                settings = s,
                networkState = net,
                capStatus = DataCapEvaluator.evaluate(0L, s),
                wantVideo = false,
            )
            val audio = selected.audio ?: return
            val totalLen = audio.contentLength.takeIf { it > 0L }
                ?: android.net.Uri.parse(audio.url).getQueryParameter("clen")?.toLongOrNull()
                ?: -1L
            if (totalLen > 0L) {
                runCatching {
                    val mutations = ContentMetadataMutations()
                    ContentMetadataMutations.setContentLength(mutations, totalLen)
                    playbackCache.applyContentMetadataMutations(key, mutations)
                }
                val already = runCatching { playbackCache.getCachedBytes(key, 0L, totalLen) }.getOrDefault(0L)
                if (already >= totalLen) {
                    if (trackId != _currentTrack.value?.id) {
                        CadencePlaybackService.selectedStreamsByTrack[trackId] = selected
                    }
                    return
                }
            }
            val ua = streamResolver.userAgentForClient(audio.sourceClient)
            val spec = DataSpec.Builder()
                .setUri(android.net.Uri.parse(audio.url))
                .setKey(key)
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(mapOf("User-Agent" to ua))
                .build()
            val writer = CacheWriter(cacheDsFactory.createDataSource(), spec, null, null)
            activePrefetchVideoId = trackId
            activeCacheWriter = writer
            val result = runCatching { writer.cache() }
            if (activeCacheWriter === writer) activeCacheWriter = null
            if (activePrefetchVideoId == trackId) activePrefetchVideoId = null
            if (result.isSuccess) {
                if (trackId != _currentTrack.value?.id) {
                    CadencePlaybackService.selectedStreamsByTrack[trackId] = selected
                }
                return
            }
            // Failed (e.g. 403 on IOS): clean up partial entry, drop cached stream, mark client failed, and retry
            CadencePlaybackService.selectedStreamsByTrack.remove(trackId)
            streamResolver.markClientFailed(trackId, audio.sourceClient)
            runCatching { playbackCache.removeResource(key) }
        }
    }

    private fun checkSponsorBlock(posMs: Long) {
        if (!settingsRepo.settings.value.sponsorBlockEnabled || !_isVideoMode.value) return
        val seg = activeSegments.firstOrNull {
            posMs in it.startMs..(it.endMs - 500L) && it.startMs !in skippedSegmentStarts
        } ?: return
        skippedSegmentStarts += seg.startMs
        _skippedSegmentUndo.value = seg
        seekTo(seg.endMs)
    }

    private fun checkWatchtimeSync(posMs: Long, durMs: Long) {
        if (watchtimeFinalSent || posMs < 15_000L) return
        val s = settingsRepo.settings.value
        if (s.incognitoMode || !s.syncHistoryToYtm) return
        val watchUrl = currentTrackingInfo?.watchtimeUrl ?: return
        val elapsedSec = (posMs / 1000L).coerceAtLeast(1L)
        val bucket = when {
            elapsedSec >= 180L -> (elapsedSec / 60L).toInt() + 10
            elapsedSec >= 120L -> 4
            elapsedSec >= 60L -> 3
            elapsedSec >= 30L -> 2
            else -> 1
        }
        if (bucket <= lastWatchtimeBucket) return
        lastWatchtimeBucket = bucket
        watchtimeReported = true
        val cpn = currentCpn
        val durSec = (durMs / 1000L).coerceAtLeast(1L).toString()
        scope.launch(Dispatchers.IO) {
            ytmClient.pingTrackingUrl(
                watchUrl,
                cpn,
                mapOf(
                    "st" to "0",
                    "et" to elapsedSec.toString(),
                    "cmt" to elapsedSec.toString(),
                    "rt" to elapsedSec.toString(),
                    "len" to durSec,
                    "state" to "playing",
                    "el" to "detailpage",
                    "final" to "0",
                ),
            )
        }
    }

    private fun reportCurrentWatchtimeFinal(state: String) {
        if (watchtimeFinalSent) return
        val s = settingsRepo.settings.value
        if (s.incognitoMode || !s.syncHistoryToYtm) return
        val watchUrl = currentTrackingInfo?.watchtimeUrl ?: return
        val cpn = currentCpn
        if (cpn.isBlank()) return
        val durMs = _durationMs.value.coerceAtLeast(1000L)
        val posMs = if (state == "ended") durMs else _positionMs.value.coerceAtLeast(1000L)
        val elapsedSec = (posMs / 1000L).coerceAtLeast(1L)
        val durSec = (durMs / 1000L).coerceAtLeast(1L)
        watchtimeFinalSent = true
        watchtimeReported = true
        scope.launch(Dispatchers.IO) {
            ytmClient.pingTrackingUrl(
                watchUrl,
                cpn,
                mapOf(
                    "st" to "0",
                    "et" to elapsedSec.toString(),
                    "cmt" to elapsedSec.toString(),
                    "rt" to elapsedSec.toString(),
                    "len" to durSec.toString(),
                    "state" to state,
                    "el" to "detailpage",
                    "final" to "1",
                ),
            )
        }
    }

    private fun generateCpn(): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return buildString(16) {
            repeat(16) {
                append(alphabet[(Math.random() * alphabet.length).toInt().coerceIn(0, alphabet.lastIndex)])
            }
        }
    }

    private fun persistQueue() {
        val list = _queue.value
        if (list.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            database.queueStateDao().save(
                QueueStateEntity(
                    tracksJson = json.encodeToString(list),
                    currentIndex = _currentIndex.value,
                    positionMs = _positionMs.value,
                    shuffleEnabled = _shuffleEnabled.value,
                    repeatMode = _repeatMode.value,
                    isVideoMode = _isVideoMode.value,
                    updatedAtMs = System.currentTimeMillis(),
                )
            )
        }
    }

    private fun restoreSavedQueue() {
        scope.launch(Dispatchers.IO) {
            val saved = database.queueStateDao().get() ?: return@launch
            val tracks = runCatching { json.decodeFromString<List<Track>>(saved.tracksJson) }.getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: return@launch
            val idx = saved.currentIndex.coerceIn(0, tracks.lastIndex)
            scope.launch(Dispatchers.Main.immediate) {
                if (_queue.value.isNotEmpty()) return@launch
                _queue.value = tracks
                _currentIndex.value = idx
                _currentTrack.value = tracks[idx]
                _shuffleEnabled.value = saved.shuffleEnabled
                _repeatMode.value = saved.repeatMode
                _isVideoMode.value = false
                exoPlayer?.let { p ->
                    p.setMediaItems(tracks.map { it.toPlayableMediaItem() }, idx, saved.positionMs)
                    p.shuffleModeEnabled = saved.shuffleEnabled
                    p.repeatMode = saved.repeatMode
                    p.prepare()
                }
            }
        }
    }
}
