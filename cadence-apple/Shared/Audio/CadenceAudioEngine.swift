import Accelerate
import AVFoundation
import Foundation
import MediaPlayer
#if os(macOS)
import AppKit
import CoreAudio
#elseif os(iOS)
import UIKit
#endif
import MediaToolbox

private struct SavedPlaybackState: Codable {
    let queue: [Track]
    let queueIndex: Int
    let queueSourceLabel: String
    let autoplayStartIndex: Int?
    let positionMs: Int
    let durationMs: Int
    let repeatModeRaw: Int
    let shuffleEnabled: Bool
    let volume: Float
}

enum RepeatMode: Int, CaseIterable {
    case off = 0
    case all = 1
    case one = 2
}

/// Real-time 1024-sample Hann-windowed vDSP FFT analyzer with adaptive per-band decay.
final class AppleAudioFftAnalyzer: @unchecked Sendable {
    private let fftSize = 1024
    let bandCount = 32
    private let halfBands = 16

    private let lock = NSLock()
    private var ring = [Float](repeating: 0, count: 1024)
    private var ringPos = 0
    private var filled = 0
    private var sampleRate: Float = 48000

    private var hann: [Float]
    private let fftSetup: FFTSetup?
    private var displayBands = [Float](repeating: 0.04, count: 32)
    private var bandActivity = [Float](repeating: 0.35, count: 32)
    private var displayBeat: Float = 0
    private var beatBaseline: Float = 0.15
    private var runningPeakDb: Double = -36.0
    private var lastSampleTime: CFTimeInterval = 0
    private var lastPushTime: CFTimeInterval = 0
    private var externalBands = [Float](repeating: 0.04, count: 32)
    private var externalBeat: Float = 0
    private var lastExternalFftTime: CFTimeInterval = 0

    init() {
        hann = [Float](repeating: 0, count: fftSize)
        vDSP_hann_window(&hann, vDSP_Length(fftSize), Int32(vDSP_HANN_NORM))
        fftSetup = vDSP_create_fftsetup(vDSP_Length(10), FFTRadix(kFFTRadix2))
    }

    deinit {
        if let setup = fftSetup {
            vDSP_destroy_fftsetup(setup)
        }
    }

    func push(buffer: AVAudioPCMBuffer) {
        guard let channelData = buffer.floatChannelData else { return }
        let frameCount = Int(buffer.frameLength)
        let channels = Int(buffer.format.channelCount)
        guard frameCount > 0, channels > 0 else { return }

        lock.lock()
        lastPushTime = CFAbsoluteTimeGetCurrent()
        sampleRate = Float(buffer.format.sampleRate)
        for f in 0..<frameCount {
            var sum: Float = 0
            for ch in 0..<channels {
                sum += channelData[ch][f]
            }
            ring[ringPos] = sum / Float(channels)
            ringPos = (ringPos + 1) % fftSize
            if filled < fftSize { filled += 1 }
        }
        lock.unlock()
    }

    func push(audioBufferList: UnsafePointer<AudioBufferList>, frameCount: Int, sampleRate sr: Float) {
        guard frameCount > 0 else { return }
        let abl = UnsafeMutableAudioBufferListPointer(UnsafeMutablePointer(mutating: audioBufferList))
        guard !abl.isEmpty else { return }

        lock.lock()
        lastPushTime = CFAbsoluteTimeGetCurrent()
        if sr > 0 { sampleRate = sr }
        if abl.count == 1, let mData = abl[0].mData {
            // Interleaved or mono Float32
            let ch = max(1, Int(abl[0].mNumberChannels))
            let ptr = mData.assumingMemoryBound(to: Float.self)
            for f in 0..<frameCount {
                var sum: Float = 0
                for c in 0..<ch {
                    sum += ptr[f * ch + c]
                }
                ring[ringPos] = sum / Float(ch)
                ringPos = (ringPos + 1) % fftSize
                if filled < fftSize { filled += 1 }
            }
        } else {
            // Non-interleaved Float32 buffers (1 buffer per channel)
            let ch = abl.count
            for f in 0..<frameCount {
                var sum: Float = 0
                var valid = 0
                for c in 0..<ch {
                    if let mData = abl[c].mData {
                        let ptr = mData.assumingMemoryBound(to: Float.self)
                        sum += ptr[f]
                        valid += 1
                    }
                }
                if valid > 0 {
                    ring[ringPos] = sum / Float(valid)
                    ringPos = (ringPos + 1) % fftSize
                    if filled < fftSize { filled += 1 }
                }
            }
        }
        lock.unlock()
    }

    func pushExternalSpectrum(bands: [Float], beat: Float) {
        guard bands.count == bandCount else { return }
        lock.lock()
        externalBands = bands
        externalBeat = beat
        lastExternalFftTime = CFAbsoluteTimeGetCurrent()
        lock.unlock()
    }

    func sampleSpectrum() -> ([Float], Float) {
        let now = CFAbsoluteTimeGetCurrent()
        lock.lock()
        if now - lastSampleTime < 0.008 {
            let cached = (displayBands, displayBeat)
            lock.unlock()
            return cached
        }
        lastSampleTime = now
        if (now - lastExternalFftTime) < 0.45 {
            for i in 0..<bandCount {
                let target = externalBands[i]
                let prev = displayBands[i]
                displayBands[i] = prev + (target - prev) * (target > prev ? 0.55 : 0.24)
            }
            displayBeat = displayBeat + (externalBeat - displayBeat) * (externalBeat > displayBeat ? 0.55 : 0.24)
            let out = (displayBands, displayBeat)
            lock.unlock()
            return out
        }
        let hasRecentPcm = (now - lastPushTime) < 0.35 && filled >= fftSize
        let sr = sampleRate
        var windowed = [Float](repeating: 0, count: fftSize)
        if hasRecentPcm {
            for i in 0..<fftSize {
                windowed[i] = ring[(ringPos + i) % fftSize] * hann[i]
            }
        }
        lock.unlock()

        if !hasRecentPcm {
            return ([Float](repeating: 0.04, count: bandCount), 0)
        }

        guard let setup = fftSetup else {
            return (displayBands, displayBeat)
        }

        let halfN = fftSize / 2
        var realp = [Float](repeating: 0, count: halfN)
        var imagp = [Float](repeating: 0, count: halfN)
        var mags = [Float](repeating: 0, count: halfN)

        realp.withUnsafeMutableBufferPointer { rBuf in
            imagp.withUnsafeMutableBufferPointer { iBuf in
                var split = DSPSplitComplex(realp: rBuf.baseAddress!, imagp: iBuf.baseAddress!)
                windowed.withUnsafeBytes { raw in
                    let complexPtr = raw.bindMemory(to: DSPComplex.self).baseAddress!
                    vDSP_ctoz(complexPtr, 2, &split, 1, vDSP_Length(halfN))
                }
                vDSP_fft_zrip(setup, &split, 1, vDSP_Length(10), FFTDirection(kFFTDirection_Forward))
                vDSP_zvmags(&split, 1, &mags, 1, vDSP_Length(halfN))
            }
        }

        let fMin: Double = 48.0
        let fMax: Double = min(Double(sr) * 0.5, 12000.0)
        var tiltedDbs = [Double](repeating: -60.0, count: halfBands)
        var framePeakDb: Double = -55.0

        for i in 0..<halfBands {
            let f0 = fMin * pow(fMax / fMin, Double(i) / Double(halfBands))
            let f1 = fMin * pow(fMax / fMin, Double(i + 1) / Double(halfBands))
            let k0 = max(1, min(halfN - 1, Int(f0 * Double(fftSize) / Double(sr))))
            let k1 = max(k0, min(halfN - 1, Int(f1 * Double(fftSize) / Double(sr))))

            var peakMag: Float = 0
            for k in k0...k1 {
                let mag = sqrt(mags[k]) / Float(fftSize)
                if mag > peakMag { peakMag = mag }
            }

            let db = 20.0 * log10(max(Double(peakMag), 1e-5))
            let normI = Double(i) / Double(max(1, halfBands - 1))
            let tiltedDb = db + normI * 9.0
            tiltedDbs[i] = tiltedDb
            if tiltedDb > framePeakDb { framePeakDb = tiltedDb }
        }

        // Smooth automatic gain control so loud tracks don't clip every band to 1.0
        if framePeakDb > runningPeakDb {
            runningPeakDb = runningPeakDb * 0.80 + framePeakDb * 0.20
        } else {
            runningPeakDb = runningPeakDb * 0.992 + framePeakDb * 0.008
        }
        let topDb = max(-32.0, runningPeakDb + 2.0)
        let floorDb = topDb - 44.0

        var rawBands = [Float](repeating: 0.04, count: bandCount)
        var bassSum: Float = 0
        for i in 0..<halfBands {
            let normalized = max(0.04, min(1.0, (tiltedDbs[i] - floorDb) / max(12.0, topDb - floorDb)))
            let punchy = Float(max(0.04, min(1.0, pow(normalized, 1.35))))
            if i < 4 { bassSum += punchy }
            rawBands[halfBands - 1 - i] = punchy
            rawBands[halfBands + i] = punchy
        }

        for i in 0..<bandCount {
            let target = rawBands[i]
            let cur = displayBands[i]
            let isHit = target > cur + 0.03 || target > 0.36
            bandActivity[i] = isHit
                ? min(1, bandActivity[i] * 0.94 + 0.06)
                : max(0, bandActivity[i] * 0.992)

            if target > cur {
                displayBands[i] = cur * 0.72 + target * 0.28
            } else {
                let decayKeep = 0.92 - bandActivity[i] * 0.14
                displayBands[i] = cur * decayKeep + target * (1 - decayKeep)
            }
        }

        let rawBeat = min(1, max(0, bassSum / 4.0))
        beatBaseline = beatBaseline * 0.96 + rawBeat * 0.04
        let dropBoost = max(0, (rawBeat - beatBaseline) * 0.85)
        let targetBeat = min(1, max(0, rawBeat * 0.55 + dropBoost))
        displayBeat = targetBeat > displayBeat
            ? displayBeat * 0.70 + targetBeat * 0.30
            : displayBeat * 0.90 + targetBeat * 0.10

        return (displayBands, displayBeat)
    }

