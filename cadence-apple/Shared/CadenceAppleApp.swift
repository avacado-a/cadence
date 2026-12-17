import SwiftUI
#if os(macOS)
import AppKit

final class CadenceMacAppDelegate: NSObject, NSApplicationDelegate {
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }

    func applicationWillTerminate(_ notification: Notification) {
        DesktopWallpaperManager.shared.stop()
        AmbientEdgeLightingManager.shared.stop()
    }
}
#endif

@main
struct CadenceAppleApp: App {
    #if os(macOS)
    @NSApplicationDelegateAdaptor(CadenceMacAppDelegate.self) private var appDelegate
    #endif
    @StateObject private var container = CadenceContainer()

    var body: some Scene {
        WindowGroup {
            MainRootView(container: container)
                .preferredColorScheme(.dark)
        }
        #if os(macOS)
        .defaultSize(width: 1220, height: 780)
        #endif
    }
}

private enum MainTab: String, CaseIterable, Identifiable {
    case home = "Home"
    case search = "Search"
    case explore = "Explore"
    case library = "Library"
    case settings = "Settings"

    var id: String { rawValue }
    var icon: String {
        switch self {
        case .home: return "house.fill"
        case .search: return "magnifyingglass"
        case .explore: return "safari.fill"
        case .library: return "music.note.list"
        case .settings: return "gearshape.fill"
        }
    }
}

struct MainRootView: View {
    @ObservedObject var container: CadenceContainer
    @ObservedObject var audioEngine: CadenceAudioEngine
    @ObservedObject var authStore: AuthStore
    @ObservedObject var connectClient: CadenceConnectClient

    @State private var selectedTab: MainTab = .home
    @State private var navPath = NavigationPath()
    @State private var showNowPlaying = false
    @State private var showConnectSheet = false
    @State private var showStageMode = false
    @State private var showIntro: Bool
    @State private var rightPanelTab: PlayerSubTab? = nil
    @State private var sidebarLibrary: [BrowseItem] = []
    @State private var liveSearchSections: [BrowseSection] = []
    @State private var isLiveSearching = false
    @State private var showSearchDropdown = false
    @FocusState private var isSearchFocused: Bool

    init(container: CadenceContainer) {
        self.container = container
        self.audioEngine = container.audioEngine
        self.authStore = container.authStore
        self.connectClient = container.connectClient
        _showIntro = State(initialValue: !container.hasPlayedColdStartIntro)
    }

