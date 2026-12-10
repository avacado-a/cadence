import XCTest
@testable import Cadence

final class CadenceAppleTests: XCTestCase {
    func testExtractSapisidAndHash() {
        let cookie = "VISITOR_INFO1_LIVE=abc; SAPISID=my_secret_123/xyz; SID=foo"
        let sapisid = AuthHashUtil.extractSapisid(from: cookie)
        XCTAssertEqual(sapisid, "my_secret_123/xyz")

        let hash = AuthHashUtil.computeSapisidHash(sapisid: sapisid, timestampSeconds: 1700000000)
        XCTAssertTrue(hash.hasPrefix("SAPISIDHASH 1700000000_"))
        XCTAssertEqual(hash.count, "SAPISIDHASH 1700000000_".count + 40)
    }

    func testConnectAccountKeyDeterministic() {
        let a = AuthSession(cookie: "c", sapisid: "s", accountEmail: "User@Example.com")
        let b = AuthSession(cookie: "c2", sapisid: "s2", accountEmail: "user@example.com")
        XCTAssertEqual(a.connectAccountKey, b.connectAccountKey)
        XCTAssertEqual(a.connectAccountKey.count, 32)
    }

    func testHighResThumbnailRewrite() {
        let track = Track(
            id: "dQw4w9WgXcQ",
            title: "Test",
            artists: ["Artist"],
            thumbnailUrl: "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        )
        XCTAssertTrue(track.highResThumbnailUrl?.contains("w544-h544") == true)
    }

    @MainActor
    func testStreamResolverAndPlaybackEndToEnd() async throws {
        let container = CadenceContainer()
        let resolved = await container.streamResolver.resolve(videoId: "dQw4w9WgXcQ")
        XCTAssertNotNil(resolved, "StreamResolver failed to resolve dQw4w9WgXcQ")

        let track = Track(id: "dQw4w9WgXcQ", title: "Never Gonna Give You Up", artists: ["Rick Astley"])
        container.audioEngine.setVolume(0)
        container.audioEngine.playTrack(track)

        for _ in 0..<40 {
            if container.audioEngine.isPlaying { break }
            try await Task.sleep(nanoseconds: 250_000_000)
        }
        XCTAssertTrue(container.audioEngine.isPlaying, "AudioEngine did not start playing within 10s (isBuffering=\(container.audioEngine.isBuffering))")
        let beforeSeekId = container.audioEngine.currentTrack?.id
        container.audioEngine.seekTo(ms: 30_000)
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertEqual(container.audioEngine.currentTrack?.id, beforeSeekId, "Seeking should not skip to the next track")
        container.audioEngine.togglePlayPause()
    }

    @MainActor
    func testHomeFeedSongsResolveAndPlay() async throws {
        let container = CadenceContainer()
        let feed = await container.ytmClient.fetchHome()
        XCTAssertFalse(feed.sections.isEmpty, "Home feed returned 0 sections")

        let songs = feed.sections.flatMap(\.items).compactMap { item -> Track? in
            if case .song(let t) = item { return t }
            return nil
        }
        XCTAssertFalse(songs.isEmpty, "Home feed had 0 playable .song items")

        var playedTrack: Track?
        for song in songs.prefix(1) {
            if let resolved = await container.streamResolver.resolve(videoId: song.id) {
                print("RESOLVED Home song '\(song.title)' (\(song.id)) via \(resolved.audio.sourceClient), clen=\(resolved.audio.contentLength)")
                container.audioEngine.setVolume(0)
                container.audioEngine.playTrack(song)
                for _ in 0..<24 {
                    if container.audioEngine.isPlaying { break }
                    try await Task.sleep(nanoseconds: 250_000_000)
                }
                if container.audioEngine.isPlaying {
                    var maxBand: Float = 0
                    var lastBeat: Float = 0
                    for _ in 0..<20 {
                        try await Task.sleep(nanoseconds: 100_000_000)
                        let (bands, beat) = container.audioEngine.fftAnalyzer.sampleSpectrum()
                        maxBand = max(maxBand, bands.max() ?? 0)
                        lastBeat = beat
                        if maxBand > 0.05 { break }
                    }
                    print("REAL FFT CHECK: isStreaming=\(container.audioEngine.isUsingStreamingPlayer) maxBand=\(maxBand) beat=\(lastBeat)")
                    XCTAssertGreaterThan(maxBand, 0.05, "Real FFT analyzer should receive non-baseline PCM energy during playback")
                    playedTrack = song
                    container.audioEngine.togglePlayPause()
                    break
                } else {
                    print("FAILED TO PLAY Home song '\(song.title)' (\(song.id))")
                }
            } else {
                print("UNRESOLVED Home song '\(song.title)' (\(song.id))")
            }
        }
        _ = try XCTUnwrap(playedTrack, "None of the first 8 Home songs played")
    }

    @MainActor
    func testDefaultDeviceNameAndSettingsCompatibility() throws {
        XCTAssertFalse(CadenceConnectClient.defaultLocalDeviceName().isEmpty)

        let legacyJson = """
        {
            "eqEnabled": true,
            "eqBandsDb": [1, 2, 0, 0, 0, 0, 0, 0, 0, 0],
            "crossfadeSeconds": 4,
            "skipSponsorSegments": false,
            "autoplayEnabled": true,
            "connectRelayUrl": "wss://cadence-connect.sidhparikh.workers.dev",
            "deviceName": "My MacBook"
        }
        """.data(using: .utf8)!

        let decoded = try JSONDecoder().decode(AppSettings.self, from: legacyJson)
        XCTAssertTrue(decoded.eqEnabled)
        XCTAssertEqual(decoded.crossfadeSeconds, 4)
        XCTAssertFalse(decoded.skipSponsorSegments)
        XCTAssertEqual(decoded.deviceName, "My MacBook")
        XCTAssertEqual(decoded.maxCacheSizeMb, 4096)
        XCTAssertEqual(decoded.prefetchCount, 3)
        XCTAssertTrue(decoded.smartHeadCaching)
    }

    @MainActor
    func testCadenceConnectTwoDevicesDiscoverEachOther() async throws {
        let roomKey = "cadence_test_room_\(UUID().uuidString.prefix(8))"
        let relay = "wss://cadence-connect.sidhparikh.workers.dev"

        let macClient = CadenceConnectClient(deviceIdOverride: "test-mac-\(UUID().uuidString.prefix(6))")
        let iphoneClient = CadenceConnectClient(deviceIdOverride: "test-iphone-\(UUID().uuidString.prefix(6))")

        macClient.connect(relayBaseUrl: relay, accountKey: roomKey, customDeviceName: "Mac Test")
        iphoneClient.connect(relayBaseUrl: relay, accountKey: roomKey, customDeviceName: "iPhone Test")

        var discovered = false
        for _ in 0..<30 {
            if macClient.devices.contains(where: { $0.deviceId == iphoneClient.deviceId }) &&
                iphoneClient.devices.contains(where: { $0.deviceId == macClient.deviceId }) {
                discovered = true
                break
            }
            try await Task.sleep(nanoseconds: 250_000_000)
        }
        XCTAssertTrue(discovered, "Two devices on the same accountKey did not discover each other (mac=\(macClient.devices.count), iphone=\(iphoneClient.devices.count))")

        let track = Track(id: "dQw4w9WgXcQ", title: "Connect Sync Test", artists: ["Tester"])
        macClient.publishState(track: track, isPlaying: true, positionMs: 12_000)

        var syncedTitle = false
        for _ in 0..<20 {
            if iphoneClient.devices.first(where: { $0.deviceId == macClient.deviceId })?.trackTitle == "Connect Sync Test" {
                syncedTitle = true
                break
            }
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        XCTAssertTrue(syncedTitle, "iPhone client did not receive trackTitle update from Mac client")

        macClient.disconnect()
        iphoneClient.disconnect()
    }

    @MainActor
    func testLruCacheEvictionAndClearCache() throws {
        let container = CadenceContainer()
        let engine = container.audioEngine
        engine.clearPlaybackCache()

        // Create 2 cached files in cacheDir with different modification dates (total > 64 MB limit)
        let oldFile = engine.cacheDir.appendingPathComponent("old_track_test.m4a")
        let newFile = engine.cacheDir.appendingPathComponent("new_track_test.m4a")
        let dlFile = engine.downloadsDir.appendingPathComponent("downloaded_test.m4a")

        let chunk35Mb = Data(count: 35 * 1024 * 1024)
        try chunk35Mb.write(to: oldFile)
        try chunk35Mb.write(to: newFile)
        try Data("offline".utf8).write(to: dlFile)

        try FileManager.default.setAttributes([.modificationDate: Date().addingTimeInterval(-300)], ofItemAtPath: oldFile.path)
        try FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: newFile.path)

        let prevLimit = engine.settings.maxCacheSizeMb
        engine.settings.maxCacheSizeMb = 64
        engine.enforceCacheLimit()

        XCTAssertFalse(FileManager.default.fileExists(atPath: oldFile.path), "Oldest cached file should be evicted by LRU")
        XCTAssertTrue(FileManager.default.fileExists(atPath: newFile.path), "Newest cached file should be retained")

        engine.clearPlaybackCache()
        XCTAssertFalse(FileManager.default.fileExists(atPath: newFile.path), "clearPlaybackCache should delete cached files")
        XCTAssertTrue(FileManager.default.fileExists(atPath: dlFile.path), "clearPlaybackCache must never delete offline downloads")

        try? FileManager.default.removeItem(at: dlFile)
        engine.settings.maxCacheSizeMb = prevLimit
    }

    func testKineticLyricsWordTiming() {
        XCTAssertEqual(StageVisualizerStyle.allCases.count, 5)

        let synced = LyricsData(
            lines: [
                LyricLine(startMs: 0, text: "We were"),
                LyricLine(startMs: 2000, endMs: 5000, text: "never knew somebody like you"),
            ],
            isSynced: true,
            source: "test"
        )

        let early = KineticLyricsResolver.resolve(
            lyrics: synced,
            positionMs: 2100,
            durationMs: 10000,
            fallbackTitle: "Song",
            fallbackArtist: "Artist"
        )
        XCTAssertEqual(early.currentWord, "never")
        XCTAssertEqual(early.nextWord, "knew")
        XCTAssertNil(early.previousWord)
        XCTAssertFalse(early.isWordSynced)

        let mid = KineticLyricsResolver.resolve(
            lyrics: synced,
            positionMs: 3600,
            durationMs: 10000,
            fallbackTitle: "Song",
            fallbackArtist: "Artist"
        )
        XCTAssertEqual(mid.currentWord, "somebody")
        XCTAssertEqual(mid.previousWord, "knew")
        XCTAssertEqual(mid.nextWord, "like")

        let fallback = KineticLyricsResolver.resolve(
            lyrics: nil,
            positionMs: 500,
            durationMs: 10000,
            fallbackTitle: "Mind Mischief",
            fallbackArtist: "Tame Impala"
        )
        XCTAssertEqual(fallback.currentWord, "Mind Mischief")
        XCTAssertEqual(fallback.nextWord, "Tame Impala")
    }

    @MainActor
    func testTtmlWordSyncedLyricsParsingAndLiveFetch() async {
        let sampleTtml = """
        <tt xmlns="http://www.w3.org/ns/ttml">
          <body>
            <div>
              <p begin="27.395" end="28.960">
                <span begin="27.395" end="27.549">I</span>
                <span begin="27.549" end="27.740">been</span>
                <span begin="27.740" end="28.077">tryna</span>
                <span begin="28.077" end="28.960">call</span>
              </p>
            </div>
          </body>
        </tt>
        """
        let parsed = LyricsAndSponsorClient.parseTtml(sampleTtml)
        XCTAssertEqual(parsed.count, 1)
        XCTAssertEqual(parsed[0].words.count, 4)
        XCTAssertEqual(parsed[0].words[2].text, "tryna")
        XCTAssertEqual(parsed[0].words[2].startMs, 27740)

        let data = LyricsData(lines: parsed, isSynced: true, source: "test")
        let resolved = KineticLyricsResolver.resolve(
            lyrics: data,
            positionMs: 27850,
            durationMs: 200_000,
            fallbackTitle: "Blinding Lights",
            fallbackArtist: "The Weeknd"
        )
        XCTAssertTrue(resolved.isWordSynced)
        XCTAssertEqual(resolved.currentWord, "tryna")
        XCTAssertEqual(resolved.previousWord, "been")
        XCTAssertEqual(resolved.nextWord, "call")

        let auth = AuthStore()
        let ytm = YtmClient(authStore: auth)
        let client = LyricsAndSponsorClient(ytmClient: ytm)
        let track = Track(id: "4NRXx6U8ABQ", title: "Blinding Lights (Official Audio)", artists: ["The Weeknd"], durationSeconds: 200)
        let live = await client.fetchLyrics(track: track)
        XCTAssertNotNil(live)
        XCTAssertTrue(live?.hasWordTiming == true, "Expected live word-synced TTML for Blinding Lights, got source=\(live?.source ?? "nil")")
    }

    @MainActor
    func testCleanArtistAndLrclibWordSyncYaml() async {
        XCTAssertEqual(LyricsAndSponsorClient.cleanArtistName("Song • Tame Impala"), "Tame Impala")
        XCTAssertEqual(LyricsAndSponsorClient.cleanArtistName("Video • Justice, Tame Impala • 12M views"), "Justice, Tame Impala")

        let sampleYaml = """
        version: '1.0'
        lines:
        - text: Ever since I was a small boy
          start_ms: 14290
          end_ms: 18110
          words:
          - text: 'Ever '
            start_ms: 14290
          - text: 'since '
            start_ms: 14630
          - text: 'I '
            start_ms: 15150
        """
        let parsedYaml = LyricsAndSponsorClient.parseLrclibYaml(sampleYaml)
        XCTAssertEqual(parsedYaml.count, 1)
        XCTAssertEqual(parsedYaml[0].words.count, 3)
        XCTAssertEqual(parsedYaml[0].words[1].text, "since")
        XCTAssertEqual(parsedYaml[0].words[1].startMs, 14630)
        XCTAssertEqual(parsedYaml[0].words[1].endMs, 15150)

        let auth = AuthStore()
        let ytm = YtmClient(authStore: auth)
        let client = LyricsAndSponsorClient(ytmClient: ytm)
        let track = Track(
            id: "test_pf",
            title: "Posthumous Forgiveness",
            artists: ["Song • Tame Impala"],
            durationSeconds: 366
        )
        let live = await client.fetchLyrics(track: track)
        XCTAssertNotNil(live)
        XCTAssertTrue(live?.isSynced == true, "Expected synced lyrics for Posthumous Forgiveness, got source=\(live?.source ?? "nil")")
        XCTAssertTrue(live?.hasWordTiming == true, "Expected word-synced LRCLIB YAML for Posthumous Forgiveness, got source=\(live?.source ?? "nil")")

        // At 0:00.500 (before vocals at 14.29s), KineticStageView must show instrumental note, NOT "Ever"
        let intro = KineticLyricsResolver.resolve(
            lyrics: live,
            positionMs: 500,
            durationMs: 366_000,
            fallbackTitle: track.title,
            fallbackArtist: "Tame Impala"
        )
        XCTAssertEqual(intro.currentWord, "♪")
    }

    @MainActor
    func testForegroundPlaybackNotKilledByConcurrentPrefetch() async throws {
        let container = CadenceContainer()
        container.audioEngine.clearPlaybackCache()

        let q = [
            Track(id: "BgK_Er7WZVg", title: "Mind Mischief", artists: ["Tame Impala"]),
            Track(id: "pFptt7Cargc", title: "Let It Happen", artists: ["Tame Impala"]),
            Track(id: "sBzrzS1Ag_g", title: "The Less I Know The Better", artists: ["Tame Impala"]),
        ]
        container.audioEngine.setVolume(0)
        container.audioEngine.playTrack(q[0], inQueue: q, startIndex: 0, sourceLabel: "Test Queue")
        // Also simulate prefetchUpcoming being triggered while buffering
        container.audioEngine.prefetchUpcoming()

        for _ in 0..<40 {
            if container.audioEngine.isPlaying { break }
            try await Task.sleep(nanoseconds: 250_000_000)
        }
        XCTAssertTrue(container.audioEngine.isPlaying, "Foreground track should play even with prefetch queue active (err=\(container.audioEngine.playbackError ?? "none"))")
        XCTAssertNil(container.audioEngine.playbackError)
        container.audioEngine.togglePlayPause()
    }
}