    func reset() {
        lock.lock()
        ring = [Float](repeating: 0, count: fftSize)
        ringPos = 0
        filled = 0
        lock.unlock()
        displayBands = [Float](repeating: 0.04, count: bandCount)
        bandActivity = [Float](repeating: 0.35, count: bandCount)
        displayBeat = 0
        beatBaseline = 0.15
        runningPeakDb = -36.0
        lastSampleTime = 0
    }
}

#if os(macOS)
@available(macOS 14.2, *)
final class MacSystemAudioTap: @unchecked Sendable {
    private var tapID: AudioObjectID = kAudioObjectUnknown
    private var aggregateDeviceID: AudioObjectID = kAudioObjectUnknown
    private var ioProcID: AudioDeviceIOProcID?
    private var isRunning = false
    private var tapSampleRate: Float = 48000

    deinit {
        stop()
    }

    func start(analyzer: AppleAudioFftAnalyzer) {
        guard !isRunning else { return }

        let tapDesc = CATapDescription(stereoGlobalTapButExcludeProcesses: [])
        tapDesc.muteBehavior = .unmuted
        tapDesc.isPrivate = true
        tapDesc.name = "Cadence Pulse Tap"

        var newTapID: AudioObjectID = kAudioObjectUnknown
        guard AudioHardwareCreateProcessTap(tapDesc, &newTapID) == noErr,
              newTapID != kAudioObjectUnknown else {
            return
        }
        tapID = newTapID

        var asbd = AudioStreamBasicDescription()
        var asbdSize = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        var fmtAddr = AudioObjectPropertyAddress(
            mSelector: kAudioTapPropertyFormat,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        if AudioObjectGetPropertyData(tapID, &fmtAddr, 0, nil, &asbdSize, &asbd) == noErr,
           asbd.mSampleRate > 0 {
            tapSampleRate = Float(asbd.mSampleRate)
        }

        let aggDesc: [String: Any] = [
            kAudioAggregateDeviceNameKey: "Cadence Pulse Aggregate",
            kAudioAggregateDeviceUIDKey: "com.cadence.pulse.agg.\(UUID().uuidString)",
            kAudioAggregateDeviceIsPrivateKey: true,
            kAudioAggregateDeviceTapAutoStartKey: true,
            kAudioAggregateDeviceTapListKey: [
                [
                    kAudioSubTapUIDKey: tapDesc.uuid.uuidString,
                    kAudioSubTapDriftCompensationKey: false,
                ]
            ],
        ]
        var newAggID: AudioObjectID = kAudioObjectUnknown
        guard AudioHardwareCreateAggregateDevice(aggDesc as CFDictionary, &newAggID) == noErr,
              newAggID != kAudioObjectUnknown else {
            stop()
            return
        }
        aggregateDeviceID = newAggID

        // Request 256-frame buffer (~5.3 ms at 48 kHz) for <10 ms real-time visualizer latency
        var frames: UInt32 = 256
        var bufAddr = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyBufferFrameSize,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        AudioObjectSetPropertyData(aggregateDeviceID, &bufAddr, 0, nil, UInt32(MemoryLayout<UInt32>.size), &frames)

        let sr = tapSampleRate
        var newProcID: AudioDeviceIOProcID?
        let status = AudioDeviceCreateIOProcIDWithBlock(&newProcID, aggregateDeviceID, nil) { _, inInputData, _, _, _ in
            let buf = inInputData.pointee.mBuffers
            let ch = max(1, Int(buf.mNumberChannels))
            let bytesPerFrame = MemoryLayout<Float>.size * ch
            let frameCount = Int(buf.mDataByteSize) / max(1, bytesPerFrame)
            if frameCount > 0 {
                analyzer.push(audioBufferList: inInputData, frameCount: frameCount, sampleRate: sr)
            }
        }
        guard status == noErr, let procID = newProcID else {
            stop()
            return
        }
        ioProcID = procID

        guard AudioDeviceStart(aggregateDeviceID, procID) == noErr else {
            stop()
            return
        }
        isRunning = true
    }

    func stop() {
        if let procID = ioProcID, aggregateDeviceID != kAudioObjectUnknown {
            AudioDeviceStop(aggregateDeviceID, procID)
            AudioDeviceDestroyIOProcID(aggregateDeviceID, procID)
        }
        ioProcID = nil
        if aggregateDeviceID != kAudioObjectUnknown {
            AudioHardwareDestroyAggregateDevice(aggregateDeviceID)
            aggregateDeviceID = kAudioObjectUnknown
        }
        if tapID != kAudioObjectUnknown {
            AudioHardwareDestroyProcessTap(tapID)
            tapID = kAudioObjectUnknown
        }
        isRunning = false
    }
}
#endif

@MainActor
final class CadenceAudioEngine: ObservableObject {
    @Published private(set) var currentTrack: Track?
    @Published private(set) var queue: [Track] = []
    @Published private(set) var queueIndex: Int = -1
    @Published private(set) var queueSourceLabel: String = "Up Next"
    @Published private(set) var autoplayStartIndex: Int? = nil
    @Published private(set) var isPlaying: Bool = false
    @Published private(set) var isBuffering: Bool = false
    @Published private(set) var positionMs: Int = 0
    @Published private(set) var durationMs: Int = 0
    @Published private(set) var repeatMode: RepeatMode = .off
    @Published private(set) var shuffleEnabled: Bool = false
    @Published private(set) var lyrics: LyricsData?
    @Published private(set) var relatedTracks: [Track] = []
    @Published private(set) var downloadedIds: Set<String> = []
    @Published private(set) var isUsingStreamingPlayer: Bool = false
    @Published private(set) var isUsingWebViewPlayer: Bool = false
    @Published var isVideoMode: Bool = false
    @Published var volume: Float = 1.0
    @Published var playbackError: String? = nil
    @Published var settings: AppSettings = AppSettings()

    let fftAnalyzer = AppleAudioFftAnalyzer()

    private let ytmClient: YtmClient
    private let streamResolver: StreamResolver
    private let lyricsSponsorClient: LyricsAndSponsorClient
    private let connectClient: CadenceConnectClient

    private let engine = AVAudioEngine()
    private let playerNode = AVAudioPlayerNode()
    private let eqNode = AVAudioUnitEQ(numberOfBands: 10)
    private var audioFile: AVAudioFile?
    private var avPlayer: AVPlayer?
    private var avPlayerEndObserver: NSObjectProtocol?
    private var avPlayerStatusObs: NSKeyValueObservation?
    private var currentStreamingClient: String? = nil
    private var currentStreamingStartAtMs: Int = 0
    private var streamingRetryCount: Int = 0
    private let webViewPlayer = WebViewAudioPlayer()
    private var webViewAnchorTime: Date = .distantPast
    private var webViewAnchorPosMs: Int = 0
    private var webViewRetryStepByVideoId: [String: Int] = [:]
    private var seekFrameOffset: AVAudioFramePosition = 0
    private var playbackGeneration = 0
    private var scheduleGeneration = 0
    private var progressTimer: Timer?
    private var prefetchTask: Task<Void, Never>?
    private var activeCacheTasks: [String: Task<Void, Never>] = [:]
    private var sponsorSegments: [SponsorSegment] = []
    private var lastSkippedSegmentEndMs = -1
    private var isFetchingAutoplay = false
    private var radioSeedTrackId: String? = nil
    private var radioPlaylistId: String? = nil
    private var radioContinuation: String? = nil
    private var currentCpn: String = ""
    private var currentWatchtimeUrl: String? = nil
    private var lastWatchtimeBucket: Int = 0
    private var watchtimeFinalSent: Bool = false
    #if os(macOS)
    private var macAudioTap: AnyObject?
    #endif

    let cacheDir: URL
    let downloadsDir: URL
    private let settingsKey = "cadence_apple_settings_v1"
    private let playbackStateUrl: URL
    private var isRestoredPendingPlayback: Bool = false
    private var lastPlaybackStateSaveTime: Date = .distantPast

    init(
        ytmClient: YtmClient,
        streamResolver: StreamResolver,
        lyricsSponsorClient: LyricsAndSponsorClient,
        connectClient: CadenceConnectClient
    ) {
        self.ytmClient = ytmClient
        self.streamResolver = streamResolver
        self.lyricsSponsorClient = lyricsSponsorClient
        self.connectClient = connectClient

        let appSup = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        let cadenceDir = appSup.appendingPathComponent("Cadence", isDirectory: true)
        cacheDir = appSup.appendingPathComponent("CadenceStreamCache", isDirectory: true)
        downloadsDir = appSup.appendingPathComponent("CadenceDownloads", isDirectory: true)
        playbackStateUrl = cadenceDir.appendingPathComponent("playback_state_v1.json")
        try? FileManager.default.createDirectory(at: cadenceDir, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: cacheDir, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: downloadsDir, withIntermediateDirectories: true)

        loadSettings()
        refreshDownloadedIds()
        setupAudioEngine()
        setupRemoteCommands()
        wireConnectCallbacks()
        wireWebViewPlayerCallbacks()
        restorePlaybackState()
        registerLifecycleObservers()
    }

    #if os(macOS)
    func attachVideoContainer(_ container: NSView) {
        webViewPlayer.attachVideoContainer(container)
    }

    func detachVideoContainer() {
        webViewPlayer.detachVideoContainer()
    }
    #endif