    var body: some View {
        ZStack {
            #if os(macOS)
            macSpotifyLayout
            #else
            iosSpotifyLayout
            #endif

            #if os(macOS)
            if showNowPlaying {
                Color.black.opacity(0.58)
                    .ignoresSafeArea()
                    .contentShape(Rectangle())
                    .onTapGesture {
                        withAnimation(.spring(response: 0.30, dampingFraction: 0.86)) {
                            showNowPlaying = false
                        }
                    }
                    .transition(.opacity)
                    .zIndex(80)

                NowPlayingView(
                    audioEngine: audioEngine,
                    connectClient: connectClient,
                    authStore: authStore,
                    embeddedInSidebar: true,
                    onCloseSidebar: {
                        withAnimation(.spring(response: 0.30, dampingFraction: 0.86)) {
                            showNowPlaying = false
                        }
                    },
                    onOpenStage: {
                        withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) {
                            showNowPlaying = false
                            showStageMode = true
                        }
                    }
                )
                .frame(width: 500, height: 660)
                .clipShape(RoundedRectangle(cornerRadius: 18))
                .overlay(
                    RoundedRectangle(cornerRadius: 18).stroke(Color.white.opacity(0.12), lineWidth: 1)
                )
                .shadow(color: .black.opacity(0.65), radius: 30, y: 12)
                .transition(.opacity.combined(with: .scale(scale: 0.94)))
                .onExitCommand {
                    withAnimation(.spring(response: 0.30, dampingFraction: 0.86)) {
                        showNowPlaying = false
                    }
                }
                .zIndex(81)
            }

            if showStageMode {
                KineticStageView(audioEngine: audioEngine, onClose: {
                    withAnimation(.spring(response: 0.30, dampingFraction: 0.86)) {
                        showStageMode = false
                    }
                })
                .transition(.opacity.combined(with: .scale(scale: 0.97)))
                .zIndex(90)
            }
            #endif

            if showIntro {
                CadenceIntroOverlay {
                    showIntro = false
                }
                .zIndex(100)
            }
        }
        .onAppear {
            if showIntro {
                container.hasPlayedColdStartIntro = true
            }
            #if os(macOS)
            DesktopWallpaperManager.shared.sync(
                enabled: audioEngine.settings.desktopWallpaperEnabled,
                audioEngine: audioEngine
            )
            AmbientEdgeLightingManager.shared.sync(
                enabled: audioEngine.settings.ambientEdgeLightingEnabled,
                audioEngine: audioEngine
            )
            #endif
        }
        #if os(iOS)
        .sheet(isPresented: $showNowPlaying) {
            NowPlayingView(audioEngine: audioEngine, connectClient: connectClient, authStore: authStore)
        }
        #endif
        .sheet(isPresented: $showConnectSheet) {
            ConnectDevicesSheet(
                connectClient: connectClient,
                audioEngine: audioEngine,
                authStore: authStore,
                onReconnect: { container.refreshAccountAndReconnect() }
            )
        }
        #if os(iOS)
        .fullScreenCover(isPresented: $showStageMode) {
            KineticStageView(audioEngine: audioEngine, onClose: { showStageMode = false })
        }
        #endif
    }

    // MARK: - macOS Spotify-style 3-region Desktop Layout

    #if os(macOS)
    private var macSpotifyLayout: some View {
        VStack(spacing: 0) {
            // Spotify-style Top Bar (Home + Centered Search Pill + Settings)
            HStack(spacing: 12) {
                Spacer()
                Button {
                    showSearchDropdown = false
                    selectedTab = .home
                    navPath = NavigationPath()
                } label: {
                    Image(systemName: "house.fill")
                        .font(.subheadline)
                        .foregroundStyle(selectedTab == .home ? .white : .white.opacity(0.75))
                        .frame(width: 34, height: 34)
                        .background(Color(red: 0.12, green: 0.12, blue: 0.15), in: Circle())
                }
                .buttonStyle(.plain)

                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(.white.opacity(0.65))
                    TextField("What do you want to play?", text: $container.searchQuery)
                        .textFieldStyle(.plain)
                        .foregroundStyle(.white)
                        .focused($isSearchFocused)
                        .onSubmit {
                            let trimmed = container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !trimmed.isEmpty else { return }
                            showSearchDropdown = false
                            selectedTab = .search
                            navPath = NavigationPath()
                            container.searchTrigger += 1
                        }
                    if isLiveSearching {
                        ProgressView().controlSize(.small)
                    } else if !container.searchQuery.isEmpty {
                        Button {
                            container.searchQuery = ""
                            liveSearchSections = []
                            showSearchDropdown = false
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.white.opacity(0.5))
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(width: 460)
                .background(Color(red: 0.12, green: 0.12, blue: 0.15), in: Capsule())
                .overlay(
                    Capsule().stroke(isSearchFocused ? Color.white.opacity(0.35) : Color.white.opacity(0.08), lineWidth: 1)
                )
                Spacer()
                Button {
                    showSearchDropdown = false
                    selectedTab = .settings
                    navPath = NavigationPath()
                } label: {
                    Image(systemName: "gearshape.fill")
                        .font(.subheadline)
                        .foregroundStyle(selectedTab == .settings ? .white : .white.opacity(0.72))
                        .frame(width: 34, height: 34)
                        .background(Color(red: 0.12, green: 0.12, blue: 0.15), in: Circle())
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.top, 8)

            ZStack(alignment: .top) {
                HStack(spacing: 8) {
                // Left Sidebar
                VStack(alignment: .leading, spacing: 8) {
                    VStack(spacing: 4) {
                        ForEach([MainTab.home, .search, .explore], id: \.self) { tab in
                            Button {
                                selectedTab = tab
                                navPath = NavigationPath()
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: tab.icon)
                                        .frame(width: 20)
                                    Text(tab.rawValue)
                                        .font(.subheadline.weight(selectedTab == tab ? .bold : .medium))
                                    Spacer()
                                }
                                .foregroundStyle(selectedTab == tab ? .white : .white.opacity(0.65))
                                .padding(.horizontal, 12)
                                .padding(.vertical, 9)
                                .background(
                                    RoundedRectangle(cornerRadius: 8)
                                        .fill(selectedTab == tab ? Color.white.opacity(0.10) : Color.clear)
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(10)
                    .background(Color(red: 0.071, green: 0.071, blue: 0.086), in: RoundedRectangle(cornerRadius: 12))

                    // Your Library card
                    VStack(alignment: .leading, spacing: 10) {
                        Button {
                            selectedTab = .library
                            navPath = NavigationPath()
                        } label: {
                            HStack {
                                Image(systemName: "music.note.list")
                                Text("Your Library")
                                    .font(.subheadline.bold())
                                Spacer()
                            }
                            .foregroundStyle(selectedTab == .library ? .white : .white.opacity(0.78))
                        }
                        .buttonStyle(.plain)
                        .padding(.horizontal, 12)
                        .padding(.top, 12)

                        if !authStore.session.isSignedIn {
                            Text("Sign in via Settings to load your playlists.")
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.55))
                                .padding(.horizontal, 12)
                            Spacer()
                        } else {
                            ScrollView {
                                LazyVStack(alignment: .leading, spacing: 6) {
                                    ForEach(sidebarLibrary) { item in
                                        Button {
                                            openSidebarLibraryItem(item)
                                        } label: {
                                            HStack(spacing: 10) {
                                                CadenceArtworkView(urlString: item.thumbnailUrl, cornerRadius: 6)
                                                    .frame(width: 36, height: 36)
                                                VStack(alignment: .leading, spacing: 1) {
                                                    Text(item.title)
                                                        .font(.caption.weight(.semibold))
                                                        .foregroundStyle(.white)
                                                        .lineLimit(1)
                                                    Text(item.subtitle)
                                                        .font(.caption2)
                                                        .foregroundStyle(.white.opacity(0.55))
                                                        .lineLimit(1)
                                                }
                                                Spacer()
                                            }
                                            .padding(.horizontal, 8)
                                            .padding(.vertical, 4)
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                                .padding(.horizontal, 4)
                            }
                        }

                        Divider().opacity(0.15)

                        Button {
                            selectedTab = .settings
                            navPath = NavigationPath()
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: "gearshape.fill")
                                Text(authStore.session.accountName.isEmpty ? "Settings" : authStore.session.accountName)
                                    .font(.caption.weight(.semibold))
                                    .lineLimit(1)
                                Spacer()
                            }
                            .foregroundStyle(selectedTab == .settings ? .white : .white.opacity(0.72))
                            .padding(.horizontal, 12)
                            .padding(.bottom, 10)
                        }
                        .buttonStyle(.plain)
                    }
                    .background(Color(red: 0.071, green: 0.071, blue: 0.086), in: RoundedRectangle(cornerRadius: 12))
                }
                .frame(width: 232)

                // Center Content Card
                NavigationStack(path: $navPath) {
                    tabContent(selectedTab)
                        .navigationDestination(for: AppDestination.self) { dest in
                            destinationView(dest)
                        }
                }
                .background(Color(red: 0.071, green: 0.071, blue: 0.086))
                .clipShape(RoundedRectangle(cornerRadius: 12))

                // Toggleable Right Side Panel (Now Playing / Queue / Lyrics / Pulse)
                if let panelTab = rightPanelTab {
                    NowPlayingView(
                        audioEngine: audioEngine,
                        connectClient: connectClient,
                        authStore: authStore,
                        initialTab: panelTab,
                        embeddedInSidebar: true,
                        onCloseSidebar: {
                            withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) {
                                rightPanelTab = nil
                            }
                        },
                        onOpenStage: {
                            withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) {
                                showStageMode = true
                            }
                        }
                    )
                    .id(panelTab)
                    .frame(width: 328)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
            .padding(8)
            .animation(.spring(response: 0.34, dampingFraction: 0.86), value: rightPanelTab)

            if showSearchDropdown && !container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Color.black.opacity(0.001)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        withAnimation(.spring(response: 0.22, dampingFraction: 0.88)) {
                            showSearchDropdown = false
                        }
                    }

                macLiveSearchDropdown
                    .padding(.top, 6)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .animation(.spring(response: 0.24, dampingFraction: 0.88), value: showSearchDropdown)
        .task(id: container.searchQuery) {
            let trimmed = container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                liveSearchSections = []
                showSearchDropdown = false
                isLiveSearching = false
                return
            }
            showSearchDropdown = true
            try? await Task.sleep(nanoseconds: 280_000_000)
            guard !Task.isCancelled else { return }
            isLiveSearching = true
            let res = await container.ytmClient.search(query: trimmed, filter: .all)
            guard !Task.isCancelled else { return }
            liveSearchSections = res.sections
            isLiveSearching = false
        }

            // Fixed Bottom Playback Bar (never overlaps content)
            MacBottomPlayerBar(
                audioEngine: audioEngine,
                connectClient: connectClient,
                rightPanelTab: $rightPanelTab,
                onDevices: { showConnectSheet = true },
                onExpand: {
                    withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) {
                        showNowPlaying = true
                    }
                },
                onOpenStage: {
                    withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) {
                        showStageMode = true
                    }
                }
            )
        }
        .background(Color.black)
        .task(id: "\(authStore.session.isSignedIn)-\(authStore.cookieRevision)") {
            if authStore.session.isSignedIn {
                sidebarLibrary = await container.ytmClient.fetchLibrary()
            } else {
                sidebarLibrary = []
            }
        }
    }

    private var macLiveSearchDropdown: some View {
        let flatItems = Array(liveSearchSections.flatMap { $0.items }.prefix(8))
        return VStack(alignment: .leading, spacing: 0) {
            if isLiveSearching && flatItems.isEmpty {
                HStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text("Searching...")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.7))
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
            } else if flatItems.isEmpty {
                Text("No quick matches — press Enter for full search")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.6))
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        ForEach(flatItems) { item in
                            Button {
                                showSearchDropdown = false
                                openSidebarLibraryItem(item)
                            } label: {
                                HStack(spacing: 10) {
                                    CadenceArtworkView(urlString: item.thumbnailUrl, cornerRadius: 6)
                                        .frame(width: 38, height: 38)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(item.title)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.white)
                                            .lineLimit(1)
                                        Text(item.subtitle)
                                            .font(.caption)
                                            .foregroundStyle(.white.opacity(0.6))
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                }
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 6)
                }
                .frame(maxHeight: 360)
            }

            Divider().opacity(0.18)

            Button {
                let trimmed = container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty else { return }
                showSearchDropdown = false
                selectedTab = .search
                navPath = NavigationPath()
                container.searchTrigger += 1
            } label: {
                HStack {
                    Image(systemName: "magnifyingglass")
                    Text("See all results for \"\(container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines))\"")
                    Spacer()
                    Text("↵")
                        .foregroundStyle(.white.opacity(0.5))
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(.white.opacity(0.9))
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .frame(width: 460)
        .background(Color(red: 0.11, green: 0.11, blue: 0.14), in: RoundedRectangle(cornerRadius: 14))
        .overlay(
            RoundedRectangle(cornerRadius: 14).stroke(Color.white.opacity(0.12), lineWidth: 1)
        )
        .shadow(color: .black.opacity(0.55), radius: 20, y: 10)
    }

    private func openSidebarLibraryItem(_ item: BrowseItem) {
        switch item {
        case .song(let t), .video(let t):
            audioEngine.playTrack(t)
        case .playlist(let id, _, _, _):
            navPath.append(AppDestination.playlist(id))
        case .album(let id, _, _, _):
            navPath.append(AppDestination.album(id))
        case .artist(let id, _, _, _):
            navPath.append(AppDestination.artist(id))
        }
    }
    #endif

    // MARK: - iOS Spotify-style TabView + Docked Mini-Player

    #if os(iOS)
    private var iosSpotifyLayout: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: $selectedTab) {
                ForEach([MainTab.home, .search, .library, .explore], id: \.self) { tab in
                    NavigationStack {
                        tabContent(tab)
                            .navigationDestination(for: AppDestination.self) { dest in
                                destinationView(dest)
                            }
                    }
                    .tabItem {
                        Label(tab.rawValue, systemImage: tab.icon)
                    }
                    .tag(tab)
                }
            }
            .tint(Color(red: 0.55, green: 0.48, blue: 1.0))

            if let track = audioEngine.currentTrack {
                DockedMiniPlayerBar(
                    track: track,
                    audioEngine: audioEngine,
                    hasDevices: !connectClient.devices.isEmpty,
                    onTap: { showNowPlaying = true },
                    onDevices: { showConnectSheet = true }
                )
                .padding(.horizontal, 10)
                .padding(.bottom, 54)
            }
        }
    }
    #endif

    @ViewBuilder
    private func tabContent(_ tab: MainTab) -> some View {
        switch tab {
        case .home: HomeView(container: container)
        case .explore: ExploreView(container: container)
        case .search: SearchView(container: container)
        case .library: LibraryView(container: container, authStore: authStore)
        case .settings: SettingsView(container: container, authStore: authStore, audioEngine: audioEngine)
        }
    }

    @ViewBuilder
    private func destinationView(_ dest: AppDestination) -> some View {
        switch dest {
        case .playlist(let id): PlaylistDetailView(playlistId: id, container: container)
        case .album(let id): AlbumDetailView(albumId: id, container: container)
        case .artist(let id): ArtistDetailView(artistId: id, container: container)
        case .settings: SettingsView(container: container, authStore: authStore, audioEngine: audioEngine)
        }
    }
}

