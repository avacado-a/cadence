import Foundation

enum LikeStatus: String, Codable, Sendable {
    case like = "LIKE"
    case dislike = "DISLIKE"
    case indifferent = "INDIFFERENT"
}

struct Track: Identifiable, Codable, Hashable, Sendable {
    let id: String
    var title: String
    var artists: [String]
    var artistIds: [String] = []
    var album: String? = nil
    var albumId: String? = nil
    var durationSeconds: Int = 0
    var thumbnailUrl: String? = nil
    var isVideo: Bool = false
    var likeStatus: LikeStatus = .indifferent
    var playlistSetVideoId: String? = nil

    enum CodingKeys: String, CodingKey {
        case id, title, artists, artistIds, album, albumId
        case durationSeconds, durationMs, thumbnailUrl
        case isVideo, likeStatus, playlistSetVideoId, setVideoId
    }

    init(
        id: String,
        title: String,
        artists: [String],
        artistIds: [String] = [],
        album: String? = nil,
        albumId: String? = nil,
        durationSeconds: Int = 0,
        thumbnailUrl: String? = nil,
        isVideo: Bool = false,
        likeStatus: LikeStatus = .indifferent,
        playlistSetVideoId: String? = nil
    ) {
        self.id = id
        self.title = title
        self.artists = artists
        self.artistIds = artistIds
        self.album = album
        self.albumId = albumId
        self.durationSeconds = durationSeconds
        self.thumbnailUrl = thumbnailUrl
        self.isVideo = isVideo
        self.likeStatus = likeStatus
        self.playlistSetVideoId = playlistSetVideoId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = (try? c.decode(String.self, forKey: .title)) ?? "Unknown"
        artists = (try? c.decode([String].self, forKey: .artists)) ?? []
        artistIds = (try? c.decode([String].self, forKey: .artistIds)) ?? []
        album = try? c.decodeIfPresent(String.self, forKey: .album)
        albumId = try? c.decodeIfPresent(String.self, forKey: .albumId)
        if let secs = try? c.decode(Int.self, forKey: .durationSeconds) {
            durationSeconds = secs
        } else if let ms = try? c.decode(Int64.self, forKey: .durationMs) {
            durationSeconds = Int(max(0, ms / 1000))
        } else {
            durationSeconds = 0
        }
        thumbnailUrl = try? c.decodeIfPresent(String.self, forKey: .thumbnailUrl)
        isVideo = (try? c.decode(Bool.self, forKey: .isVideo)) ?? false
        if let raw = try? c.decode(String.self, forKey: .likeStatus),
           let parsed = LikeStatus(rawValue: raw.uppercased()) {
            likeStatus = parsed
        } else {
            likeStatus = .indifferent
        }
        playlistSetVideoId = (try? c.decodeIfPresent(String.self, forKey: .playlistSetVideoId))
            ?? (try? c.decodeIfPresent(String.self, forKey: .setVideoId))
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(title, forKey: .title)
        try c.encode(artists, forKey: .artists)
        try c.encode(artistIds, forKey: .artistIds)
        try c.encodeIfPresent(album, forKey: .album)
        try c.encodeIfPresent(albumId, forKey: .albumId)
        try c.encode(durationSeconds, forKey: .durationSeconds)
        try c.encode(Int64(durationSeconds) * 1000, forKey: .durationMs)
        try c.encodeIfPresent(thumbnailUrl, forKey: .thumbnailUrl)
        try c.encode(isVideo, forKey: .isVideo)
        try c.encode(likeStatus, forKey: .likeStatus)
        try c.encodeIfPresent(playlistSetVideoId, forKey: .playlistSetVideoId)
    }

    var artistDisplay: String {
        artists.isEmpty ? "Unknown Artist" : artists.joined(separator: ", ")
    }

    var highResThumbnailUrl: String? {
        guard let url = thumbnailUrl else { return nil }
        return url
            .replacingOccurrences(of: "w120-h120", with: "w544-h544")
            .replacingOccurrences(of: "w60-h60", with: "w544-h544")
            .replacingOccurrences(of: "=s120", with: "=s544")
    }
}