    private func wireWebViewPlayerCallbacks() {
        webViewPlayer.onReady = { [weak self] durMs in
            guard let self, self.isUsingWebViewPlayer else { return }
            if durMs > 0 { self.durationMs = durMs }
            self.isBuffering = false
            self.isPlaying = true
            self.playbackError = nil
            #if os(macOS)
            if self.isVideoMode {
                self.webViewPlayer.reapplyVideoModeCss()
            }
            #endif
            self.webViewAnchorTime = Date()
            self.startProgressTimer()
            self.updateNowPlayingInfo()
            self.publishConnectState()
            self.prefetchUpcoming()
            self.syncMacAudioTap()
            self.connectClient.sendDebugLog(
                level: "info",
                category: "playback",
                message: "webview_player_ready",
                meta: [
                    "videoId": self.currentTrack?.id ?? "",
                    "durationMs": "\(self.durationMs)",
                ]
            )
        }
        webViewPlayer.onProgress = { [weak self] posMs, durMs, playing in
            guard let self, self.isUsingWebViewPlayer else { return }
            if durMs > 0 { self.durationMs = durMs }
            if abs(posMs - self.positionMs) > 90 || !playing || self.webViewAnchorTime == .distantPast {
                self.webViewAnchorPosMs = posMs
                self.webViewAnchorTime = Date()
                self.positionMs = max(0, min(max(1, self.durationMs), posMs))
            }
            self.isPlaying = playing
            self.syncMacAudioTap()
            self.savePlaybackState(force: false)
            if self.settings.skipSponsorSegments {
                for seg in self.sponsorSegments where posMs >= seg.startMs && posMs < seg.endMs - 500 && seg.endMs != self.lastSkippedSegmentEndMs {
                    self.lastSkippedSegmentEndMs = seg.endMs
                    self.seekTo(ms: seg.endMs)
                    break
                }
            }
        }
        webViewPlayer.onEnded = { [weak self] in
            guard let self, self.isUsingWebViewPlayer else { return }
            self.skipNext(naturalEnd: true)
        }
        webViewPlayer.onError = { [weak self] msg in
            guard let self, self.isUsingWebViewPlayer else { return }
            let vid = self.currentTrack?.id ?? ""
            let step = self.webViewRetryStepByVideoId[vid] ?? 0
            if !vid.isEmpty && step == 0 && msg.contains("timed out") {
                self.webViewRetryStepByVideoId[vid] = 1
                let nextUrl = "https://www.youtube.com/watch?v={videoId}"
                self.connectClient.sendDebugLog(
                    level: "warn",
                    category: "playback",
                    message: "webview_player_retry",
                    meta: ["videoId": vid, "step": "1", "url": nextUrl, "error": msg]
                )
                self.isBuffering = true
                self.webViewPlayer.clearPreloaded()
                self.webViewPlayer.load(
                    videoId: vid,
                    startAtMs: self.positionMs,
                    volume: self.volume,
                    rate: self.settings.playbackSpeed,
                    urlTemplate: nextUrl
                )
                return
            }
            if !vid.isEmpty && step < 2 {
                self.webViewRetryStepByVideoId[vid] = 2
                let gen = self.playbackGeneration
                let resumeMs = self.positionMs
                self.isBuffering = true
                self.isUsingWebViewPlayer = false
                self.playbackError = nil
                self.connectClient.sendDebugLog(
                    level: "warn",
                    category: "playback",
                    message: "webview_fallback_to_native",
                    meta: ["videoId": vid, "error": msg]
                )
                Task { [weak self] in
                    guard let self, gen == self.playbackGeneration else { return }
                    if let resolved = await self.streamResolver.resolve(
                        videoId: vid,
                        forceRefresh: true
                    ), gen == self.playbackGeneration {
                        if resolved.audio.sourceClient == "IOS" {
                            let cachedUrl = self.cacheDir.appendingPathComponent("\(vid).m4a")
                            if await self.downloadFastRangeM4A(format: resolved.audio, to: cachedUrl),
                               gen == self.playbackGeneration {
                                self.enforceCacheLimit()
                                await self.playLocalAudioFile(cachedUrl, startAtMs: resumeMs, generation: gen)
                                self.prefetchUpcoming()
                                return
                            }
                            self.connectClient.sendDebugLog(
                                level: "warn",
                                category: "stream",
                                message: "fallback_range_download_failed",
                                meta: ["videoId": vid, "sourceClient": resolved.audio.sourceClient]
                            )
                        } else {
                            self.startStreamingPlayback(format: resolved.audio, startAtMs: resumeMs, generation: gen)
                            self.cacheStreamInBackground(videoId: vid, format: resolved.audio)
                            return
                        }
                    }
                    guard gen == self.playbackGeneration else { return }
                    self.isBuffering = false
                    self.isPlaying = false
                    self.playbackError = msg
                    self.connectClient.sendDebugLog(
                        level: "error",
                        category: "playback",
                        message: "webview_player_failed",
                        meta: ["videoId": vid, "error": msg]
                    )
                }
                return
            }
            self.isBuffering = false
            self.isPlaying = false
            self.playbackError = msg
            self.connectClient.sendDebugLog(
                level: "error",
                category: "playback",
                message: "webview_player_failed",
                meta: [
                    "videoId": vid,
                    "error": msg,
                ]
            )
        }
        webViewPlayer.onRemoteAction = { [weak self] action in
            guard let self, self.isUsingWebViewPlayer else { return }
            switch action {
            case "next": self.skipNext()
            case "prev": self.skipPrevious()
            case "toggle": self.togglePlayPause()
            case "play": if !self.isPlaying { self.togglePlayPause() }
            case "pause": if self.isPlaying { self.togglePlayPause() }
            default: break
            }
        }
        webViewPlayer.onSpectrum = { [weak self] bands, beat in
            self?.fftAnalyzer.pushExternalSpectrum(bands: bands, beat: beat)
        }
    }

    private func setupAudioEngine() {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, options: [])
        try? session.setActive(true)
        #endif

        let freqs: [Float] = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
        for (idx, f) in freqs.enumerated() {
            let band = eqNode.bands[idx]
            band.filterType = .parametric
            band.frequency = f
            band.bandwidth = 1.0
            band.gain = settings.eqEnabled ? settings.eqBandsDb[safe: idx] ?? 0 : 0
            band.bypass = !settings.eqEnabled
        }

        engine.attach(playerNode)
        engine.attach(eqNode)
        engine.connect(playerNode, to: eqNode, format: nil)
        engine.connect(eqNode, to: engine.mainMixerNode, format: nil)

        engine.mainMixerNode.installTap(onBus: 0, bufferSize: 1024, format: nil) { [weak self] buffer, _ in
            if self?.isUsingWebViewPlayer == false && self?.isUsingStreamingPlayer == false {
                self?.fftAnalyzer.push(buffer: buffer)
            }
        }

        try? engine.start()
    }

    func applyEqSettings() {
        let bassRatio = Float(max(0, min(100, settings.bassBoostStrength))) / 100.0
        let bassOffsets: [Float] = [6.0 * bassRatio, 4.0 * bassRatio, 2.0 * bassRatio]
        let eqActive = settings.eqEnabled || bassRatio > 0
        for i in 0..<10 {
            let baseGain = settings.eqEnabled ? (settings.eqBandsDb[safe: i] ?? 0) : 0
            let boost = i < bassOffsets.count ? bassOffsets[i] : 0
            eqNode.bands[i].bypass = !eqActive
            eqNode.bands[i].gain = max(-12, min(12, baseGain + boost))
        }
        saveSettings()
    }

    func applyPlaybackSpeed() {
        let clamped = max(0.5, min(2.0, settings.playbackSpeed))
        settings.playbackSpeed = clamped
        if isUsingStreamingPlayer, let player = avPlayer, isPlaying {
            player.rate = clamped
        } else if isUsingWebViewPlayer {
            webViewPlayer.setRate(clamped)
        }
        saveSettings()
    }

    func saveSettings() {
        if let data = try? JSONEncoder().encode(settings) {
            UserDefaults.standard.set(data, forKey: settingsKey)
        }
    }