#if os(macOS)
private struct MacBottomPlayerBar: View {
    @ObservedObject var audioEngine: CadenceAudioEngine
    @ObservedObject var connectClient: CadenceConnectClient
    @Binding var rightPanelTab: PlayerSubTab?
    let onDevices: () -> Void
    let onExpand: () -> Void
    let onOpenStage: () -> Void

    @State private var isDragging = false
    @State private var dragMs: Double = 0
    private let accent = Color(red: 0.55, green: 0.48, blue: 1.0)

    var body: some View {
        HStack(spacing: 16) {
            // Left: Current track
            HStack(spacing: 12) {
                if let track = audioEngine.currentTrack {
                    HStack(spacing: 12) {
                        CadenceArtworkView(urlString: track.thumbnailUrl, cornerRadius: 8)
                            .frame(width: 54, height: 54)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(track.title)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            Text(audioEngine.playbackError ?? track.artistDisplay)
                                .font(.caption)
                                .foregroundStyle(audioEngine.playbackError != nil ? Color.red : .white.opacity(0.65))
                                .lineLimit(1)
                        }
                    }
                    .contentShape(Rectangle())
                    .onTapGesture(perform: onExpand)
                    Button { audioEngine.toggleLikeCurrentTrack() } label: {
                        Image(systemName: track.likeStatus == .like ? "heart.fill" : "heart")
                            .foregroundStyle(track.likeStatus == .like ? Color.pink : .white.opacity(0.7))
                    }
                    .buttonStyle(.plain)
                } else {
                    RoundedRectangle(cornerRadius: 8)
                        .fill(Color.white.opacity(0.06))
                        .frame(width: 54, height: 54)
                        .overlay { Image(systemName: "music.note").foregroundStyle(.white.opacity(0.3)) }
                    Text("Not Playing")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.5))
                }
            }
            .frame(width: 270, alignment: .leading)

            // Center: Transport + Seek bar
            VStack(spacing: 4) {
                HStack(spacing: 22) {
                    Button { audioEngine.toggleShuffle() } label: {
                        Image(systemName: "shuffle")
                            .font(.subheadline)
                            .foregroundStyle(audioEngine.shuffleEnabled ? accent : .white.opacity(0.65))
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.skipPrevious() } label: {
                        Image(systemName: "backward.fill")
                            .font(.body)
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.togglePlayPause() } label: {
                        ZStack {
                            Circle().fill(.white).frame(width: 34, height: 34)
                            if audioEngine.isBuffering {
                                ProgressView().controlSize(.small).tint(.black)
                            } else {
                                Image(systemName: audioEngine.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.subheadline.bold())
                                    .foregroundStyle(.black)
                            }
                        }
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.skipNext() } label: {
                        Image(systemName: "forward.fill")
                            .font(.body)
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)

                    Button { audioEngine.cycleRepeatMode() } label: {
                        Image(systemName: audioEngine.repeatMode == .one ? "repeat.1" : "repeat")
                            .font(.subheadline)
                            .foregroundStyle(audioEngine.repeatMode == .off ? .white.opacity(0.65) : accent)
                    }
                    .buttonStyle(.plain)
                }

                HStack(spacing: 8) {
                    Text(formatMs(isDragging ? Int(dragMs) : audioEngine.positionMs))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.6))
                        .frame(width: 36, alignment: .trailing)

                    let dur = max(1.0, Double(audioEngine.durationMs))
                    Slider(
                        value: Binding(
                            get: { isDragging ? dragMs : Double(audioEngine.positionMs) },
                            set: { isDragging = true; dragMs = $0 }
                        ),
                        in: 0...dur,
                        onEditingChanged: { editing in
                            if !editing {
                                isDragging = false
                                audioEngine.seekTo(ms: Int(dragMs))
                            }
                        }
                    )
                    .tint(.white)

                    Text(formatMs(audioEngine.durationMs))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.6))
                        .frame(width: 36, alignment: .leading)
                }
                .frame(maxWidth: 520)
            }
            .frame(maxWidth: .infinity)

            // Right: Panel toggles, Devices, Volume
            HStack(spacing: 12) {
                Button(action: onOpenStage) {
                    Image(systemName: "sparkles.tv")
                        .foregroundStyle(.white.opacity(0.85))
                }
                .buttonStyle(.plain)
                .help("Kinetic Stage Mode")

                Button { togglePanel(.pulse) } label: {
                    Image(systemName: "waveform.circle")
                        .foregroundStyle(rightPanelTab == .pulse ? accent : .white.opacity(0.75))
                }
                .buttonStyle(.plain)
                .help("Pulse Visualizer")

                Button { togglePanel(.lyrics) } label: {
                    Image(systemName: "text.quote")
                        .foregroundStyle(rightPanelTab == .lyrics ? accent : .white.opacity(0.75))
                }
                .buttonStyle(.plain)
                .help("Lyrics")

                Button { togglePanel(.upNext) } label: {
                    Image(systemName: "list.bullet")
                        .foregroundStyle(rightPanelTab == .upNext ? accent : .white.opacity(0.75))
                }
                .buttonStyle(.plain)
                .help("Queue")

                Button(action: onDevices) {
                    Image(systemName: connectClient.devices.isEmpty ? "hifispeaker" : "hifispeaker.2.fill")
                        .foregroundStyle(connectClient.devices.isEmpty ? .white.opacity(0.75) : Color(red: 0.53, green: 0.93, blue: 1.0))
                }
                .buttonStyle(.plain)
                .help("Cadence Connect")

                Image(systemName: audioEngine.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.7))
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.volume) },
                        set: { audioEngine.setVolume(Float($0)) }
                    ),
                    in: 0...1
                )
                .frame(width: 84)
                .tint(.white)
            }
            .frame(width: 260, alignment: .trailing)
        }
        .padding(.horizontal, 16)
        .frame(height: 82)
        .background(Color(red: 0.035, green: 0.035, blue: 0.05))
    }

    private func togglePanel(_ tab: PlayerSubTab) {
        rightPanelTab = (rightPanelTab == tab) ? nil : tab
    }

    private func formatMs(_ ms: Int) -> String {
        let s = max(0, ms / 1000)
        return String(format: "%d:%02d", s / 60, s % 60)
    }
}
#endif

