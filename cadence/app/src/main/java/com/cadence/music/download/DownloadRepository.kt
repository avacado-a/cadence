package com.cadence.music.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import com.cadence.music.data.db.DownloadDao
import com.cadence.music.data.db.DownloadRecordEntity
import com.cadence.music.data.db.TrackDao
import com.cadence.music.data.model.Track
import com.cadence.music.data.prefs.SettingsRepository
import com.cadence.music.network.stream.StreamResolver
import com.cadence.music.network.stream.StreamSelector
import com.cadence.music.playback.CadenceDownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class DownloadRepository(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadDao: DownloadDao,
    private val trackDao: TrackDao,
    private val streamResolver: StreamResolver,
    private val settingsRepo: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val retryAttemptsByTrack = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val clientByTrack = java.util.concurrent.ConcurrentHashMap<String, String>()

    val allDownloads: Flow<List<DownloadRecordEntity>> = downloadDao.observeAll()
    val completedDownloads: Flow<List<DownloadRecordEntity>> = downloadDao.observeCompleted()
    val totalDownloadBytes: Flow<Long> = downloadDao.observeTotalBytes()

    init {
        downloadManager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(
                downloadManager: DownloadManager,
                download: Download,
                finalException: Exception?,
            ) {
                val trackId = download.request.id
                if (download.state == Download.STATE_COMPLETED) {
                    retryAttemptsByTrack.remove(trackId)
                    clientByTrack.remove(trackId)
                } else if (download.state == Download.STATE_FAILED) {
                    val attempts = retryAttemptsByTrack[trackId] ?: 0
                    if (attempts < 2) {
                        retryAttemptsByTrack[trackId] = attempts + 1
                        streamResolver.markClientFailed(trackId, clientByTrack[trackId])
                        scope.launch {
                            val existing = downloadDao.get(trackId) ?: return@launch
                            val track = Track(
                                id = existing.trackId,
                                title = existing.title,
                                artists = listOf(existing.artist),
                                durationMs = existing.durationMs,
                                thumbnailUrl = existing.thumbnailUrl,
                            )
                            downloadTrack(track, isAutoDownload = existing.isAutoDownload)
                        }
                        return
                    }
                }
                val mappedState = when (download.state) {
                    Download.STATE_COMPLETED -> 2
                    Download.STATE_FAILED -> 3
                    Download.STATE_DOWNLOADING -> 1
                    else -> 0
                }
                scope.launch {
                    val existing = downloadDao.get(trackId) ?: return@launch
                    downloadDao.upsert(
                        existing.copy(
                            state = mappedState,
                            sizeBytes = download.bytesDownloaded.coerceAtLeast(existing.sizeBytes),
                        )
                    )
                }
            }
        })
    }

    fun downloadTrack(track: Track, isAutoDownload: Boolean = false) {
        scope.launch {
            val settings = settingsRepo.settings.value
            val requirements = if (settings.wifiOnlyDownloads) {
                Requirements(Requirements.NETWORK_UNMETERED)
            } else {
                Requirements(Requirements.NETWORK)
            }
            downloadManager.setRequirements(requirements)

            downloadDao.upsert(
                DownloadRecordEntity(
                    trackId = track.id,
                    title = track.title,
                    artist = track.artistDisplay,
                    thumbnailUrl = track.thumbnailUrl,
                    durationMs = track.durationMs,
                    quality = settings.downloadQuality.name,
                    sizeBytes = 0L,
                    isAutoDownload = isAutoDownload,
                    downloadedAtMs = System.currentTimeMillis(),
                    state = 0,
                )
            )

            val resolved = streamResolver.resolve(track.id) ?: run {
                downloadDao.get(track.id)?.let { downloadDao.upsert(it.copy(state = 3)) }
                return@launch
            }
            val audio = StreamSelector.pickAudio(
                formats = resolved.audioFormats,
                tier = settings.downloadQuality,
                codecPref = settings.audioCodecPreference,
                maxDataRateKbps = 0,
            ) ?: return@launch

            clientByTrack[track.id] = audio.sourceClient

            val request = DownloadRequest.Builder(track.id, Uri.parse(audio.url))
                .setCustomCacheKey("audio_v2_${track.id}")
                .build()

            DownloadService.sendAddDownload(
                context,
                CadenceDownloadService::class.java,
                request,
                false,
            )
        }
    }

    fun retryDownload(track: Track, isAutoDownload: Boolean = false) {
        retryAttemptsByTrack.remove(track.id)
        streamResolver.markClientFailed(track.id, clientByTrack[track.id])
        downloadTrack(track, isAutoDownload)
    }

    fun downloadAll(tracks: List<Track>) {
        tracks.forEach { downloadTrack(it, isAutoDownload = false) }
    }

    fun removeDownload(trackId: String) {
        DownloadService.sendRemoveDownload(
            context,
            CadenceDownloadService::class.java,
            trackId,
            false,
        )
        scope.launch { downloadDao.delete(trackId) }
    }

    suspend fun isDownloaded(trackId: String): Boolean = downloadDao.get(trackId)?.state == 2

    suspend fun runAutoDownloadSync() {
        val settings = settingsRepo.settings.value
        if (settings.autoDownloadRecentCount <= 0) return
        val top = trackDao.getTopPlayed(settings.autoDownloadRecentCount)
        top.forEach { entity ->
            if (!isDownloaded(entity.id)) {
                downloadTrack(
                    Track(
                        id = entity.id,
                        title = entity.title,
                        artists = listOf(entity.artistsJson),
                        thumbnailUrl = entity.thumbnailUrl,
                        durationMs = entity.durationMs,
                    ),
                    isAutoDownload = true,
                )
            }
        }
    }
}