enum BrowseItem: Identifiable, Hashable, Sendable {
    case song(Track)
    case video(Track)
    case album(id: String, title: String, subtitle: String, thumbnailUrl: String?)
    case playlist(id: String, title: String, subtitle: String, thumbnailUrl: String?)
    case artist(id: String, name: String, subtitle: String, thumbnailUrl: String?)

    var id: String {
        switch self {
        case .song(let t): return "song_\(t.id)"
        case .video(let t): return "video_\(t.id)"
        case .album(let id, _, _, _): return "album_\(id)"
        case .playlist(let id, _, _, _): return "playlist_\(id)"
        case .artist(let id, _, _, _): return "artist_\(id)"
        }
    }

    var title: String {
        switch self {
        case .song(let t), .video(let t): return t.title
        case .album(_, let title, _, _), .playlist(_, let title, _, _): return title
        case .artist(_, let name, _, _): return name
        }
    }

    var subtitle: String {
        switch self {
        case .song(let t), .video(let t): return t.artistDisplay
        case .album(_, _, let sub, _), .playlist(_, _, let sub, _), .artist(_, _, let sub, _): return sub
        }
    }

    var thumbnailUrl: String? {
        switch self {
        case .song(let t), .video(let t): return t.highResThumbnailUrl ?? t.thumbnailUrl
        case .album(_, _, _, let thumb), .playlist(_, _, _, let thumb), .artist(_, _, _, let thumb): return thumb
        }
    }
}

struct BrowseSection: Identifiable, Sendable {
    var id: String { title }
    let title: String
    let items: [BrowseItem]
}

struct MoodChip: Identifiable, Hashable, Sendable {
    var id: String { params }
    let title: String
    let params: String
}

struct HomeFeed: Sendable {
    let sections: [BrowseSection]
    let chips: [MoodChip]
    let continuation: String?
}

enum SearchFilter: String, CaseIterable, Identifiable, Sendable {
    case all = "All"
    case songs = "Songs"
    case videos = "Videos"
    case albums = "Albums"
    case artists = "Artists"
    case playlists = "Playlists"

    var id: String { rawValue }

    var params: String? {
        switch self {
        case .all: return nil
        case .songs: return "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
        case .videos: return "EgWKAQIQAWoKEAkQBRAKEAMQBA%3D%3D"
        case .albums: return "EgWKAQIYAWoKEAkQBRAKEAMQBA%3D%3D"
        case .artists: return "EgWKAQIgAWoKEAkQBRAKEAMQBA%3D%3D"
        case .playlists: return "EgeKAQQoAEABagwQDhAKEAMQBRAJEAQ%3D"
        }
    }
}

struct SearchResults: Sendable {
    let sections: [BrowseSection]
}

struct PlaylistDetail: Sendable {
    let id: String
    let title: String
    let subtitle: String
    let thumbnailUrl: String?
    let tracks: [Track]
}

struct AlbumDetail: Sendable {
    let id: String
    let title: String
    let artist: String
    let year: String?
    let thumbnailUrl: String?
    let tracks: [Track]
}

struct ArtistDetail: Sendable {
    let id: String
    let name: String
    let description: String?
    let subscriberCount: String?
    let thumbnailUrl: String?
    let topSongs: [Track]
    let sections: [BrowseSection]
}

struct UpNextResult: Sendable {
    let tracks: [Track]
    let relatedBrowseId: String?
    var automixPlaylistId: String? = nil
    var continuation: String? = nil
}

struct LyricWord: Identifiable, Equatable, Codable, Sendable {
    var id: Int { startMs }
    let startMs: Int
    let endMs: Int
    let text: String
}

struct LyricLine: Identifiable, Codable, Sendable {
    var id: Int { startMs }
    let startMs: Int
    var endMs: Int? = nil
    let text: String
    var words: [LyricWord] = []

    init(startMs: Int, endMs: Int? = nil, text: String, words: [LyricWord] = []) {
        self.startMs = startMs
        self.endMs = endMs
        self.text = text
        self.words = words
    }
}

