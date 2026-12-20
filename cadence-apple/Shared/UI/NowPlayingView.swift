import SwiftUI

enum PlayerSubTab: String, CaseIterable, Identifiable {
    case player = "Player"
    case upNext = "Up Next"
    case lyrics = "Lyrics"
    case pulse = "Pulse"
    case related = "Related"
    var id: String { rawValue }
}

struct NowPlayingView: View {
    @ObservedObject var audioEngine: CadenceAudioEngine
    @ObservedObject var connectClient: CadenceConnectClient
    @ObservedObject var authStore: AuthStore
    var embeddedInSidebar: Bool = false
    var onCloseSidebar: (() -> Void)? = nil
    var onOpenStage: (() -> Void)? = nil
    @Environment(\.dismiss) private var dismiss

    @State private var activeTab: PlayerSubTab
    @State private var showConnectSheet = false
    @State private var showStageMode = false
    @State private var isDraggingSlider = false
    @State private var sliderValueMs: Double = 0

    private let primaryAccent = Color(red: 0.55, green: 0.48, blue: 1.0)
    private let secondaryAccent = Color(red: 0.53, green: 0.93, blue: 1.0)

    init(
        audioEngine: CadenceAudioEngine,
        connectClient: CadenceConnectClient,
        authStore: AuthStore,
        initialTab: PlayerSubTab = .player,
        embeddedInSidebar: Bool = false,
        onCloseSidebar: (() -> Void)? = nil,
        onOpenStage: (() -> Void)? = nil
    ) {
        self.audioEngine = audioEngine
        self.connectClient = connectClient
        self.authStore = authStore
        self.embeddedInSidebar = embeddedInSidebar
        self.onCloseSidebar = onCloseSidebar
        self.onOpenStage = onOpenStage
        _activeTab = State(initialValue: initialTab)
    }