private struct DockedMiniPlayerBar: View {
    let track: Track
    @ObservedObject var audioEngine: CadenceAudioEngine
    let hasDevices: Bool
    let onTap: () -> Void
    let onDevices: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                CadenceArtworkView(urlString: track.thumbnailUrl, cornerRadius: 6)
                    .frame(width: 42, height: 42)

                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title)
                        .font(.subheadline.bold())
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    Text(audioEngine.playbackError ?? track.artistDisplay)
                        .font(.caption)
                        .foregroundStyle(audioEngine.playbackError != nil ? Color.red : .white.opacity(0.7))
                        .lineLimit(1)
                }
                Spacer()

                Button(action: onDevices) {
                    Image(systemName: hasDevices ? "hifispeaker.2.fill" : "hifispeaker")
                        .foregroundStyle(hasDevices ? Color(red: 0.53, green: 0.93, blue: 1.0) : .white.opacity(0.8))
                }
                .buttonStyle(.plain)

                Button { audioEngine.togglePlayPause() } label: {
                    if audioEngine.isBuffering {
                        ProgressView().tint(.white)
                    } else {
                        Image(systemName: audioEngine.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title3)
                            .foregroundStyle(.white)
                    }
                }
                .buttonStyle(.plain)

                Button { audioEngine.skipNext() } label: {
                    Image(systemName: "forward.fill")
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.85))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)

            // Thin Spotify-style bottom progress bar
            GeometryReader { geo in
                let ratio = audioEngine.durationMs > 0
                    ? min(1.0, max(0.0, CGFloat(audioEngine.positionMs) / CGFloat(audioEngine.durationMs)))
                    : 0
                ZStack(alignment: .leading) {
                    Rectangle().fill(Color.white.opacity(0.15))
                    Rectangle()
                        .fill(Color.white)
                        .frame(width: geo.size.width * ratio)
                }
            }
            .frame(height: 2)
        }
        .background(Color(red: 0.14, green: 0.12, blue: 0.22), in: RoundedRectangle(cornerRadius: 12))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .contentShape(RoundedRectangle(cornerRadius: 12))
        .onTapGesture(perform: onTap)
    }
}