struct LyricsData: Codable, Sendable {
    let lines: [LyricLine]
    let isSynced: Bool
    let source: String

    var hasWordTiming: Bool {
        lines.contains { !$0.words.isEmpty }
    }
}

struct SponsorSegment: Sendable {
    let startMs: Int
    let endMs: Int
    let category: String
}

enum AudioQualityTier: String, Codable, CaseIterable, Identifiable, Sendable {
    case auto = "AUTO"
    case max = "MAX"
    case high = "HIGH"
    case medium = "MEDIUM"
    case low = "LOW"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Smart Auto (Fast Start)"
        case .max: return "Maximum (Up to 256 kbps)"
        case .high: return "High (128–160 kbps)"
        case .medium: return "Balanced (96 kbps)"
        case .low: return "Data Saver (48–64 kbps)"
        }
    }
}

enum VideoQualityTier: String, Codable, CaseIterable, Identifiable, Sendable {
    case auto = "AUTO"
    case p1080 = "P1080"
    case p720 = "P720"
    case p480 = "P480"
    case p360 = "P360"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .p1080: return "1080p (FHD)"
        case .p720: return "720p (HD)"
        case .p480: return "480p (SD)"
        case .p360: return "360p"
        }
    }
}

enum AudioCodecPref: String, Codable, CaseIterable, Identifiable, Sendable {
    case auto = "AUTO"
    case aac = "AAC"
    case opus = "OPUS"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto (Best Available)"
        case .aac: return "AAC (M4A)"
        case .opus: return "Opus (WebM)"
        }
    }
}

enum AppThemeMode: String, Codable, CaseIterable, Identifiable, Sendable {
    case dynamicAlbum = "DYNAMIC_ALBUM"
    case amoledBlack = "AMOLED_BLACK"
    case dark = "DARK"
    case light = "LIGHT"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .dynamicAlbum: return "Dynamic Album Color"
        case .amoledBlack: return "True AMOLED Pure Black"
        case .dark: return "Dark"
        case .light: return "Light"
        }
    }
}

enum StageLyricsStyle: String, Codable, CaseIterable, Identifiable, Sendable {
    case kineticWord = "KINETIC_WORD"
    case karaokeLine = "KARAOKE_LINE"
    case minimalist = "MINIMALIST"
    case hidden = "HIDDEN"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .kineticWord: return "Kinetic 3-Word"
        case .karaokeLine: return "Full Line Karaoke"
        case .minimalist: return "Minimal Center"
        case .hidden: return "Visualizer Only"
        }
    }
}

enum StageFontDesign: String, Codable, CaseIterable, Identifiable, Sendable {
    case rounded = "ROUNDED"
    case sans = "SANS"
    case serif = "SERIF"
    case monospaced = "MONOSPACED"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .rounded: return "Rounded"
        case .sans: return "Modern Sans"
        case .serif: return "Editorial Serif"
        case .monospaced: return "Monospace"
        }
    }
}

