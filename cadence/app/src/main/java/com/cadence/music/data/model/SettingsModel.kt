package com.cadence.music.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class AudioQualityTier(val label: String, val targetBitrateKbps: Int) {
    AUTO("Auto", 160),
    MAX("Maximum (Opus 160k / 256k)", 256),
    HIGH("High (128–160 kbps)", 160),
    MEDIUM("Medium (96 kbps)", 96),
    LOW("Data Saver (48–64 kbps)", 64),
}

@Serializable
enum class VideoQualityTier(val label: String, val maxHeight: Int) {
    AUTO("Auto", 720),
    P2160("2160p (4K)", 2160),
    P1080("1080p (FHD)", 1080),
    P720("720p (HD)", 720),
    P480("480p (SD)", 480),
    P360("360p", 360),
    P240("240p (Saver)", 240),
}

@Serializable
enum class AudioCodecPref(val label: String) {
    AUTO("Auto (Best Available)"),
    OPUS("Opus (WebM)"),
    AAC("AAC (M4A)"),
}

@Serializable
enum class DataCapPeriod(val label: String) {
    OFF("Off"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly"),
}

@Serializable
enum class DataCapAction(val label: String) {
    DOWNGRADE_LOW("Downgrade to Low Quality"),
    AUDIO_ONLY("Block Video (Audio Only)"),
    PAUSE_STREAMING("Pause Streaming"),
    OFFLINE_ONLY("Switch to Offline-Only Mode"),
}

@Serializable
enum class BufferProfile(
    val label: String,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val playbackBufferMs: Int,
    val rebufferMs: Int,
) {
    NORMAL("Balanced (Recommended)", 360_000, 600_000, 250, 600),
    SUBWAY_SAFE("Extra Large (Spotty Signal)", 480_000, 600_000, 400, 1_000),
    LOW_LATENCY("Quick Start", 180_000, 360_000, 200, 500),
}

@Serializable
enum class ThemeMode(val label: String) {
    DYNAMIC_ALBUM("Dynamic Album Color"),
    MATERIAL_YOU("Pixel Material You"),
    AMOLED_BLACK("True AMOLED Pure Black"),
    DARK("Dark"),
    LIGHT("Light"),
}

enum class EqPreset(val label: String, val bandsDb: List<Float>) {
    FLAT("Flat", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    BASS_BOOST("Bass Boost", listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 1f, 2f, 2f)),
    TREBLE_BOOST("Treble Boost", listOf(0f, 0f, 0f, 0f, 1f, 2f, 3f, 4f, 5f, 5f)),
    VOCAL("Vocal Clarity", listOf(-2f, -1f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f)),
    POP("Pop", listOf(-1f, 2f, 4f, 4f, 2f, 0f, -1f, -1f, 2f, 3f)),
    ROCK("Rock", listOf(4f, 3f, 2f, 0f, -1f, 0f, 2f, 3f, 4f, 4f)),
    HIP_HOP("Hip-Hop", listOf(5f, 4f, 2f, 1f, -1f, -1f, 1f, 0f, 2f, 3f)),
    ELECTRONIC("Electronic", listOf(4f, 3f, 1f, 0f, -2f, 2f, 1f, 2f, 4f, 5f)),
    ACOUSTIC("Acoustic", listOf(3f, 2f, 1f, 1f, 2f, 2f, 2f, 3f, 2f, 1f)),
    CUSTOM("Custom", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
}

@Serializable
data class CadenceSettings(
    val settingsVersion: Int = 3,

    // Quality & Network
    val wifiAudioQuality: AudioQualityTier = AudioQualityTier.MEDIUM,
    val cellularAudioQuality: AudioQualityTier = AudioQualityTier.LOW,
    val wifiVideoQuality: VideoQualityTier = VideoQualityTier.P720,
    val cellularVideoQuality: VideoQualityTier = VideoQualityTier.P480,
    val audioCodecPreference: AudioCodecPref = AudioCodecPref.AUTO,
    val audioOnlyOnCellular: Boolean = false,
    val treatMeteredWifiAsCellular: Boolean = false,
    val smartHeadCaching: Boolean = true,
    val adaptiveFastStart: Boolean = true,

    // Data Caps & Rate Limits
    val cellularCapPeriod: DataCapPeriod = DataCapPeriod.OFF,
    val cellularCapMb: Long = 2048L,
    val cellularCapWarnPercent: Int = 80,
    val cellularCapAction: DataCapAction = DataCapAction.DOWNGRADE_LOW,
    val maxDataRateKbps: Int = 0, // 0 = Unlimited

    // Cache, Buffer & Prefetch
    val maxCacheSizeMb: Long = 4096L,
    val bufferProfile: BufferProfile = BufferProfile.NORMAL,
    val prefetchCount: Int = 3,
    val prefetchWifiOnly: Boolean = false,

    // Playback & DSP
    val eqEnabled: Boolean = false,
    val eqPreset: String = EqPreset.FLAT.name,
    val eqBandsDb: List<Float> = EqPreset.FLAT.bandsDb,
    val perDeviceEqEnabled: Boolean = true,
    val bassBoostStrength: Int = 0, // 0..1000
    val loudnessNormalization: Boolean = true,
    val crossfadeSeconds: Int = 0, // 0..12
    val skipSilence: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val pipEnabled: Boolean = true,
    val autoDropVideoOnBackground: Boolean = true,
    val sponsorBlockEnabled: Boolean = true,
    val sponsorBlockCategories: Set<String> = setOf("sponsor", "intro", "outro", "music_offtopic", "selfpromo"),
    val bluetoothAutoResume: Boolean = false,
    val trustedBluetoothDevices: Set<String> = emptySet(),
    val endlessRadioEnabled: Boolean = true,

    // Offline & Auto-Download
    val downloadQuality: AudioQualityTier = AudioQualityTier.MEDIUM,
    val wifiOnlyDownloads: Boolean = false,
    val maxDownloadStorageGb: Int = 10,
    val autoDownloadLiked: Boolean = false,
    val autoDownloadRecentCount: Int = 0,
    val offlineOnlyMode: Boolean = false,

    // Sync & Privacy
    val incognitoMode: Boolean = false,
    val syncHistoryToYtm: Boolean = true,

    // Lyrics
    val autoTranslateLyrics: Boolean = false,
    val translateTargetLang: String = "en",
    val showRomanization: Boolean = true,
    val lyricsFontScale: Float = 1.0f,

    // Appearance
    val themeMode: ThemeMode = ThemeMode.DYNAMIC_ALBUM,
    val animatedNowPlayingGradient: Boolean = true,
    val swipeMiniPlayerToSkip: Boolean = true,
)

data class NetworkState(
    val isConnected: Boolean = true,
    val isCellular: Boolean = false,
    val isMetered: Boolean = false,
) {
    fun effectiveCellular(treatMeteredWifiAsCellular: Boolean): Boolean =
        isCellular || (treatMeteredWifiAsCellular && isMetered)
}

data class DataCapStatus(
    val periodBytesUsed: Long = 0L,
    val capBytes: Long = 0L,
    val isCapEnabled: Boolean = false,
    val isWarningReached: Boolean = false,
    val isCapExceeded: Boolean = false,
    val activeAction: DataCapAction = DataCapAction.DOWNGRADE_LOW,
)
