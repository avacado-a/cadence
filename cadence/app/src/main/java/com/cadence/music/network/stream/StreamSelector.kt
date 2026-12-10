package com.cadence.music.network.stream

import com.cadence.music.data.model.AudioCodecPref
import com.cadence.music.data.model.AudioQualityTier
import com.cadence.music.data.model.CadenceSettings
import com.cadence.music.data.model.DataCapAction
import com.cadence.music.data.model.DataCapStatus
import com.cadence.music.data.model.NetworkState
import com.cadence.music.data.model.VideoQualityTier

object BandwidthEstimator {
    @Volatile
    var lastObservedKbps: Double = 0.0
        private set

    fun recordSample(bytes: Long, durationMs: Long) {
        if (bytes <= 0L || durationMs <= 0L) return
        val sampleKbps = (bytes * 8.0) / durationMs
        lastObservedKbps = if (lastObservedKbps <= 0.0) {
            sampleKbps
        } else {
            lastObservedKbps * 0.65 + sampleKbps * 0.35
        }
    }
}

object StreamSelector {
    fun select(
        streams: ResolvedMediaStreams,
        settings: CadenceSettings,
        networkState: NetworkState,
        capStatus: DataCapStatus,
        wantVideo: Boolean,
    ): SelectedStreamInfo {
        if (settings.offlineOnlyMode) {
            return SelectedStreamInfo(null, null, blockedReason = "OFFLINE ONLY")
        }
        val isEffectiveCell = networkState.effectiveCellular(settings.treatMeteredWifiAsCellular)
        if (isEffectiveCell && capStatus.isCapEnabled && capStatus.isCapExceeded) {
            when (capStatus.activeAction) {
                DataCapAction.PAUSE_STREAMING ->
                    return SelectedStreamInfo(null, null, isCellular = true, blockedReason = "DATA CAP REACHED")
                DataCapAction.OFFLINE_ONLY ->
                    return SelectedStreamInfo(null, null, isCellular = true, blockedReason = "OFFLINE (CAP)")
                else -> Unit
            }
        }

        val capDowngrade = isEffectiveCell && capStatus.isCapEnabled && capStatus.isCapExceeded &&
            capStatus.activeAction == DataCapAction.DOWNGRADE_LOW
        val capBlockVideo = isEffectiveCell && capStatus.isCapEnabled && capStatus.isCapExceeded &&
            capStatus.activeAction == DataCapAction.AUDIO_ONLY

        val rawTier = when {
            capDowngrade -> AudioQualityTier.LOW
            isEffectiveCell -> settings.cellularAudioQuality
            else -> settings.wifiAudioQuality
        }
        val audioTier = if (rawTier == AudioQualityTier.AUTO && settings.adaptiveFastStart) {
            val est = BandwidthEstimator.lastObservedKbps
            when {
                est <= 0.0 -> AudioQualityTier.MEDIUM // Fast initial start before throughput is known
                est < 960.0 -> AudioQualityTier.MEDIUM // < 120 KB/s
                else -> AudioQualityTier.HIGH
            }
        } else {
            rawTier
        }

        val audio = pickAudio(
            formats = streams.audioFormats,
            tier = audioTier,
            codecPref = settings.audioCodecPreference,
            maxDataRateKbps = settings.maxDataRateKbps,
        )

        val allowVideo = wantVideo &&
            !(isEffectiveCell && settings.audioOnlyOnCellular) &&
            !capBlockVideo &&
            !capDowngrade

        val video = if (allowVideo) {
            val videoTier = if (isEffectiveCell) settings.cellularVideoQuality else settings.wifiVideoQuality
            val remainingKbps = if (settings.maxDataRateKbps > 0) {
                (settings.maxDataRateKbps - (audio?.bitrateKbps ?: 0)).coerceAtLeast(100)
            } else {
                0
            }
            pickVideo(streams.videoFormats, videoTier, remainingKbps)
        } else {
            null
        }

        return SelectedStreamInfo(
            audio = audio,
            video = video,
            isFromCache = false,
            isCellular = isEffectiveCell,
            capDowngraded = capDowngrade,
        )
    }

    fun pickAudio(
        formats: List<ResolvedAudioFormat>,
        tier: AudioQualityTier,
        codecPref: AudioCodecPref,
        maxDataRateKbps: Int,
    ): ResolvedAudioFormat? {
        if (formats.isEmpty()) return null
        val withinRateCap = if (maxDataRateKbps > 0) {
            formats.filter { it.bitrateKbps <= maxDataRateKbps }.ifEmpty {
                listOf(formats.minBy { it.bitrateKbps })
            }
        } else {
            formats
        }

        val codecFiltered = when (codecPref) {
            AudioCodecPref.OPUS -> withinRateCap.filter {
                it.codec.contains("opus", ignoreCase = true) || it.mimeType.contains("webm", ignoreCase = true)
            }.ifEmpty { withinRateCap }
            AudioCodecPref.AAC -> withinRateCap.filter {
                it.codec.contains("mp4a", ignoreCase = true) || it.mimeType.contains("mp4", ignoreCase = true)
            }.ifEmpty { withinRateCap }
            AudioCodecPref.AUTO -> withinRateCap
        }

        return when (tier) {
            AudioQualityTier.MAX, AudioQualityTier.AUTO ->
                codecFiltered.maxWithOrNull(
                    compareBy<ResolvedAudioFormat> { it.bitrateKbps }
                        .thenBy { if (it.codec.contains("opus", ignoreCase = true)) 1 else 0 }
                )
            AudioQualityTier.HIGH ->
                codecFiltered.filter { it.bitrateKbps <= 170 }
                    .maxByOrNull { it.bitrateKbps }
                    ?: codecFiltered.minByOrNull { it.bitrateKbps }
            AudioQualityTier.MEDIUM ->
                codecFiltered.minByOrNull { kotlin.math.abs(it.bitrateKbps - 96) }
            AudioQualityTier.LOW ->
                codecFiltered.minByOrNull { it.bitrateKbps }
        }
    }

    fun pickVideo(
        formats: List<ResolvedVideoFormat>,
        tier: VideoQualityTier,
        maxVideoKbps: Int,
    ): ResolvedVideoFormat? {
        if (formats.isEmpty()) return null
        val videoOnly = formats.filter { it.isVideoOnly }.ifEmpty { formats }
        val maxHeight = tier.maxHeight
        val underHeight = videoOnly.filter { it.height <= maxHeight }.ifEmpty {
            listOf(videoOnly.minBy { it.height })
        }
        val underRate = if (maxVideoKbps > 0) {
            underHeight.filter { it.bitrateKbps <= maxVideoKbps }.ifEmpty {
                listOf(underHeight.minBy { it.bitrateKbps })
            }
        } else {
            underHeight
        }
        return underRate.maxWithOrNull(
            compareBy<ResolvedVideoFormat> { it.height }
                .thenBy { if (it.codec.contains("av01") || it.codec.contains("vp9")) 1 else 0 }
                .thenBy { it.fps }
                .thenBy { it.bitrateKbps }
        )
    }
}