enum EqPreset: String, Codable, CaseIterable, Identifiable, Sendable {
    case flat = "FLAT"
    case bassBoost = "BASS_BOOST"
    case trebleBoost = "TREBLE_BOOST"
    case vocal = "VOCAL"
    case pop = "POP"
    case rock = "ROCK"
    case hipHop = "HIP_HOP"
    case electronic = "ELECTRONIC"
    case acoustic = "ACOUSTIC"
    case custom = "CUSTOM"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .flat: return "Flat"
        case .bassBoost: return "Bass Boost"
        case .trebleBoost: return "Treble Boost"
        case .vocal: return "Vocal Clarity"
        case .pop: return "Pop"
        case .rock: return "Rock"
        case .hipHop: return "Hip-Hop"
        case .electronic: return "Electronic"
        case .acoustic: return "Acoustic"
        case .custom: return "Custom"
        }
    }

    var bandsDb: [Float] {
        switch self {
        case .flat: return [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
        case .bassBoost: return [6, 5, 4, 2, 0, 0, 0, 1, 2, 2]
        case .trebleBoost: return [0, 0, 0, 0, 1, 2, 3, 4, 5, 5]
        case .vocal: return [-2, -1, 0, 2, 4, 4, 3, 1, 0, -1]
        case .pop: return [-1, 2, 4, 4, 2, 0, -1, -1, 2, 3]
        case .rock: return [4, 3, 2, 0, -1, 0, 2, 3, 4, 4]
        case .hipHop: return [5, 4, 2, 1, -1, -1, 1, 0, 2, 3]
        case .electronic: return [4, 3, 1, 0, -2, 2, 1, 2, 4, 5]
        case .acoustic: return [3, 2, 1, 1, 2, 2, 2, 3, 2, 1]
        case .custom: return [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
        }
    }
}

struct AppSettings: Codable, Sendable {
    // Account & Privacy
    var incognitoMode: Bool = false
    var syncHistoryToYtm: Bool = true

    // Audio & Streaming
    var wifiAudioQuality: AudioQualityTier = .high
    var cellularAudioQuality: AudioQualityTier = .medium
    var wifiVideoQuality: VideoQualityTier = .p720
    var cellularVideoQuality: VideoQualityTier = .p480
    var audioCodecPreference: AudioCodecPref = .auto
    var audioOnlyOnCellular: Bool = false
    var adaptiveFastStart: Bool = true
    var smartHeadCaching: Bool = true
    var skipSponsorSegments: Bool = true

    // Data Limits & Storage
    var offlineOnlyMode: Bool = false
    var downloadQuality: AudioQualityTier = .high
    var wifiOnlyDownloads: Bool = false
    var maxCacheSizeMb: Int = 4096
    var prefetchCount: Int = 3
    var prefetchWifiOnly: Bool = false

    // Sound & Equalizer
    var eqEnabled: Bool = false
    var eqPreset: String = EqPreset.flat.rawValue
    var eqBandsDb: [Float] = EqPreset.flat.bandsDb
    var bassBoostStrength: Int = 0
    var loudnessNormalization: Bool = true
    var crossfadeSeconds: Int = 0
    var skipSilence: Bool = false
    var playbackSpeed: Float = 1.0

    // Lyrics & Look
    var themeMode: AppThemeMode = .dynamicAlbum
    var animatedNowPlayingGradient: Bool = true
    var swipeMiniPlayerToSkip: Bool = true
    var showRomanization: Bool = true
    var lyricsFontScale: Float = 1.0

    // Cinematic Stage & Live Desktop Wallpaper
    var desktopWallpaperEnabled: Bool = false
    var desktopWallpaperDim: Float = 0.25
    var desktopWallpaperShowLyrics: Bool = true
    var stageSceneStyle: String = "Aurora"
    var stageAutoCycle: Bool = true
    var stageCycleSeconds: Double = 14.0
    var stageLyricsStyle: StageLyricsStyle = .kineticWord
    var stageLyricsScale: Float = 1.0
    var stageFontDesign: StageFontDesign = .rounded
    var stageShowAlbumArtBackdrop: Bool = true
    var stageBeatIntensity: Float = 1.0
    var stageShowTrackWatermark: Bool = true
    var stagePulseOverlayEnabled: Bool = true
    var ambientEdgeLightingEnabled: Bool = false
    var ambientEdgeLightingIntensity: Float = 0.85
    var stageShowLockScreenClock: Bool = false

    // Playback & Connect
    var autoplayEnabled: Bool = true
    var connectRelayUrl: String = "wss://cadence-connect.sidhparikh.workers.dev"
    var deviceName: String = ""
    var connectRoomOverride: String = ""

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        incognitoMode = try c.decodeIfPresent(Bool.self, forKey: .incognitoMode) ?? false
        syncHistoryToYtm = try c.decodeIfPresent(Bool.self, forKey: .syncHistoryToYtm) ?? true

        wifiAudioQuality = try c.decodeIfPresent(AudioQualityTier.self, forKey: .wifiAudioQuality) ?? .high
        cellularAudioQuality = try c.decodeIfPresent(AudioQualityTier.self, forKey: .cellularAudioQuality) ?? .medium
        wifiVideoQuality = try c.decodeIfPresent(VideoQualityTier.self, forKey: .wifiVideoQuality) ?? .p720
        cellularVideoQuality = try c.decodeIfPresent(VideoQualityTier.self, forKey: .cellularVideoQuality) ?? .p480
        audioCodecPreference = try c.decodeIfPresent(AudioCodecPref.self, forKey: .audioCodecPreference) ?? .auto
        audioOnlyOnCellular = try c.decodeIfPresent(Bool.self, forKey: .audioOnlyOnCellular) ?? false
        adaptiveFastStart = try c.decodeIfPresent(Bool.self, forKey: .adaptiveFastStart) ?? true
        smartHeadCaching = try c.decodeIfPresent(Bool.self, forKey: .smartHeadCaching) ?? true
        skipSponsorSegments = try c.decodeIfPresent(Bool.self, forKey: .skipSponsorSegments) ?? true

        offlineOnlyMode = try c.decodeIfPresent(Bool.self, forKey: .offlineOnlyMode) ?? false
        downloadQuality = try c.decodeIfPresent(AudioQualityTier.self, forKey: .downloadQuality) ?? .high
        wifiOnlyDownloads = try c.decodeIfPresent(Bool.self, forKey: .wifiOnlyDownloads) ?? false
        maxCacheSizeMb = try c.decodeIfPresent(Int.self, forKey: .maxCacheSizeMb) ?? 4096
        prefetchCount = try c.decodeIfPresent(Int.self, forKey: .prefetchCount) ?? 3
        prefetchWifiOnly = try c.decodeIfPresent(Bool.self, forKey: .prefetchWifiOnly) ?? false

        eqEnabled = try c.decodeIfPresent(Bool.self, forKey: .eqEnabled) ?? false
        eqPreset = try c.decodeIfPresent(String.self, forKey: .eqPreset) ?? EqPreset.flat.rawValue
        let decodedBands = try c.decodeIfPresent([Float].self, forKey: .eqBandsDb)
        eqBandsDb = (decodedBands?.count == 10) ? decodedBands! : EqPreset.flat.bandsDb
        bassBoostStrength = try c.decodeIfPresent(Int.self, forKey: .bassBoostStrength) ?? 0
        loudnessNormalization = try c.decodeIfPresent(Bool.self, forKey: .loudnessNormalization) ?? true
        crossfadeSeconds = try c.decodeIfPresent(Int.self, forKey: .crossfadeSeconds) ?? 0
        skipSilence = try c.decodeIfPresent(Bool.self, forKey: .skipSilence) ?? false
        playbackSpeed = try c.decodeIfPresent(Float.self, forKey: .playbackSpeed) ?? 1.0

        themeMode = try c.decodeIfPresent(AppThemeMode.self, forKey: .themeMode) ?? .dynamicAlbum
        animatedNowPlayingGradient = try c.decodeIfPresent(Bool.self, forKey: .animatedNowPlayingGradient) ?? true
        swipeMiniPlayerToSkip = try c.decodeIfPresent(Bool.self, forKey: .swipeMiniPlayerToSkip) ?? true
        showRomanization = try c.decodeIfPresent(Bool.self, forKey: .showRomanization) ?? true
        lyricsFontScale = try c.decodeIfPresent(Float.self, forKey: .lyricsFontScale) ?? 1.0

        desktopWallpaperEnabled = try c.decodeIfPresent(Bool.self, forKey: .desktopWallpaperEnabled) ?? false
        desktopWallpaperDim = try c.decodeIfPresent(Float.self, forKey: .desktopWallpaperDim) ?? 0.25
        desktopWallpaperShowLyrics = try c.decodeIfPresent(Bool.self, forKey: .desktopWallpaperShowLyrics) ?? true
        stageSceneStyle = try c.decodeIfPresent(String.self, forKey: .stageSceneStyle) ?? "Aurora"
        stageAutoCycle = try c.decodeIfPresent(Bool.self, forKey: .stageAutoCycle) ?? true
        stageCycleSeconds = try c.decodeIfPresent(Double.self, forKey: .stageCycleSeconds) ?? 14.0
        stageLyricsStyle = try c.decodeIfPresent(StageLyricsStyle.self, forKey: .stageLyricsStyle) ?? .kineticWord
        stageLyricsScale = try c.decodeIfPresent(Float.self, forKey: .stageLyricsScale) ?? 1.0
        stageFontDesign = try c.decodeIfPresent(StageFontDesign.self, forKey: .stageFontDesign) ?? .rounded
        stageShowAlbumArtBackdrop = try c.decodeIfPresent(Bool.self, forKey: .stageShowAlbumArtBackdrop) ?? true
        stageBeatIntensity = try c.decodeIfPresent(Float.self, forKey: .stageBeatIntensity) ?? 1.0
        stageShowTrackWatermark = try c.decodeIfPresent(Bool.self, forKey: .stageShowTrackWatermark) ?? true
        stagePulseOverlayEnabled = try c.decodeIfPresent(Bool.self, forKey: .stagePulseOverlayEnabled) ?? true
        ambientEdgeLightingEnabled = try c.decodeIfPresent(Bool.self, forKey: .ambientEdgeLightingEnabled) ?? false
        ambientEdgeLightingIntensity = try c.decodeIfPresent(Float.self, forKey: .ambientEdgeLightingIntensity) ?? 0.85
        stageShowLockScreenClock = try c.decodeIfPresent(Bool.self, forKey: .stageShowLockScreenClock) ?? false

        autoplayEnabled = try c.decodeIfPresent(Bool.self, forKey: .autoplayEnabled) ?? true
        connectRelayUrl = try c.decodeIfPresent(String.self, forKey: .connectRelayUrl) ?? "wss://cadence-connect.sidhparikh.workers.dev"
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? ""
        connectRoomOverride = try c.decodeIfPresent(String.self, forKey: .connectRoomOverride) ?? ""
    }
}

