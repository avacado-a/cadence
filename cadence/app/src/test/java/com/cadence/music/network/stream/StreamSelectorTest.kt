package com.cadence.music.network.stream

import com.cadence.music.data.model.AudioCodecPref
import com.cadence.music.data.model.AudioQualityTier
import com.cadence.music.data.model.CadenceSettings
import com.cadence.music.data.model.DataCapAction
import com.cadence.music.data.model.DataCapStatus
import com.cadence.music.data.model.NetworkState
import com.cadence.music.data.model.VideoQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSelectorTest {
    private val sampleStreams = ResolvedMediaStreams(
        videoId = "abc",
        audioFormats = listOf(
            ResolvedAudioFormat("https://low", 249, "audio/webm", "opus", 52, 1000, "NewPipe"),
            ResolvedAudioFormat("https://aac128", 140, "audio/mp4", "mp4a.40.2", 129, 2000, "NewPipe"),
            ResolvedAudioFormat("https://opus160", 251, "audio/webm", "opus", 160, 2500, "NewPipe"),
        ),
        videoFormats = listOf(
            ResolvedVideoFormat("https://v360", 18, "video/mp4", "avc1", 360, 640, 30, 400, 5000, true, "NewPipe"),
            ResolvedVideoFormat("https://v1080", 137, "video/mp4", "avc1", 1080, 1920, 30, 2500, 15000, true, "NewPipe"),
        ),
    )

    @Test
    fun prefersOpusOnWifiMax() {
        val selected = StreamSelector.select(
            streams = sampleStreams,
            settings = CadenceSettings(
                wifiAudioQuality = AudioQualityTier.MAX,
                audioCodecPreference = AudioCodecPref.OPUS,
                wifiVideoQuality = VideoQualityTier.P1080,
            ),
            networkState = NetworkState(isConnected = true, isCellular = false, isMetered = false),
            capStatus = DataCapStatus(),
            wantVideo = true,
        )
        assertEquals(251, selected.audio?.itag)
        assertEquals(1080, selected.video?.height)
    }

    @Test
    fun respectsMaxDataRateCapAndCellularAudioOnly() {
        val selected = StreamSelector.select(
            streams = sampleStreams,
            settings = CadenceSettings(
                cellularAudioQuality = AudioQualityTier.HIGH,
                maxDataRateKbps = 135,
                audioOnlyOnCellular = true,
            ),
            networkState = NetworkState(isConnected = true, isCellular = true, isMetered = true),
            capStatus = DataCapStatus(),
            wantVideo = true,
        )
        assertEquals(140, selected.audio?.itag)
        assertNull(selected.video)
    }

    @Test
    fun downgradesAndBlocksVideoOnCapExceeded() {
        val selected = StreamSelector.select(
            streams = sampleStreams,
            settings = CadenceSettings(),
            networkState = NetworkState(isConnected = true, isCellular = true, isMetered = true),
            capStatus = DataCapStatus(
                isCapEnabled = true,
                isCapExceeded = true,
                activeAction = DataCapAction.DOWNGRADE_LOW,
            ),
            wantVideo = true,
        )
        assertEquals(249, selected.audio?.itag)
        assertNull(selected.video)
        assertTrue(selected.capDowngraded)
    }
}