    private func loadSettings() {
        if let data = UserDefaults.standard.data(forKey: settingsKey),
           let decoded = try? JSONDecoder().decode(AppSettings.self, from: data) {
            settings = decoded
        }
        if settings.deviceName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            settings.deviceName = CadenceConnectClient.defaultLocalDeviceName()
            saveSettings()
        }
    }

    private func registerLifecycleObservers() {
        #if os(macOS)
        NotificationCenter.default.addObserver(
            forName: NSApplication.willTerminateNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.savePlaybackState(force: true)
            }
        }
        #elseif os(iOS)
        NotificationCenter.default.addObserver(
            forName: UIApplication.willTerminateNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.savePlaybackState(force: true)
            }
        }
        NotificationCenter.default.addObserver(
            forName: UIApplication.willResignActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.savePlaybackState(force: true)
            }
        }
        #endif
    }

    func savePlaybackState(force: Bool = false) {
        if !force && Date().timeIntervalSince(lastPlaybackStateSaveTime) < 5.0 {
            return
        }
        guard !queue.isEmpty, currentTrack != nil else {
            try? FileManager.default.removeItem(at: playbackStateUrl)
            return
        }
        let clampedIndex = max(0, min(queueIndex, queue.count - 1))
        let state = SavedPlaybackState(
            queue: queue,
            queueIndex: clampedIndex,
            queueSourceLabel: queueSourceLabel,
            autoplayStartIndex: autoplayStartIndex,
            positionMs: max(0, positionMs),
            durationMs: max(0, durationMs),
            repeatModeRaw: repeatMode.rawValue,
            shuffleEnabled: shuffleEnabled,
            volume: volume
        )
        if let data = try? JSONEncoder().encode(state) {
            try? data.write(to: playbackStateUrl, options: .atomic)
            lastPlaybackStateSaveTime = Date()
        }
    }

    private func restorePlaybackState() {
        guard let data = try? Data(contentsOf: playbackStateUrl),
              let saved = try? JSONDecoder().decode(SavedPlaybackState.self, from: data),
              !saved.queue.isEmpty else {
            return
        }
        let idx = max(0, min(saved.queueIndex, saved.queue.count - 1))
        let restoredTrack = saved.queue[idx]
        queue = saved.queue
        queueIndex = idx
        currentTrack = restoredTrack
        queueSourceLabel = saved.queueSourceLabel
        autoplayStartIndex = saved.autoplayStartIndex
        durationMs = saved.durationMs > 0 ? saved.durationMs : restoredTrack.durationSeconds * 1000
        positionMs = max(0, min(max(1, durationMs), saved.positionMs))
        repeatMode = RepeatMode(rawValue: saved.repeatModeRaw) ?? .off
        shuffleEnabled = saved.shuffleEnabled
        isPlaying = false
        isBuffering = false
        isRestoredPendingPlayback = true
        setVolume(saved.volume)
        updateNowPlayingInfo()

        Task {
            let loadedLyrics = await lyricsSponsorClient.fetchLyrics(track: restoredTrack)
            if currentTrack?.id == restoredTrack.id {
                lyrics = loadedLyrics
            }
        }
    }

    // MARK: - Playback Controls

    func playTrack(
        _ track: Track,
        inQueue newQueue: [Track]? = nil,
        startIndex: Int = 0,
        sourceLabel: String = "Song Radio",
        startAtMs: Int = 0
    ) {
        if let newQueue {
            queue = newQueue
            queueIndex = max(0, min(startIndex, newQueue.count - 1))
            queueSourceLabel = sourceLabel
            autoplayStartIndex = nil
            if sourceLabel.localizedCaseInsensitiveContains("radio") {
                shuffleEnabled = false
            }
        } else {
            queue = [track]
            queueIndex = 0
            queueSourceLabel = "Radio • \(track.title)"
            autoplayStartIndex = nil
            shuffleEnabled = false
        }
        radioSeedTrackId = track.id
        radioPlaylistId = nil
        radioContinuation = nil

        loadAndPlay(track: track, startAtMs: startAtMs)

        // Fetch Radio Autoplay if single-track or radio start
        if queue.count <= 1 && settings.autoplayEnabled {
            Task {
                let upNext = await ytmClient.fetchUpNext(videoId: track.id)
                if let automix = upNext.automixPlaylistId, !automix.isEmpty {
                    radioPlaylistId = automix
                }
                if let cont = upNext.continuation, !cont.isEmpty {
                    radioContinuation = cont
                }
                let filtered = upNext.tracks.filter { $0.id != track.id }
                if !filtered.isEmpty, currentTrack?.id == track.id {
                    autoplayStartIndex = queue.count
                    queue.append(contentsOf: filtered)
                    savePlaybackState(force: true)
                    if isPlaying && !isBuffering {
                        prefetchUpcoming()
                    }
                }
                if let relId = upNext.relatedBrowseId {
                    relatedTracks = await ytmClient.fetchRelated(browseId: relId)
                }
            }
        }
    }

    func setVolume(_ v: Float) {
        let clamped = max(0, min(1, v))
        volume = clamped
        engine.mainMixerNode.outputVolume = clamped
        avPlayer?.volume = clamped
        webViewPlayer.setVolume(clamped)
    }

    func togglePlayPause() {
        guard let currentTrack else { return }
        if isRestoredPendingPlayback {
            isRestoredPendingPlayback = false
            loadAndPlay(track: currentTrack, startAtMs: positionMs)
            return
        }
        if isUsingWebViewPlayer {
            if isPlaying {
                webViewPlayer.pause()
                isPlaying = false
            } else {
                webViewPlayer.play()
                isPlaying = true
            }
            syncMacAudioTap()
        } else if isUsingStreamingPlayer {
            guard let player = avPlayer else { return }
            if isPlaying {
                player.pause()
                isPlaying = false
            } else {
                player.play()
                player.rate = max(0.5, min(2.0, settings.playbackSpeed))
                isPlaying = true
            }
        } else {
            if isPlaying {
                playerNode.pause()
                isPlaying = false
            } else {
                if !engine.isRunning { try? engine.start() }
                playerNode.play()
                isPlaying = true
            }
        }
        updateNowPlayingInfo()
        publishConnectState()
        savePlaybackState(force: true)
    }

    func seekTo(ms: Int) {
        if isRestoredPendingPlayback {
            positionMs = max(0, min(max(1, durationMs), ms))
            updateNowPlayingInfo()
            savePlaybackState(force: true)
            return
        }
        if isUsingWebViewPlayer {
            positionMs = ms
            webViewAnchorPosMs = ms
            webViewAnchorTime = Date()
            webViewPlayer.seek(toMs: ms)
            updateNowPlayingInfo()
            publishConnectState()
            return
        }
        if isUsingStreamingPlayer {
            guard let player = avPlayer else { return }
            positionMs = ms
            let cm = CMTime(value: Int64(max(0, ms)), timescale: 1000)
            player.seek(to: cm, toleranceBefore: .zero, toleranceAfter: .zero)
            updateNowPlayingInfo()
            publishConnectState()
            return
        }

        guard let file = audioFile else { return }
        let sr = file.processingFormat.sampleRate
        let targetFrame = max(0, min(file.length - 1, AVAudioFramePosition(Double(ms) / 1000.0 * sr)))
        let remaining = AVAudioFrameCount(max(0, file.length - targetFrame))
        guard remaining > 0 else { return }

        let wasPlaying = isPlaying
        scheduleGeneration += 1
        let schedGen = scheduleGeneration
        playerNode.stop()
        seekFrameOffset = targetFrame
        positionMs = ms

        playerNode.scheduleSegment(file, startingFrame: targetFrame, frameCount: remaining, at: nil, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor in
                self?.handleSegmentCompleted(scheduleGen: schedGen)
            }
        }
        if wasPlaying {
            if !engine.isRunning { try? engine.start() }
            playerNode.play()
        }
        updateNowPlayingInfo()
        publishConnectState()
    }

    func skipNext(naturalEnd: Bool = false) {
        guard !queue.isEmpty else { return }
        if repeatMode == .one, let cur = currentTrack {
            reportCurrentWatchtimeFinal(state: naturalEnd ? "ended" : "paused")
            seekTo(ms: 0)
            if !isPlaying { togglePlayPause() }
            _ = cur
            return
        }
        reportCurrentWatchtimeFinal(state: naturalEnd ? "ended" : "paused")
        if queueIndex + 1 < queue.count {
            queueIndex += 1
            loadAndPlay(track: queue[queueIndex])
        } else if repeatMode == .all {
            queueIndex = 0
            loadAndPlay(track: queue[0])
        } else if settings.autoplayEnabled, let cur = currentTrack {
            Task { @MainActor [weak self] in
                guard let self else { return }
                let seedId = self.radioSeedTrackId ?? cur.id
                let upNext = await self.ytmClient.fetchUpNext(
                    videoId: seedId,
                    playlistId: self.radioPlaylistId,
                    continuation: self.radioContinuation
                )
                if let cont = upNext.continuation, !cont.isEmpty {
                    self.radioContinuation = cont
                }
                if self.radioPlaylistId == nil, let automix = upNext.automixPlaylistId, !automix.isEmpty {
                    self.radioPlaylistId = automix
                }
                let existingIds = Set(self.queue.map(\.id))
                let unseen = upNext.tracks.filter { !existingIds.contains($0.id) }
                let toAdd = unseen.isEmpty ? upNext.tracks.filter { $0.id != cur.id } : unseen
                if !toAdd.isEmpty, self.currentTrack?.id == cur.id {
                    if self.autoplayStartIndex == nil { self.autoplayStartIndex = self.queue.count }
                    self.queue.append(contentsOf: toAdd)
                    if self.queueIndex + 1 < self.queue.count {
                        self.queueIndex += 1
                        self.loadAndPlay(track: self.queue[self.queueIndex])
                        return
                    }
                }
                self.isPlaying = false
                self.webViewPlayer.pause()
            }
        } else {
            isPlaying = false
            webViewPlayer.pause()
        }
    }

    private func ensureAutoplayQueueIfNeeded(for track: Track) {
        guard settings.autoplayEnabled, !isFetchingAutoplay, queue.count - queueIndex <= 3 else { return }
        isFetchingAutoplay = true
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer { self.isFetchingAutoplay = false }
            let seedId = self.radioSeedTrackId ?? track.id
            let upNext = await self.ytmClient.fetchUpNext(
                videoId: seedId,
                playlistId: self.radioPlaylistId,
                continuation: self.radioContinuation
            )
            if let cont = upNext.continuation, !cont.isEmpty {
                self.radioContinuation = cont
            }
            if self.radioPlaylistId == nil, let automix = upNext.automixPlaylistId, !automix.isEmpty {
                self.radioPlaylistId = automix
            }
            let existingIds = Set(self.queue.map(\.id))
            let filtered = upNext.tracks.filter { !existingIds.contains($0.id) }
            if !filtered.isEmpty, self.currentTrack?.id == track.id {
                if self.autoplayStartIndex == nil { self.autoplayStartIndex = self.queue.count }
                self.queue.append(contentsOf: filtered)
                if self.isPlaying && !self.isBuffering {
                    self.prefetchUpcoming()
                }
            }
        }
    }

    func skipPrevious() {
        if positionMs > 3000 {
            seekTo(ms: 0)
            return
        }
        guard !queue.isEmpty, queueIndex > 0 else {
            seekTo(ms: 0)
            return
        }
        queueIndex -= 1
        loadAndPlay(track: queue[queueIndex])
    }

    func jumpToQueueIndex(_ idx: Int) {
        guard queue.indices.contains(idx) else { return }
        if idx != queueIndex {
            reportCurrentWatchtimeFinal(state: "paused")
        }
        queueIndex = idx
        loadAndPlay(track: queue[idx])
    }

    func moveQueueItem(from sourceIdx: Int, to destIdx: Int) {
        guard queue.indices.contains(sourceIdx), queue.indices.contains(destIdx), sourceIdx != destIdx else { return }
        let item = queue.remove(at: sourceIdx)
        queue.insert(item, at: destIdx)
        if queueIndex == sourceIdx {
            queueIndex = destIdx
        } else if sourceIdx < queueIndex && destIdx >= queueIndex {
            queueIndex -= 1
        } else if sourceIdx > queueIndex && destIdx <= queueIndex {
            queueIndex += 1
        }
    }

    func addToQueueNext(_ track: Track) {
        let insertIdx = min(queue.count, max(0, queueIndex + 1))
        queue.insert(track, at: insertIdx)
        if let autoIdx = autoplayStartIndex, insertIdx <= autoIdx {
            autoplayStartIndex = autoIdx + 1
        }
    }

    func addToQueueEnd(_ track: Track) {
        if let autoIdx = autoplayStartIndex, autoIdx <= queue.count {
            queue.insert(track, at: autoIdx)
            autoplayStartIndex = autoIdx + 1
        } else {
            queue.append(track)
        }
    }

    func cycleRepeatMode() {
        repeatMode = RepeatMode(rawValue: (repeatMode.rawValue + 1) % 3) ?? .off
        savePlaybackState(force: true)
    }

    func toggleShuffle() {
        shuffleEnabled.toggle()
        if shuffleEnabled, queue.count > 2, queueIndex >= 0 {
            let current = queue[queueIndex]
            var rest = queue.enumerated().filter { $0.offset != queueIndex }.map(\.element)
            rest.shuffle()
            queue = [current] + rest
            queueIndex = 0
        }
        savePlaybackState(force: true)
    }

    func toggleLikeCurrentTrack() {
        guard var track = currentTrack else { return }
        let next: LikeStatus = track.likeStatus == .like ? .indifferent : .like
        track.likeStatus = next
        currentTrack = track
        if queue.indices.contains(queueIndex) { queue[queueIndex] = track }
        Task { _ = await ytmClient.setLikeStatus(videoId: track.id, status: next) }
    }

    func downloadTrack(_ track: Track) {
        let dest = downloadsDir.appendingPathComponent("\(track.id).m4a")
        if FileManager.default.fileExists(atPath: dest.path) {
            refreshDownloadedIds()
            return
        }
        Task {
            guard let resolved = await streamResolver.resolve(videoId: track.id) else { return }
            if await downloadFastRangeM4A(format: resolved.audio, to: dest) {
                refreshDownloadedIds()
            }
        }
    }

    func handoffToDevice(_ device: ConnectDevice) {
        guard let currentTrack else { return }
        let state = ConnectHandoffState(
            currentTrack: currentTrack,
            queue: queue,
            queueIndex: max(0, queueIndex),
            positionMs: positionMs,
            isPlaying: true,
            queueSourceLabel: queueSourceLabel
        )
        connectClient.sendHandoff(to: device.deviceId, state: state)
        if isPlaying { togglePlayPause() }
    }

    // MARK: - Internal Audio Loading

    private func loadAndPlay(track: Track, startAtMs: Int = 0) {
        isRestoredPendingPlayback = false
        prefetchTask?.cancel()
        prefetchTask = nil
        playbackGeneration += 1
        let gen = playbackGeneration

        scheduleGeneration += 1
        playerNode.stop()
        stopStreamingPlayer()
        fftAnalyzer.reset()
        currentTrack = track
        isBuffering = true
        isPlaying = false
        isUsingStreamingPlayer = false
        isUsingWebViewPlayer = false
        webViewPlayer.stop()
        playbackError = nil
        currentStreamingClient = nil
        streamingRetryCount = 0
        currentCpn = YtmClient.randomCpn()
        currentWatchtimeUrl = nil
        lastWatchtimeBucket = 0
        watchtimeFinalSent = false
        positionMs = startAtMs
        durationMs = track.durationSeconds * 1000
        lyrics = nil
        sponsorSegments = []
        lastSkippedSegmentEndMs = -1
        ensureAutoplayQueueIfNeeded(for: track)
        savePlaybackState(force: true)

        Task {
            async let lyricsTask = lyricsSponsorClient.fetchLyrics(track: track)
            async let sponsorTask = settings.skipSponsorSegments
                ? lyricsSponsorClient.fetchSponsorSegments(videoId: track.id)
                : []

            // 1. Offline / cached local audio -> instant playback
            let cachedUrlOpt = existingLocalAudioUrl(videoId: track.id)
            connectClient.sendDebugLog(
                level: "info",
                category: "playback",
                message: "play_start",
                meta: [
                    "videoId": track.id,
                    "title": track.title,
                    "hasLocalCache": "\(cachedUrlOpt != nil)",
                ]
            )
            if let cached = cachedUrlOpt {
                guard gen == playbackGeneration else { return }
                await playLocalAudioFile(cached, startAtMs: startAtMs, generation: gen)
                prefetchUpcoming()
            let loadedLyrics = await lyricsTask
            let loadedSponsors = await sponsorTask
            if gen == playbackGeneration {
                lyrics = loadedLyrics
                sponsorSegments = loadedSponsors
            }
                return
            }

            if settings.offlineOnlyMode {
                if gen == playbackGeneration {
                    isBuffering = false
                    isPlaying = false
                    playbackError = "Offline-Only Mode is enabled. Download this track to play offline."
                }
            let loadedLyrics = await lyricsTask
            let loadedSponsors = await sponsorTask
            if gen == playbackGeneration {
                lyrics = loadedLyrics
                sponsorSegments = loadedSponsors
            }
                return
            }

            let cfg = streamResolver.currentRemoteConfig
            let isForcedWebView = (cfg?.playbackMode == "webview") && !(cfg?.nativeDeviceIds?.contains(connectClient.deviceId) ?? false)
            if isForcedWebView {
                startWebViewPlayback(track: track, startAtMs: startAtMs, generation: gen)
                prefetchUpcoming()
            let loadedLyrics = await lyricsTask
            let loadedSponsors = await sponsorTask
            if gen == playbackGeneration {
                lyrics = loadedLyrics
                sponsorSegments = loadedSponsors
            }
                return
            }

            // 2. Resolve stream URL
            for attempt in 0..<5 {
                guard gen == playbackGeneration else { return }
                guard let resolved = await streamResolver.resolve(videoId: track.id, forceRefresh: attempt > 0) else {
                    break
                }
                connectClient.sendDebugLog(
                    level: "info",
                    category: "stream",
                    message: "stream_resolved",
                    meta: [
                        "videoId": track.id,
                        "sourceClient": resolved.audio.sourceClient,
                        "itag": "\(resolved.audio.itag)",
                        "mimeType": resolved.audio.mimeType,
                        "bitrate": "\(resolved.audio.bitrate)",
                        "urlHost": URL(string: resolved.audio.url)?.host ?? "unknown",
                    ]
                )
                if let wt = resolved.watchtimeTrackingUrl, !wt.isEmpty {
                    currentWatchtimeUrl = wt
                }
                if let pb = resolved.playbackTrackingUrl, settings.syncHistoryToYtm && !settings.incognitoMode {
                    let cpn = currentCpn
                    Task { await ytmClient.pingTrackingUrl(pb, cpn: cpn, extraParams: ["state": "playing", "rt": "0", "cmt": "0"]) }
                }

                // Audio-only IOS stream (2-4 MB): fast parallel range download -> AVAudioEngine
                if resolved.audio.sourceClient == "IOS" {
                    let cachedUrl = cacheDir.appendingPathComponent("\(track.id).m4a")
                    if await downloadFastRangeM4A(format: resolved.audio, to: cachedUrl),
                       gen == playbackGeneration {
                        enforceCacheLimit()
                        await playLocalAudioFile(cachedUrl, startAtMs: startAtMs, generation: gen)
                        prefetchUpcoming()
                    let loadedLyrics = await lyricsTask
                    let loadedSponsors = await sponsorTask
                    if gen == playbackGeneration {
                        lyrics = loadedLyrics
                        sponsorSegments = loadedSponsors
                    }
                        return
                    }
                    connectClient.sendDebugLog(
                        level: "warn",
                        category: "stream",
                        message: "range_download_failed",
                        meta: [
                            "videoId": track.id,
                            "sourceClient": resolved.audio.sourceClient,
                            "attempt": "\(attempt)",
                        ]
                    )
                    streamResolver.markClientFailed(videoId: track.id, client: resolved.audio.sourceClient)
                    continue
                }

                // Progressive WEBVIEW / fallback stream: stream immediately via AVPlayer (<1s start) and cache in background
                if gen == playbackGeneration {
                    startStreamingPlayback(format: resolved.audio, startAtMs: startAtMs, generation: gen)
                    cacheStreamInBackground(videoId: track.id, format: resolved.audio)
                    prefetchUpcoming()
                    lyrics = await lyricsTask
                    sponsorSegments = await sponsorTask
                    return
                }
            }

            if gen == playbackGeneration {
                if streamResolver.currentRemoteConfig?.playbackMode != "native" {
                    startWebViewPlayback(track: track, startAtMs: startAtMs, generation: gen)
                    prefetchUpcoming()
                    let loadedLyrics = await lyricsTask
                    let loadedSponsors = await sponsorTask
                    if gen == playbackGeneration {
                        lyrics = loadedLyrics
                        sponsorSegments = loadedSponsors
                    }
                    return
                }
                isBuffering = false
                isPlaying = false
                playbackError = "Could not load stream for \(track.title)"
                connectClient.sendDebugLog(
                    level: "error",
                    category: "stream",
                    message: "stream_resolve_failed",
                    meta: [
                        "videoId": track.id,
                        "title": track.title,
                    ]
                )
            }
            let loadedLyrics = await lyricsTask
            let loadedSponsors = await sponsorTask
            if gen == playbackGeneration {
                lyrics = loadedLyrics
                sponsorSegments = loadedSponsors
            }
        }
    }

    private func existingLocalAudioUrl(videoId: String) -> URL? {
        for ext in ["m4a", "mp4"] {
            let offlineUrl = downloadsDir.appendingPathComponent("\(videoId).\(ext)")
            if FileManager.default.fileExists(atPath: offlineUrl.path) { return offlineUrl }
        }
        for ext in ["m4a", "mp4"] {
            let cachedUrl = cacheDir.appendingPathComponent("\(videoId).\(ext)")
            if FileManager.default.fileExists(atPath: cachedUrl.path) {
                try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: cachedUrl.path)
                return cachedUrl
            }
        }
        return nil
    }

    private func playLocalAudioFile(_ localUrl: URL, startAtMs: Int, generation gen: Int) async {
        do {
            let file = try AVAudioFile(forReading: localUrl)
            guard gen == playbackGeneration else { return }
            self.audioFile = file
            self.isUsingStreamingPlayer = false
            let sr = file.processingFormat.sampleRate
            self.durationMs = Int(Double(file.length) / sr * 1000.0)
            let startFrame = max(0, min(file.length - 1, AVAudioFramePosition(Double(startAtMs) / 1000.0 * sr)))
            let frameCount = AVAudioFrameCount(max(1, file.length - startFrame))
            self.seekFrameOffset = startFrame

            scheduleGeneration += 1
            let schedGen = scheduleGeneration
            playerNode.stop()
            playerNode.scheduleSegment(file, startingFrame: startFrame, frameCount: frameCount, at: nil, completionCallbackType: .dataPlayedBack) { [weak self] _ in
                Task { @MainActor in
                    self?.handleSegmentCompleted(scheduleGen: schedGen)
                }
            }
            if !engine.isRunning { try? engine.start() }
            engine.mainMixerNode.outputVolume = volume
            playerNode.play()

            isBuffering = false
            isPlaying = true
            playbackError = nil
            startProgressTimer()
            updateNowPlayingInfo()
            publishConnectState()
        } catch {
            let nsErr = error as NSError
            connectClient.sendDebugLog(
                level: "warn",
                category: "playback",
                message: "local_av_audio_file_failed",
                meta: [
                    "videoId": currentTrack?.id ?? "",
                    "errorDomain": nsErr.domain,
                    "errorCode": "\(nsErr.code)",
                    "errorDesc": nsErr.localizedDescription,
                ]
            )
            // Cached MP4 containers may not open in AVAudioFile; play directly from local disk via AVPlayer
            startLocalUrlStreamingPlayback(localUrl: localUrl, startAtMs: startAtMs, generation: gen)
        }
    }

    private func startLocalUrlStreamingPlayback(localUrl: URL, startAtMs: Int, generation gen: Int) {
        stopStreamingPlayer()
        isUsingStreamingPlayer = true
        let item = AVPlayerItem(url: localUrl)
        attachAndPlay(item: item, startAtMs: startAtMs, generation: gen)
    }

    private func startStreamingPlayback(format: AudioStreamFormat, startAtMs: Int, generation gen: Int) {
        currentStreamingClient = format.sourceClient
        currentStreamingStartAtMs = startAtMs
        guard let url = URL(string: format.url) else {
            isBuffering = false
            playbackError = "Invalid stream URL"
            return
        }
        stopStreamingPlayer()
        isUsingStreamingPlayer = true
        let asset = AVURLAsset(
            url: url,
            options: ["AVURLAssetHTTPHeaderFieldsKey": ["User-Agent": format.userAgent]]
        )
        let item = AVPlayerItem(asset: asset)
        attachAndPlay(item: item, startAtMs: startAtMs, generation: gen)
    }

    private func attachAndPlay(item: AVPlayerItem, startAtMs: Int, generation gen: Int) {
        let player = AVPlayer(playerItem: item)
        player.volume = volume
        avPlayer = player

        avPlayerStatusObs = item.observe(\.status, options: [.new]) { [weak self] playerItem, _ in
            Task { @MainActor in
                guard let self, self.playbackGeneration == gen else { return }
                switch playerItem.status {
                case .readyToPlay:
                    let durSec = playerItem.duration.seconds
                    if durSec.isFinite && durSec > 0 {
                        self.durationMs = Int(durSec * 1000.0)
                    }
                    if startAtMs > 0 {
                        await player.seek(to: CMTime(value: Int64(startAtMs), timescale: 1000))
                    }
                    player.play()
                    player.rate = max(0.5, min(2.0, self.settings.playbackSpeed))
                    self.isBuffering = false
                    self.isPlaying = true
                    self.playbackError = nil
                    self.startProgressTimer()
                    self.updateNowPlayingInfo()
                    self.publishConnectState()
                    self.connectClient.sendDebugLog(
                        level: "info",
                        category: "playback",
                        message: "avplayer_ready",
                        meta: [
                            "videoId": self.currentTrack?.id ?? "",
                            "durationMs": "\(self.durationMs)",
                        ]
                    )
                case .failed:
                    let errDesc = playerItem.error?.localizedDescription ?? "Playback failed"
                    var meta: [String: String] = [
                        "videoId": self.currentTrack?.id ?? "",
                    ]
                    if let nsErr = playerItem.error as NSError? {
                        meta["errorDomain"] = nsErr.domain
                        meta["errorCode"] = "\(nsErr.code)"
                        meta["errorDesc"] = nsErr.localizedDescription
                        if let underlying = nsErr.userInfo[NSUnderlyingErrorKey] as? NSError {
                            meta["underlyingDomain"] = underlying.domain
                            meta["underlyingCode"] = "\(underlying.code)"
                            meta["underlyingDesc"] = underlying.localizedDescription
                        }
                    }
                    if let events = playerItem.errorLog()?.events.suffix(3), !events.isEmpty {
                        let summary = events.map { ev in
                            let host = ev.uri.flatMap { URL(string: $0)?.host } ?? ""
                            return "code=\(ev.errorStatusCode) domain=\(ev.errorDomain) comment=\(ev.errorComment ?? "") host=\(host)"
                        }.joined(separator: " | ")
                        meta["errorLog"] = summary
                    }
                    self.connectClient.sendDebugLog(
                        level: "error",
                        category: "playback",
                        message: "avplayer_failed",
                        meta: meta
                    )
                    if let failedClient = self.currentStreamingClient,
                       let track = self.currentTrack,
                       self.streamingRetryCount < 3 {
                        self.streamingRetryCount += 1
                        self.streamResolver.markClientFailed(videoId: track.id, client: failedClient)
                        self.connectClient.sendDebugLog(
                            level: "warn",
                            category: "playback",
                            message: "avplayer_retrying_next_client",
                            meta: [
                                "videoId": track.id,
                                "failedClient": failedClient,
                                "retryCount": "\(self.streamingRetryCount)",
                            ]
                        )
                        Task { @MainActor in
                            guard self.playbackGeneration == gen else { return }
                            await self.streamResolver.fetchRemoteConfig()
                            if let resolved = await self.streamResolver.resolve(videoId: track.id, forceRefresh: true),
                               self.playbackGeneration == gen {
                                self.startStreamingPlayback(format: resolved.audio, startAtMs: self.currentStreamingStartAtMs, generation: gen)
                                self.cacheStreamInBackground(videoId: track.id, format: resolved.audio)
                            } else if self.playbackGeneration == gen {
                                if self.streamResolver.currentRemoteConfig?.playbackMode != "native" {
                                    self.startWebViewPlayback(track: track, startAtMs: self.currentStreamingStartAtMs, generation: gen)
                                    return
                                }
                                self.isBuffering = false
                                self.isPlaying = false
                                self.playbackError = "Could not load stream for \(track.title)"
                            }
                        }
                        return
                    } else if let track = self.currentTrack,
                              self.streamResolver.currentRemoteConfig?.playbackMode != "native" {
                        self.startWebViewPlayback(track: track, startAtMs: self.currentStreamingStartAtMs, generation: gen)
                        return
                    }
                    self.isBuffering = false
                    self.isPlaying = false
                    self.playbackError = errDesc
                default:
                    break
                }
            }
        }

        avPlayerEndObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.playbackGeneration == gen else { return }
                self.skipNext(naturalEnd: true)
            }
        }

        installAudioTap(on: item, generation: gen)
    }

    private func installAudioTap(on item: AVPlayerItem, generation gen: Int) {
        let analyzer = self.fftAnalyzer
        Task {
            guard let tracks = try? await item.asset.loadTracks(withMediaType: .audio),
                  let audioTrack = tracks.first else {
                return
            }
            let ctx = StreamingTapContext(analyzer: analyzer)
            var callbacks = MTAudioProcessingTapCallbacks(
                version: kMTAudioProcessingTapCallbacksVersion_0,
                clientInfo: Unmanaged.passRetained(ctx).toOpaque(),
                init: { _, clientInfo, tapStorageOut in
                    tapStorageOut.pointee = clientInfo
                },
                finalize: { tap in
                    let storage = MTAudioProcessingTapGetStorage(tap)
                    Unmanaged<StreamingTapContext>.fromOpaque(storage).release()
                },
                prepare: { tap, _, processingFormat in
                    let storage = MTAudioProcessingTapGetStorage(tap)
                    let ctx = Unmanaged<StreamingTapContext>.fromOpaque(storage).takeUnretainedValue()
                    ctx.sampleRate = Float(processingFormat.pointee.mSampleRate)
                },
                unprepare: nil,
                process: { tap, numberFrames, _, bufferListInOut, numberFramesOut, flagsOut in
                    var timeRange = CMTimeRange.zero
                    let status = MTAudioProcessingTapGetSourceAudio(
                        tap,
                        numberFrames,
                        bufferListInOut,
                        flagsOut,
                        &timeRange,
                        numberFramesOut
                    )
                    guard status == noErr, numberFramesOut.pointee > 0 else { return }
                    let storage = MTAudioProcessingTapGetStorage(tap)
                    let ctx = Unmanaged<StreamingTapContext>.fromOpaque(storage).takeUnretainedValue()
                    ctx.analyzer.push(
                        audioBufferList: bufferListInOut,
                        frameCount: Int(numberFramesOut.pointee),
                        sampleRate: ctx.sampleRate
                    )
                }
            )

            var tapRef: MTAudioProcessingTap?
            let createStatus = MTAudioProcessingTapCreate(
                kCFAllocatorDefault,
                &callbacks,
                kMTAudioProcessingTapCreationFlag_PostEffects,
                &tapRef
            )
            guard createStatus == noErr, let tap = tapRef else {
                return
            }

            await MainActor.run {
                guard self.playbackGeneration == gen else { return }
                let inputParams = AVMutableAudioMixInputParameters(track: audioTrack)
                inputParams.audioTapProcessor = tap
                let mix = AVMutableAudioMix()
                mix.inputParameters = [inputParams]
                item.audioMix = mix
            }
        }
    }

    private func stopStreamingPlayer() {
        avPlayerStatusObs?.invalidate()
        avPlayerStatusObs = nil
        if let obs = avPlayerEndObserver {
            NotificationCenter.default.removeObserver(obs)
            avPlayerEndObserver = nil
        }
        avPlayer?.pause()
        avPlayer?.replaceCurrentItem(with: nil)
        avPlayer = nil
        webViewPlayer.stop()
        isUsingWebViewPlayer = false
        syncMacAudioTap()
    }

    private func syncMacAudioTap() {
        #if os(macOS)
        if #available(macOS 14.2, *) {
            if isUsingWebViewPlayer && isPlaying {
                let tap = (macAudioTap as? MacSystemAudioTap) ?? MacSystemAudioTap()
                macAudioTap = tap
                tap.start(analyzer: fftAnalyzer)
            } else {
                (macAudioTap as? MacSystemAudioTap)?.stop()
            }
        }
        #endif
    }

    private func startWebViewPlayback(track: Track, startAtMs: Int, generation gen: Int) {
        guard gen == playbackGeneration else { return }
        stopStreamingPlayer()
        playerNode.stop()
        isUsingStreamingPlayer = false
        isUsingWebViewPlayer = true
        isBuffering = true
        playbackError = nil
        connectClient.sendDebugLog(
            level: "info",
            category: "playback",
            message: "webview_player_start",
            meta: [
                "videoId": track.id,
                "title": track.title,
            ]
        )
        let cfg = streamResolver.currentRemoteConfig
        webViewPlayer.load(
            videoId: track.id,
            startAtMs: startAtMs,
            volume: volume,
            rate: max(0.5, min(2.0, settings.playbackSpeed)),
            urlTemplate: cfg?.webViewPlayerUrlTemplate,
            customJs: cfg?.webViewPlayerCustomJs
        )
    }

    func runRemoteTest(videoId: String, title: String, muted: Bool = true) async {
        await streamResolver.fetchRemoteConfig()
        let prevVol = volume
        if muted { setVolume(0) }
        let testTrack = Track(
            id: videoId,
            title: title,
            artists: ["Remote Test"],
            album: nil,
            durationSeconds: 0,
            thumbnailUrl: nil
        )
        playTrack(testTrack, startAtMs: 0)
        for _ in 0..<28 {
            try? await Task.sleep(nanoseconds: 500_000_000)
            if (isPlaying && positionMs > 400) || playbackError != nil {
                break
            }
        }
        let ok = isPlaying && positionMs > 400 && playbackError == nil
        let mode = isUsingWebViewPlayer ? "webview" : (isUsingStreamingPlayer ? "avplayer" : "local")
        connectClient.sendDebugLog(
            level: ok ? "info" : "error",
            category: "remote_test",
            message: "remote_test_result",
            meta: [
                "ok": "\(ok)",
                "videoId": videoId,
                "playerMode": mode,
                "positionMs": "\(positionMs)",
                "durationMs": "\(durationMs)",
                "error": playbackError ?? "",
            ]
        )
        stopStreamingPlayer()
        playerNode.stop()
        isPlaying = false
        isBuffering = false
        if muted { setVolume(prevVol) }
    }

    private func resolveOrDownloadAudioFile(videoId: String) async -> URL? {
        let offlineUrl = downloadsDir.appendingPathComponent("\(videoId).m4a")
        if FileManager.default.fileExists(atPath: offlineUrl.path) {
            return offlineUrl
        }
        let cachedUrl = cacheDir.appendingPathComponent("\(videoId).m4a")
        if FileManager.default.fileExists(atPath: cachedUrl.path) {
            return cachedUrl
        }

        for attempt in 0..<5 {
            guard let resolved = await streamResolver.resolve(videoId: videoId, forceRefresh: attempt > 0) else {
                return nil
            }
            if let pb = resolved.playbackTrackingUrl {
                Task { await ytmClient.pingTrackingUrl(pb) }
            }
            if await downloadFastRangeM4A(format: resolved.audio, to: cachedUrl) {
                return cachedUrl
            }
            streamResolver.markClientFailed(videoId: videoId, client: resolved.audio.sourceClient)
        }
        return nil
    }

    /// Downloads M4A via parallel 512 KB `&range=start-end` chunks (bypasses YouTube single-GET throttling, ~0.5s per song).
    private func downloadFastRangeM4A(format: AudioStreamFormat, to destination: URL) async -> Bool {
        let clen = format.contentLength
        if clen <= 0 {
            guard let url = URL(string: format.url) else { return false }
            var req = URLRequest(url: url)
            req.setValue(format.userAgent, forHTTPHeaderField: "User-Agent")
            guard let (tempUrl, resp) = try? await URLSession.shared.download(for: req),
                  let http = resp as? HTTPURLResponse,
                  (200..<300).contains(http.statusCode) else {
                return false
            }
            try? FileManager.default.removeItem(at: destination)
            return (try? FileManager.default.moveItem(at: tempUrl, to: destination)) != nil
        }

        let chunkSize: Int64 = 524_288
        var ranges: [(Int, Int64, Int64)] = []
        var offset: Int64 = 0
        var idx = 0
        while offset < clen {
            let end = min(clen - 1, offset + chunkSize - 1)
            ranges.append((idx, offset, end))
            offset = end + 1
            idx += 1
        }

        let sep = format.url.contains("?") ? "&" : "?"
        let results = await withTaskGroup(of: (Int, Data)?.self) { group -> [Int: Data]? in
            var map: [Int: Data] = [:]
            var nextIdx = 0
            let maxConcurrent = 4

            for _ in 0..<min(maxConcurrent, ranges.count) {
                let (i, s, e) = ranges[nextIdx]
                nextIdx += 1
                group.addTask {
                    await Self.fetchRangeChunk(urlString: "\(format.url)\(sep)range=\(s)-\(e)", userAgent: format.userAgent, index: i)
                }
            }

            while let res = await group.next() {
                guard let (i, data) = res else {
                    group.cancelAll()
                    return nil
                }
                map[i] = data
                if nextIdx < ranges.count {
                    let (ni, s, e) = ranges[nextIdx]
                    nextIdx += 1
                    group.addTask {
                        await Self.fetchRangeChunk(urlString: "\(format.url)\(sep)range=\(s)-\(e)", userAgent: format.userAgent, index: ni)
                    }
                }
            }
            return map
        }

        guard let chunkMap = results, chunkMap.count == ranges.count else { return false }
        var combined = Data(capacity: Int(clen))
        for i in 0..<ranges.count {
            guard let part = chunkMap[i] else { return false }
            combined.append(part)
        }
        try? FileManager.default.removeItem(at: destination)
        return (try? combined.write(to: destination, options: .atomic)) != nil
    }

    private static func fetchRangeChunk(urlString: String, userAgent: String, index: Int) async -> (Int, Data)? {
        guard let url = URL(string: urlString) else { return nil }
        var req = URLRequest(url: url)
        req.assumesHTTP3Capable = false
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode),
              !data.isEmpty else {
            return nil
        }
        return (index, data)
    }

    private func handleSegmentCompleted(scheduleGen: Int) {
        guard scheduleGen == scheduleGeneration, isPlaying else { return }
        skipNext(naturalEnd: true)
    }

    private func checkWatchtimeProgress() {
        guard !watchtimeFinalSent, positionMs >= 15_000,
              settings.syncHistoryToYtm, !settings.incognitoMode,
              let watchUrl = currentWatchtimeUrl, !currentCpn.isEmpty else { return }
        let elapsedSec = max(1, positionMs / 1000)
        let bucket: Int
        if elapsedSec >= 180 { bucket = (elapsedSec / 60) + 10 }
        else if elapsedSec >= 120 { bucket = 4 }
        else if elapsedSec >= 60 { bucket = 3 }
        else if elapsedSec >= 30 { bucket = 2 }
        else { bucket = 1 }
        guard bucket > lastWatchtimeBucket else { return }
        lastWatchtimeBucket = bucket
        let durSec = max(1, durationMs / 1000)
        let cpn = currentCpn
        Task {
            await ytmClient.pingTrackingUrl(watchUrl, cpn: cpn, extraParams: [
                "st": "0",
                "et": "\(elapsedSec)",
                "cmt": "\(elapsedSec)",
                "rt": "\(elapsedSec)",
                "len": "\(durSec)",
                "state": "playing",
                "el": "detailpage",
                "final": "0",
            ])
        }
    }

    private func reportCurrentWatchtimeFinal(state: String) {
        guard !watchtimeFinalSent,
              settings.syncHistoryToYtm, !settings.incognitoMode,
              let watchUrl = currentWatchtimeUrl, !currentCpn.isEmpty else { return }
        watchtimeFinalSent = true
        let durSec = max(1, durationMs / 1000)
        let elapsedSec = state == "ended" ? durSec : max(1, positionMs / 1000)
        let cpn = currentCpn
        Task {
            await ytmClient.pingTrackingUrl(watchUrl, cpn: cpn, extraParams: [
                "st": "0",
                "et": "\(elapsedSec)",
                "cmt": "\(elapsedSec)",
                "rt": "\(elapsedSec)",
                "len": "\(durSec)",
                "state": state,
                "el": "detailpage",
                "final": "1",
            ])
        }
    }

    private func startProgressTimer() {
        progressTimer?.invalidate()
        progressTimer = Timer.scheduledTimer(withTimeInterval: 0.04, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.tickProgress()
            }
        }
    }

    private func tickProgress() {
        guard isPlaying else { return }
        let ms: Int
        if isUsingWebViewPlayer {
            let elapsedMs = Int(Date().timeIntervalSince(webViewAnchorTime) * 1000.0 * Double(max(0.5, min(2.0, settings.playbackSpeed))))
            ms = max(0, webViewAnchorPosMs + elapsedMs)
        } else if isUsingStreamingPlayer {
            guard let player = avPlayer else { return }
            let sec = player.currentTime().seconds
            guard sec.isFinite else { return }
            ms = Int(sec * 1000.0)
            if let dur = player.currentItem?.duration.seconds, dur.isFinite && dur > 0 {
                durationMs = Int(dur * 1000.0)
            }
        } else {
            guard let file = audioFile,
                  let nodeTime = playerNode.lastRenderTime,
                  let playerTime = playerNode.playerTime(forNodeTime: nodeTime) else {
                return
            }
            let currentFrame = seekFrameOffset + playerTime.sampleTime
            ms = Int(Double(currentFrame) / file.processingFormat.sampleRate * 1000.0)
        }
        positionMs = max(0, min(max(1, durationMs), ms))
        checkWatchtimeProgress()
        savePlaybackState(force: false)

        if settings.skipSponsorSegments {
            for seg in sponsorSegments where ms >= seg.startMs && ms < seg.endMs - 500 && seg.endMs != lastSkippedSegmentEndMs {
                lastSkippedSegmentEndMs = seg.endMs
                seekTo(ms: seg.endMs)
                break
            }
        }
    }

    private func setupRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in if self?.isPlaying == false { self?.togglePlayPause() } }
            return .success
        }
        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in if self?.isPlaying == true { self?.togglePlayPause() } }
            return .success
        }
        center.togglePlayPauseCommand.isEnabled = true
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        center.nextTrackCommand.isEnabled = true
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.skipNext() }
            return .success
        }
        center.previousTrackCommand.isEnabled = true
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.skipPrevious() }
            return .success
        }
        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let pos = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime else { return .commandFailed }
            Task { @MainActor in self?.seekTo(ms: Int(pos * 1000)) }
            return .success
        }
    }

    private func updateNowPlayingInfo() {
        guard let track = currentTrack else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artistDisplay,
            MPMediaItemPropertyPlaybackDuration: Double(durationMs) / 1000.0,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(positionMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if let album = track.album {
            info[MPMediaItemPropertyAlbumTitle] = album
        }
        let nowPlayingCenter = MPNowPlayingInfoCenter.default()
        nowPlayingCenter.nowPlayingInfo = info
        nowPlayingCenter.playbackState = isPlaying ? .playing : .paused
    }

    // MARK: - Android-Matched Caching, LRU Eviction & Sequential Prefetch

    private func fileExtension(for format: AudioStreamFormat) -> String {
        if format.sourceClient == "IOS" { return "m4a" }
        return format.mimeType.contains("mp4") ? "mp4" : "m4a"
    }

    private func cacheStreamInBackground(videoId: String, format: AudioStreamFormat) {
        if existingLocalAudioUrl(videoId: videoId) != nil || activeCacheTasks[videoId] != nil {
            return
        }
        let ext = fileExtension(for: format)
        let dest = cacheDir.appendingPathComponent("\(videoId).\(ext)")
        let part = cacheDir.appendingPathComponent("\(videoId).\(ext).part")
        let task = Task { [weak self] in
            defer {
                Task { @MainActor in
                    self?.activeCacheTasks.removeValue(forKey: videoId)
                }
            }
            guard let self else { return }
            let ok = await self.downloadStreamAtomic(format: format, partUrl: part, finalUrl: dest)
            if ok {
                await MainActor.run {
                    self.enforceCacheLimit()
                }
            }
        }
        activeCacheTasks[videoId] = task
    }

    private func downloadStreamAtomic(format: AudioStreamFormat, partUrl: URL, finalUrl: URL) async -> Bool {
        if format.sourceClient == "IOS" {
            let ok = await downloadFastRangeM4A(format: format, to: partUrl)
            guard ok else {
                try? FileManager.default.removeItem(at: partUrl)
                return false
            }
            try? FileManager.default.removeItem(at: finalUrl)
            return (try? FileManager.default.moveItem(at: partUrl, to: finalUrl)) != nil
        }

        guard let url = URL(string: format.url) else { return false }
        var req = URLRequest(url: url)
        req.setValue(format.userAgent, forHTTPHeaderField: "User-Agent")
        guard let (tempUrl, resp) = try? await URLSession.shared.download(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode) else {
            return false
        }
        try? FileManager.default.removeItem(at: partUrl)
        if (try? FileManager.default.moveItem(at: tempUrl, to: partUrl)) == nil {
            return false
        }
        try? FileManager.default.removeItem(at: finalUrl)
        return (try? FileManager.default.moveItem(at: partUrl, to: finalUrl)) != nil
    }

    /// Matches Android's PlaybackController.prefetchUpcoming():
    /// Prefetches `smartHeadCaching ? max(prefetchCount, 3) : prefetchCount` upcoming tracks sequentially, 100% atomically.
    func prefetchUpcoming() {
        prefetchTask?.cancel()
        let count = settings.smartHeadCaching ? max(settings.prefetchCount, 3) : settings.prefetchCount
        guard count > 0, !settings.offlineOnlyMode, !isBuffering else { return }
        let startIdx = max(0, queueIndex + 1)
        guard startIdx < queue.count else { return }
        let activeId = currentTrack?.id
        let upcoming = Array(queue[startIdx...])
            .filter { $0.id != activeId }
            .prefix(count)
        guard !upcoming.isEmpty else { return }

        let tracksToFetch = Array(upcoming)
        let cfg = streamResolver.currentRemoteConfig
        let isForcedWebView = (cfg?.playbackMode == "webview") && !(cfg?.nativeDeviceIds?.contains(connectClient.deviceId) ?? false)
        if let nextTrack = tracksToFetch.first,
           (isUsingWebViewPlayer || isForcedWebView) {
            webViewPlayer.preload(
                videoId: nextTrack.id,
                urlTemplate: cfg?.webViewPlayerUrlTemplate,
                customJs: cfg?.webViewPlayerCustomJs
            )
        }

        prefetchTask = Task { [weak self] in
            // Let foreground AVPlayer buffering and WebViewStreamResolver finish first
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            for (idx, t) in tracksToFetch.enumerated() {
                if Task.isCancelled { return }
                guard let self else { return }
                if idx < 2 {
                    _ = await self.lyricsSponsorClient.fetchLyrics(track: t)
                }
                if isForcedWebView { continue }
                let shouldSkip = await MainActor.run {
                    self.isBuffering || t.id == self.currentTrack?.id || self.existingLocalAudioUrl(videoId: t.id) != nil
                }
                if shouldSkip { continue }
                guard let resolved = await self.streamResolver.resolve(videoId: t.id, isForeground: false) else { continue }
                if Task.isCancelled { return }
                let ext = self.fileExtension(for: resolved.audio)
                let dest = self.cacheDir.appendingPathComponent("\(t.id).\(ext)")
                let part = self.cacheDir.appendingPathComponent("\(t.id).\(ext).part")
                if await self.downloadStreamAtomic(format: resolved.audio, partUrl: part, finalUrl: dest) {
                    await MainActor.run {
                        self.enforceCacheLimit()
                    }
                }
            }
        }
    }

    func enforceCacheLimit() {
        let maxBytes = Int64(max(64, settings.maxCacheSizeMb)) * 1024 * 1024
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(at: cacheDir, includingPropertiesForKeys: keys) else {
            return
        }
        struct Entry {
            let url: URL
            let size: Int64
            let mtime: Date
        }
        var entries: [Entry] = []
        var totalBytes: Int64 = 0
        for url in urls where !url.lastPathComponent.hasSuffix(".part") {
            let vals = try? url.resourceValues(forKeys: Set(keys))
            let sz = Int64(vals?.fileSize ?? 0)
            let dt = vals?.contentModificationDate ?? Date.distantPast
            totalBytes += sz
            entries.append(Entry(url: url, size: sz, mtime: dt))
        }
        guard totalBytes > maxBytes else { return }
        let activeId = currentTrack?.id
        let sorted = entries.sorted { $0.mtime < $1.mtime }
        for entry in sorted {
            if totalBytes <= maxBytes { break }
            let stem = entry.url.deletingPathExtension().lastPathComponent
            if let activeId, stem == activeId { continue }
            try? FileManager.default.removeItem(at: entry.url)
            totalBytes -= entry.size
        }
    }

    func cacheSizeMb() -> Double {
        let keys: [URLResourceKey] = [.fileSizeKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(at: cacheDir, includingPropertiesForKeys: keys) else {
            return 0
        }
        var totalBytes: Int64 = 0
        for url in urls where !url.lastPathComponent.hasSuffix(".part") {
            let vals = try? url.resourceValues(forKeys: Set(keys))
            totalBytes += Int64(vals?.fileSize ?? 0)
        }
        return Double(totalBytes) / (1024.0 * 1024.0)
    }

    func clearPlaybackCache() {
        prefetchTask?.cancel()
        prefetchTask = nil
        for (_, t) in activeCacheTasks { t.cancel() }
        activeCacheTasks.removeAll()

        let activeId = currentTrack?.id
        if let urls = try? FileManager.default.contentsOfDirectory(at: cacheDir, includingPropertiesForKeys: nil) {
            for url in urls {
                let stem = url.deletingPathExtension().lastPathComponent
                if let activeId, stem == activeId && !url.lastPathComponent.hasSuffix(".part") {
                    continue
                }
                try? FileManager.default.removeItem(at: url)
            }
        }
        streamResolver.clearAll()
    }

    private func wireConnectCallbacks() {
        connectClient.onConnected = { [weak self] in
            self?.publishConnectState()
        }
        connectClient.onReceiveHandoff = { [weak self] state in
            self?.playTrack(
                state.currentTrack,
                inQueue: state.queue.isEmpty ? [state.currentTrack] : state.queue,
                startIndex: state.queueIndex,
                sourceLabel: state.queueSourceLabel,
                startAtMs: state.positionMs
            )
        }
        connectClient.onReceiveRemoteCommand = { [weak self] cmd, posMs in
            switch cmd {
            case "play": if self?.isPlaying == false { self?.togglePlayPause() }
            case "pause": if self?.isPlaying == true { self?.togglePlayPause() }
            case "toggle", "toggle_play": self?.togglePlayPause()
            case "next": self?.skipNext()
            case "prev": self?.skipPrevious()
            case "seek": if let posMs { self?.seekTo(ms: posMs) }
            default: break
            }
        }
    }

    private func publishConnectState() {
        connectClient.publishState(track: currentTrack, isPlaying: isPlaying, positionMs: positionMs)
    }

    private func refreshDownloadedIds() {
        let files = (try? FileManager.default.contentsOfDirectory(atPath: downloadsDir.path)) ?? []
        downloadedIds = Set(files.map { ($0 as NSString).deletingPathExtension })
    }
}

private final class StreamingTapContext: @unchecked Sendable {
    let analyzer: AppleAudioFftAnalyzer
    var sampleRate: Float = 48000

    init(analyzer: AppleAudioFftAnalyzer) {
        self.analyzer = analyzer
    }
}

private extension Array {
    subscript(safe index: Int) -> Element? {
        indices.contains(index) ? self[index] : nil
    }
}