    var body: some View {
        ZStack {
            LinearGradient(
                colors: audioEngine.settings.animatedNowPlayingGradient
                    ? [Color(red: 0.14, green: 0.10, blue: 0.25), Color(red: 0.04, green: 0.04, blue: 0.07)]
                    : [Color(red: 0.07, green: 0.07, blue: 0.09), Color(red: 0.04, green: 0.04, blue: 0.07)],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()

            VStack(spacing: 12) {
                // Header
                HStack {
                    Button {
                        if embeddedInSidebar {
                            onCloseSidebar?()
                        } else {
                            dismiss()
                        }
                    } label: {
                        Image(systemName: embeddedInSidebar ? "xmark" : "chevron.down")
                            .font(.title3.bold())
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    Text("NOW PLAYING")
                        .font(.caption.bold())
                        .tracking(1.4)
                        .foregroundStyle(.white.opacity(0.65))

                    Spacer()

                    Button {
                        if let onOpenStage {
                            onOpenStage()
                        } else {
                            showStageMode = true
                        }
                    } label: {
                        Image(systemName: "sparkles.tv")
                            .font(.title3)
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)
                    .help("Stage Mode")

                    Button { showConnectSheet = true } label: {
                        Image(systemName: connectClient.devices.isEmpty ? "hifispeaker" : "hifispeaker.2.fill")
                            .font(.title3)
                            .foregroundStyle(connectClient.devices.isEmpty ? .white : secondaryAccent)
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 18)
                .padding(.top, 12)

                // Sub-tabs (pinned at top so tab content height never shifts the bar)
                HStack(spacing: 6) {
                    ForEach(PlayerSubTab.allCases) { tab in
                        Button {
                            withAnimation(.easeInOut(duration: 0.18)) {
                                activeTab = tab
                            }
                        } label: {
                            Text(tab.rawValue)
                                .font(.caption.weight(activeTab == tab ? .bold : .medium))
                                .foregroundStyle(activeTab == tab ? .white : .white.opacity(0.65))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 7)
                                .background(
                                    RoundedRectangle(cornerRadius: 8)
                                        .fill(activeTab == tab ? Color.white.opacity(0.20) : Color.white.opacity(0.05))
                                )
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)

                if let err = audioEngine.playbackError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(Color.red.opacity(0.35), in: RoundedRectangle(cornerRadius: 8))
                        .padding(.horizontal, 14)
                }

                Group {
                    switch activeTab {
                    case .player:
                        playerTabContent
                    case .upNext:
                        upNextTabContent
                    case .lyrics:
                        lyricsTabContent
                    case .pulse:
                        HaloVisualizerView(
                            audioEngine: audioEngine,
                            primaryColor: primaryAccent,
                            accentColor: secondaryAccent
                        )
                    case .related:
                        relatedTabContent
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .sheet(isPresented: $showConnectSheet) {
            ConnectDevicesSheet(connectClient: connectClient, audioEngine: audioEngine, authStore: authStore)
        }
        #if os(macOS)
        .onReceive(NotificationCenter.default.publisher(for: .cadenceDetachVideoSurface)) { _ in
            audioEngine.detachVideoContainer()
        }
        #endif
        #if os(iOS)
        .fullScreenCover(isPresented: $showStageMode) {
            KineticStageView(audioEngine: audioEngine, onClose: { showStageMode = false })
        }
        #else
        .sheet(isPresented: $showStageMode) {
            KineticStageView(audioEngine: audioEngine, onClose: { showStageMode = false })
                .frame(minWidth: 860, minHeight: 540)
        }
        #endif
        #if os(macOS)
        .frame(minWidth: embeddedInSidebar ? 300 : 500, minHeight: embeddedInSidebar ? 400 : 660)
        #endif
    }

    private var playerTabContent: some View {
        VStack(spacing: 18) {
            Spacer(minLength: 4)
            if let track = audioEngine.currentTrack {
                #if os(macOS)
                if audioEngine.isUsingWebViewPlayer {
                    HStack(spacing: 0) {
                        Button {
                            withAnimation(.easeInOut(duration: 0.16)) {
                                audioEngine.isVideoMode = false
                            }
                        } label: {
                            Text("Song")
                                .font(.caption.weight(!audioEngine.isVideoMode ? .bold : .medium))
                                .foregroundStyle(!audioEngine.isVideoMode ? .black : .white.opacity(0.75))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 5)
                                .background(
                                    Capsule().fill(!audioEngine.isVideoMode ? Color.white : Color.clear)
                                )
                        }
                        .buttonStyle(.plain)

                        Button {
                            withAnimation(.easeInOut(duration: 0.16)) {
                                audioEngine.isVideoMode = true
                            }
                        } label: {
                            Text("Video")
                                .font(.caption.weight(audioEngine.isVideoMode ? .bold : .medium))
                                .foregroundStyle(audioEngine.isVideoMode ? .black : .white.opacity(0.75))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 5)
                                .background(
                                    Capsule().fill(audioEngine.isVideoMode ? Color.white : Color.clear)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(3)
                    .background(Color.white.opacity(0.12), in: Capsule())
                }

                if audioEngine.isVideoMode && audioEngine.isUsingWebViewPlayer {
                    CadenceMacVideoSurface(audioEngine: audioEngine)
                        .aspectRatio(16.0 / 9.0, contentMode: .fit)
                        .frame(maxWidth: embeddedInSidebar ? 300 : 480)
                        .background(Color.black)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                        .shadow(color: primaryAccent.opacity(0.3), radius: 20, y: 8)
                } else {
                    CadenceArtworkView(urlString: track.highResThumbnailUrl ?? track.thumbnailUrl, cornerRadius: 20)
                        .frame(maxWidth: embeddedInSidebar ? 240 : 310, maxHeight: embeddedInSidebar ? 240 : 310)
                        .aspectRatio(1, contentMode: .fit)
                        .shadow(color: primaryAccent.opacity(0.35), radius: 24, y: 10)
                }
                #else
                CadenceArtworkView(urlString: track.highResThumbnailUrl ?? track.thumbnailUrl, cornerRadius: 20)
                    .frame(maxWidth: embeddedInSidebar ? 240 : 310, maxHeight: embeddedInSidebar ? 240 : 310)
                    .aspectRatio(1, contentMode: .fit)
                    .shadow(color: primaryAccent.opacity(0.35), radius: 24, y: 10)
                #endif

                VStack(spacing: 6) {
                    Text(track.title)
                        .font(embeddedInSidebar ? .headline.bold() : .title2.bold())
                        .foregroundStyle(.white)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                    Text(track.artistDisplay)
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.72))
                        .lineLimit(1)
                }
                .padding(.horizontal, 20)

                // Scrubber
                VStack(spacing: 4) {
                    let dur = max(1.0, Double(audioEngine.durationMs))
                    Slider(
                        value: Binding(
                            get: { isDraggingSlider ? sliderValueMs : Double(audioEngine.positionMs) },
                            set: { val in
                                isDraggingSlider = true
                                sliderValueMs = val
                            }
                        ),
                        in: 0...dur,
                        onEditingChanged: { editing in
                            if !editing {
                                isDraggingSlider = false
                                audioEngine.seekTo(ms: Int(sliderValueMs))
                            }
                        }
                    )
                    .tint(.white)

                    HStack {
                        Text(formatMs(isDraggingSlider ? Int(sliderValueMs) : audioEngine.positionMs))
                        Spacer()
                        Text(formatMs(audioEngine.durationMs))
                    }
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.white.opacity(0.65))
                }
                .padding(.horizontal, 20)

                // Transport Controls
                HStack(spacing: embeddedInSidebar ? 18 : 28) {
                    Button { audioEngine.toggleShuffle() } label: {
                        Image(systemName: "shuffle")
                            .font(.title3)
                            .foregroundStyle(audioEngine.shuffleEnabled ? primaryAccent : .white.opacity(0.7))
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.skipPrevious() } label: {
                        Image(systemName: "backward.fill")
                            .font(embeddedInSidebar ? .title2 : .title)
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.togglePlayPause() } label: {
                        ZStack {
                            Circle()
                                .fill(.white)
                                .frame(width: embeddedInSidebar ? 54 : 68, height: embeddedInSidebar ? 54 : 68)
                            if audioEngine.isBuffering {
                                ProgressView().tint(.black)
                            } else {
                                Image(systemName: audioEngine.isPlaying ? "pause.fill" : "play.fill")
                                    .font((embeddedInSidebar ? Font.title2 : Font.title).bold())
                                    .foregroundStyle(.black)
                            }
                        }
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.skipNext() } label: {
                        Image(systemName: "forward.fill")
                            .font(embeddedInSidebar ? .title2 : .title)
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.cycleRepeatMode() } label: {
                        Image(systemName: audioEngine.repeatMode == .one ? "repeat.1" : "repeat")
                            .font(.title3)
                            .foregroundStyle(audioEngine.repeatMode == .off ? .white.opacity(0.7) : primaryAccent)
                    }
                    .buttonStyle(.plain)
                }

                // Bottom action row
                HStack(spacing: 28) {
                    Button { audioEngine.toggleLikeCurrentTrack() } label: {
                        Image(systemName: track.likeStatus == .like ? "heart.fill" : "heart")
                            .font(.title3)
                            .foregroundStyle(track.likeStatus == .like ? Color.pink : .white.opacity(0.8))
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.downloadTrack(track) } label: {
                        let isDl = audioEngine.downloadedIds.contains(track.id)
                        Image(systemName: isDl ? "checkmark.circle.fill" : "arrow.down.circle")
                            .font(.title3)
                            .foregroundStyle(isDl ? .green : .white.opacity(0.8))
                    }
                    .buttonStyle(.plain)

                    Button { showConnectSheet = true } label: {
                        Label("Devices", systemImage: "hifispeaker.2")
                            .font(.caption.bold())
                            .foregroundStyle(.white.opacity(0.85))
                    }
                    .buttonStyle(.bordered)
                }
                .padding(.top, 4)
            } else {
                ContentUnavailableView("Nothing Playing", systemImage: "music.note")
                    .foregroundStyle(.white.opacity(0.65))
            }
            Spacer(minLength: 12)
        }
    }

    private var upNextTabContent: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("PLAYING FROM")
                        .font(.caption2.bold())
                        .foregroundStyle(.white.opacity(0.55))
                    Text(audioEngine.queueSourceLabel)
                        .font(.subheadline.bold())
                        .foregroundStyle(.white)
                }
                Spacer()
                Toggle("Autoplay", isOn: Binding(
                    get: { audioEngine.settings.autoplayEnabled },
                    set: {
                        audioEngine.settings.autoplayEnabled = $0
                        audioEngine.saveSettings()
                    }
                ))
                .labelsHidden()
                Text("Autoplay")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.75))
            }
            .padding(.horizontal, 16)

            List {
                ForEach(Array(audioEngine.queue.enumerated()), id: \.offset) { idx, track in
                    HStack(spacing: 12) {
                        Text("\(idx + 1)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(idx == audioEngine.queueIndex ? primaryAccent : .secondary)
                            .frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(track.title)
                                .font(.subheadline.weight(idx == audioEngine.queueIndex ? .bold : .regular))
                                .foregroundStyle(idx == audioEngine.queueIndex ? primaryAccent : .white)
                                .lineLimit(1)
                            Text(track.artistDisplay)
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.65))
                                .lineLimit(1)
                        }
                        Spacer()
                        if idx > 0 {
                            Button { audioEngine.moveQueueItem(from: idx, to: idx - 1) } label: {
                                Image(systemName: "arrow.up").font(.caption)
                            }.buttonStyle(.plain)
                        }
                        if idx + 1 < audioEngine.queue.count {
                            Button { audioEngine.moveQueueItem(from: idx, to: idx + 1) } label: {
                                Image(systemName: "arrow.down").font(.caption)
                            }.buttonStyle(.plain)
                        }
                    }
                    .listRowBackground(Color.clear)
                    .contentShape(Rectangle())
                    .onTapGesture { audioEngine.jumpToQueueIndex(idx) }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
        }
    }

    private func richKaraokeLine(words: [LyricWord], activeWordIdx: Int, scale: CGFloat) -> Text {
        var result = Text("")
        for (wIdx, word) in words.enumerated() {
            let sep = wIdx == 0 ? "" : " "
            let color: Color = wIdx < activeWordIdx
                ? .white
                : (wIdx == activeWordIdx ? primaryAccent : .white.opacity(0.42))
            result = result + Text(sep + word.text).foregroundStyle(color)
        }
        return result.font(.system(size: 20 * scale, weight: .bold))
    }

    private var lyricsTabContent: some View {
        Group {
            if let lyrics = audioEngine.lyrics, !lyrics.lines.isEmpty {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 14) {
                            let firstStart = lyrics.lines.first?.startMs ?? 0
                            let activeIdx = (lyrics.isSynced && audioEngine.positionMs >= firstStart)
                                ? (lyrics.lines.lastIndex(where: { $0.startMs <= audioEngine.positionMs }) ?? -1)
                                : -1
                            ForEach(Array(lyrics.lines.enumerated()), id: \.offset) { idx, line in
                                let scale = CGFloat(max(0.8, min(1.5, audioEngine.settings.lyricsFontScale)))
                                Group {
                                    if idx == activeIdx && !line.words.isEmpty {
                                        let activeWordIdx = line.words.lastIndex(where: { $0.startMs <= audioEngine.positionMs }) ?? 0
                                        richKaraokeLine(words: line.words, activeWordIdx: activeWordIdx, scale: scale)
                                    } else {
                                        Text(line.text.isEmpty ? "♪" : line.text)
                                            .font(.system(size: (idx == activeIdx ? 20 : 16) * scale, weight: idx == activeIdx ? .bold : .regular))
                                            .foregroundStyle(idx == activeIdx ? .white : .white.opacity(0.45))
                                    }
                                }
                                    .id(idx)
                                    .onTapGesture {
                                        if lyrics.isSynced { audioEngine.seekTo(ms: line.startMs) }
                                    }
                            }
                        }
                        .padding(24)
                    }
                    .onChange(of: audioEngine.positionMs) { _, _ in
                        if lyrics.isSynced,
                           let activeIdx = lyrics.lines.lastIndex(where: { $0.startMs <= audioEngine.positionMs }) {
                            withAnimation(.easeInOut(duration: 0.25)) {
                                proxy.scrollTo(activeIdx, anchor: .center)
                            }
                        }
                    }
                }
            } else {
                ContentUnavailableView("No Lyrics Found", systemImage: "text.quote")
                    .foregroundStyle(.white.opacity(0.7))
            }
        }
    }

    private var relatedTabContent: some View {
        List(audioEngine.relatedTracks) { track in
            HStack(spacing: 12) {
                CadenceArtworkView(urlString: track.thumbnailUrl, cornerRadius: 8)
                    .frame(width: 44, height: 44)
                VStack(alignment: .leading) {
                    Text(track.title).foregroundStyle(.white).lineLimit(1)
                    Text(track.artistDisplay).font(.caption).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                }
            }
            .listRowBackground(Color.clear)
            .contentShape(Rectangle())
            .onTapGesture { audioEngine.playTrack(track) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
    }

    private func formatMs(_ ms: Int) -> String {
        let totalSec = max(0, ms / 1000)
        return String(format: "%d:%02d", totalSec / 60, totalSec % 60)
    }
}

#if os(macOS)
private struct CadenceMacVideoSurface: NSViewRepresentable {
    @ObservedObject var audioEngine: CadenceAudioEngine

    func makeNSView(context: Context) -> NSView {
        let container = NSView(frame: .zero)
        container.wantsLayer = true
        container.layer?.backgroundColor = NSColor.black.cgColor
        Task { @MainActor in
            audioEngine.attachVideoContainer(container)
        }
        return container
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        Task { @MainActor in
            audioEngine.attachVideoContainer(nsView)
        }
    }

    static func dismantleNSView(_ nsView: NSView, coordinator: ()) {
        NotificationCenter.default.post(name: .cadenceDetachVideoSurface, object: nil)
    }
}

extension Notification.Name {
    static let cadenceDetachVideoSurface = Notification.Name("cadenceDetachVideoSurface")
}
#endif