struct ConnectDevice: Identifiable, Codable, Hashable, Sendable {
    var id: String { deviceId }
    let deviceId: String
    let deviceName: String
    let platform: String
    let isPlaying: Bool
    let trackTitle: String?
    let trackArtist: String?
    let trackId: String?
    let positionMs: Int?
}

struct ConnectHandoffState: Codable, Sendable {
    let currentTrack: Track
    let queue: [Track]
    let queueIndex: Int
    let positionMs: Int
    let isPlaying: Bool
    let queueSourceLabel: String

    enum CodingKeys: String, CodingKey {
        case currentTrack, queue, queueIndex, positionMs, isPlaying, queueSourceLabel
    }

    init(currentTrack: Track, queue: [Track], queueIndex: Int, positionMs: Int, isPlaying: Bool, queueSourceLabel: String) {
        self.currentTrack = currentTrack
        self.queue = queue
        self.queueIndex = queueIndex
        self.positionMs = positionMs
        self.isPlaying = isPlaying
        self.queueSourceLabel = queueSourceLabel
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let decodedQueue = (try? c.decode([Track].self, forKey: .queue)) ?? []
        let decodedIdx = (try? c.decode(Int.self, forKey: .queueIndex)) ?? 0
        let safeIdx = decodedQueue.isEmpty ? 0 : max(0, min(decodedIdx, decodedQueue.count - 1))
        if let explicit = try? c.decode(Track.self, forKey: .currentTrack) {
            currentTrack = explicit
        } else if !decodedQueue.isEmpty {
            currentTrack = decodedQueue[safeIdx]
        } else {
            throw DecodingError.dataCorruptedError(forKey: .currentTrack, in: c, debugDescription: "Missing currentTrack and empty queue")
        }
        queue = decodedQueue.isEmpty ? [currentTrack] : decodedQueue
        queueIndex = decodedQueue.isEmpty ? 0 : safeIdx
        positionMs = (try? c.decode(Int.self, forKey: .positionMs)) ?? 0
        isPlaying = (try? c.decode(Bool.self, forKey: .isPlaying)) ?? true
        queueSourceLabel = (try? c.decode(String.self, forKey: .queueSourceLabel)) ?? "Cadence Connect"
    }
}
