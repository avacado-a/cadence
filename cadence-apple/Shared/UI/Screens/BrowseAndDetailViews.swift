import SwiftUI

struct CadenceArtworkView: View {
    let urlString: String?
    var cornerRadius: CGFloat = 10

    var body: some View {
        GeometryReader { geo in
            AsyncImage(url: URL(string: urlString ?? "")) { phase in
                if let img = phase.image {
                    img.resizable()
                        .aspectRatio(contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                } else {
                    Color.white.opacity(0.08)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .overlay {
                            Image(systemName: "music.note")
                                .foregroundStyle(.white.opacity(0.35))
                        }
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
    }
}

enum AppDestination: Hashable {
    case playlist(String)
    case album(String)
    case artist(String)
    case settings
}

struct HomeView: View {
    @ObservedObject var container: CadenceContainer
    @ObservedObject var authStore: AuthStore
    @State private var sections: [BrowseSection] = []
    @State private var chips: [MoodChip] = []
    @State private var selectedChip: String? = nil
    @State private var isLoading = true
    @State private var showSignIn = false

    private let accent = Color(red: 0.55, green: 0.48, blue: 1.0)

    init(container: CadenceContainer) {
        self.container = container
        self.authStore = container.authStore
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 22) {
                // Top greeting / account bar
                HStack(spacing: 12) {
                    if authStore.session.isSignedIn {
                        CadenceArtworkView(urlString: authStore.session.avatarUrl, cornerRadius: 18)
                            .frame(width: 34, height: 34)
                    } else {
                        Button("Sign In") { showSignIn = true }
                            .buttonStyle(.borderedProminent)
                            .tint(accent)
                            .controlSize(.small)
                    }

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            FilterPillButton(title: "All", isSelected: selectedChip == nil) {
                                selectedChip = nil
                                Task { await load(params: nil) }
                            }
                            ForEach(chips) { chip in
                                FilterPillButton(title: chip.title, isSelected: selectedChip == chip.params) {
                                    let next = selectedChip == chip.params ? nil : chip.params
                                    selectedChip = next
                                    Task { await load(params: next) }
                                }
                            }
                        }
                    }

                    #if os(iOS)
                    NavigationLink(value: AppDestination.settings) {
                        Image(systemName: "gearshape.fill")
                            .font(.title3)
                            .foregroundStyle(.white.opacity(0.85))
                    }
                    #endif
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)

                if authStore.sessionNeedsReauth {
                    HStack(spacing: 10) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.yellow)
                        Text("YouTube Music session expired — reconnect to load your library & recommendations.")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.9))
                        Spacer()
                        Button("Reconnect") { showSignIn = true }
                            .buttonStyle(.borderedProminent)
                            .tint(accent)
                            .controlSize(.small)
                    }
                    .padding(12)
                    .background(Color.orange.opacity(0.18), in: RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.orange.opacity(0.45), lineWidth: 1))
                    .padding(.horizontal, 16)
                }

                if isLoading && sections.isEmpty {
                    ProgressView()
                        .frame(maxWidth: .infinity, minHeight: 260)
                } else {
                    // Spotify-style Quick Picks compact grid from first section
                    if let first = sections.first, !first.items.isEmpty {
                        let quickItems = Array(first.items.prefix(6))
                        #if os(macOS)
                        let columns = Array(repeating: GridItem(.flexible(), spacing: 10), count: 3)
                        #else
                        let columns = Array(repeating: GridItem(.flexible(), spacing: 8), count: 2)
                        #endif
                        LazyVGrid(columns: columns, spacing: 8) {
                            ForEach(quickItems) { item in
                                QuickPickCard(item: item, container: container)
                            }
                        }
                        .padding(.horizontal, 16)

                        if first.items.count > 6 {
                            let rest = BrowseSection(title: first.title, items: Array(first.items.dropFirst(6)))
                            SectionRowView(section: rest, container: container)
                        }
                    }

                    ForEach(sections.dropFirst()) { section in
                        SectionRowView(section: section, container: container)
                    }
                }
            }
            .padding(.bottom, 100)
        }
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle("Home")
        .sheet(isPresented: $showSignIn) {
            SignInView(authStore: authStore, ytmClient: container.ytmClient) {
                container.syncConnectIfSignedIn()
            }
        }
        .task(id: "\(authStore.session.isSignedIn)-\(authStore.cookieRevision)") {
            selectedChip = nil
            await load(params: nil)
        }
        .refreshable {
            await load(params: selectedChip)
        }
    }

    private func load(params: String?) async {
        isLoading = true
        let feed = await container.ytmClient.fetchHome(params: params)
        sections = feed.sections
        if params == nil { chips = feed.chips }
        isLoading = false
    }
}

private struct FilterPillButton: View {
    let title: String
    let isSelected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(isSelected ? .black : .white)
                .padding(.horizontal, 14)
                .padding(.vertical, 7)
                .background(
                    Capsule().fill(isSelected ? Color(red: 0.55, green: 0.48, blue: 1.0) : Color.white.opacity(0.11))
                )
        }
        .buttonStyle(.plain)
    }
}

private struct QuickPickCard: View {
    let item: BrowseItem
    @ObservedObject var container: CadenceContainer

    var body: some View {
        switch item {
        case .song(let track), .video(let track):
            Button { container.audioEngine.playTrack(track) } label: { cardBody }
                .buttonStyle(.plain)
        case .playlist(let id, _, _, _):
            NavigationLink(value: AppDestination.playlist(id)) { cardBody }.buttonStyle(.plain)
        case .album(let id, _, _, _):
            NavigationLink(value: AppDestination.album(id)) { cardBody }.buttonStyle(.plain)
        case .artist(let id, _, _, _):
            NavigationLink(value: AppDestination.artist(id)) { cardBody }.buttonStyle(.plain)
        }
    }

    private var cardBody: some View {
        HStack(spacing: 10) {
            CadenceArtworkView(urlString: item.thumbnailUrl, cornerRadius: 6)
                .frame(width: 54, height: 54)
            Text(item.title)
                .font(.caption.bold())
                .foregroundStyle(.white)
                .lineLimit(2)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 4)
        }
        .frame(height: 54)
        .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
        .contentShape(RoundedRectangle(cornerRadius: 8))
    }
}

struct ExploreView: View {
    @ObservedObject var container: CadenceContainer
    @State private var sections: [BrowseSection] = []
    @State private var isLoading = true

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 22) {
                if isLoading && sections.isEmpty {
                    ProgressView().frame(maxWidth: .infinity, minHeight: 240)
                } else {
                    ForEach(sections) { section in
                        SectionRowView(section: section, container: container)
                    }
                }
            }
            .padding(.top, 12)
            .padding(.bottom, 100)
        }
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle("Explore")
        .task {
            if sections.isEmpty {
                isLoading = true
                sections = await container.ytmClient.fetchExplore().sections
                isLoading = false
            }
        }
    }
}

struct SearchView: View {
    @ObservedObject var container: CadenceContainer
    @State private var query = ""
    @State private var filter: SearchFilter = .all
    @State private var sections: [BrowseSection] = []
    @State private var isSearching = false

    var body: some View {
        VStack(spacing: 10) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(SearchFilter.allCases) { f in
                        FilterPillButton(title: f.rawValue, isSelected: filter == f) {
                            filter = f
                            if !query.trimmingCharacters(in: .whitespaces).isEmpty {
                                Task { await runSearch() }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
            }
            .padding(.top, 6)

            if isSearching {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if sections.isEmpty {
                ContentUnavailableView(
                    query.isEmpty ? "Search YouTube Music" : "No Results",
                    systemImage: "magnifyingglass",
                    description: Text(query.isEmpty ? "Find songs, artists, albums, and playlists." : "Try a different search.")
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if filter == .all {
                combinedAllSearchView
            } else {
                List {
                    ForEach(sections) { section in
                        Section(section.title) {
                            ForEach(section.items) { item in
                                BrowseItemRow(item: item, container: container)
                                    .listRowBackground(Color.clear)
                            }
                        }
                    }
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
        }
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle("Search")
        .searchable(text: $query, prompt: "Songs, artists, albums...")
        .onSubmit(of: .search) {
            Task { await runSearch() }
        }
        .onAppear {
            let ext = container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if !ext.isEmpty && ext != query {
                query = ext
                Task { await runSearch() }
            }
        }
        .onChange(of: container.searchTrigger) { _, _ in
            let ext = container.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if !ext.isEmpty {
                query = ext
                Task { await runSearch() }
            }
        }
    }

    private func runSearch() async {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return }
        isSearching = true
        sections = await container.ytmClient.search(query: q, filter: filter).sections
        isSearching = false
    }

    @ViewBuilder
    private var combinedAllSearchView: some View {
        let topResult = sections.first(where: { $0.title == "Top Result" })?.items.first
        let songsSection = sections.first(where: { $0.title.localizedCaseInsensitiveContains("song") })
        let handledTitles: Set<String> = ["Top Result", songsSection?.title ?? "Songs", "Artists", "Albums", "Playlists", "Videos"]

        ScrollView {
            LazyVStack(alignment: .leading, spacing: 26) {
                if topResult != nil || songsSection != nil {
                    #if os(macOS)
                    HStack(alignment: .top, spacing: 22) {
                        if let top = topResult {
                            topResultHeroCard(top)
                                .frame(minWidth: 280, maxWidth: 380)
                        }
                        if let songs = songsSection, !songs.items.isEmpty {
                            songsCompactColumn(songs)
                                .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(.horizontal, 16)
                    #else
                    VStack(alignment: .leading, spacing: 20) {
                        if let top = topResult {
                            topResultHeroCard(top)
                        }
                        if let songs = songsSection, !songs.items.isEmpty {
                            songsCompactColumn(songs)
                        }
                    }
                    .padding(.horizontal, 16)
                    #endif
                }

                if let artists = sections.first(where: { $0.title == "Artists" }), !artists.items.isEmpty {
                    searchHorizontalShelf(title: "Artists", items: artists.items, targetFilter: .artists, style: .artistCircle)
                }
                if let albums = sections.first(where: { $0.title == "Albums" }), !albums.items.isEmpty {
                    searchHorizontalShelf(title: "Albums", items: albums.items, targetFilter: .albums, style: .square)
                }
                if let playlists = sections.first(where: { $0.title == "Playlists" }), !playlists.items.isEmpty {
                    searchHorizontalShelf(title: "Playlists", items: playlists.items, targetFilter: .playlists, style: .square)
                }
                if let videos = sections.first(where: { $0.title == "Videos" }), !videos.items.isEmpty {
                    searchHorizontalShelf(title: "Videos", items: videos.items, targetFilter: .videos, style: .wideVideo)
                }

                ForEach(sections.filter { !handledTitles.contains($0.title) }) { section in
                    SectionRowView(section: section, container: container)
                }
            }
            .padding(.top, 8)
            .padding(.bottom, 100)
        }
    }

    private func topResultHeroCard(_ item: BrowseItem) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Top Result")
                .font(.title3.bold())
                .foregroundStyle(.white)

            searchItemActionWrapper(item) {
                VStack(alignment: .leading, spacing: 14) {
                    AsyncImage(url: URL(string: item.thumbnailUrl ?? "")) { phase in
                        if let img = phase.image {
                            img.resizable().scaledToFill()
                        } else {
                            RoundedRectangle(cornerRadius: 10).fill(Color.white.opacity(0.08))
                        }
                    }
                    .frame(width: 92, height: 92)
                    .clipShape(isArtist(item) ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 10)))

                    VStack(alignment: .leading, spacing: 6) {
                        Text(item.title)
                            .font(.title2.bold())
                            .foregroundStyle(.white)
                            .lineLimit(2)
                        HStack(spacing: 8) {
                            Text(badgeLabel(for: item))
                                .font(.caption.bold())
                                .foregroundStyle(.black)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(Capsule().fill(Color.white))
                            Text(item.subtitle)
                                .font(.subheadline)
                                .foregroundStyle(.white.opacity(0.72))
                                .lineLimit(1)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(18)
                .background(
                    RoundedRectangle(cornerRadius: 14)
                        .fill(Color.white.opacity(0.06))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 14)
                        .stroke(Color.white.opacity(0.08), lineWidth: 1)
                )
            }
        }
    }

    private func songsCompactColumn(_ songs: BrowseSection) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Songs")
                    .font(.title3.bold())
                    .foregroundStyle(.white)
                Spacer()
                Button("See all") {
                    filter = .songs
                    Task { await runSearch() }
                }
                .font(.caption.bold())
                .foregroundStyle(.white.opacity(0.68))
                .buttonStyle(.plain)
            }
            VStack(spacing: 4) {
                ForEach(Array(songs.items.prefix(5))) { item in
                    BrowseItemRow(item: item, container: container)
                }
            }
        }
    }

    private enum SearchShelfStyle {
        case square
        case artistCircle
        case wideVideo
    }

    private func searchHorizontalShelf(title: String, items: [BrowseItem], targetFilter: SearchFilter, style: SearchShelfStyle) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(title)
                    .font(.title3.bold())
                    .foregroundStyle(.white)
                Spacer()
                Button("See all") {
                    filter = targetFilter
                    Task { await runSearch() }
                }
                .font(.caption.bold())
                .foregroundStyle(.white.opacity(0.68))
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 16)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 14) {
                    ForEach(items) { item in
                        searchShelfCard(item: item, style: style)
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }

    private func searchShelfCard(item: BrowseItem, style: SearchShelfStyle) -> some View {
        searchItemActionWrapper(item) {
            let cardW: CGFloat = style == .wideVideo ? 210 : 144
            let artH: CGFloat = style == .wideVideo ? 118 : 144
            VStack(alignment: style == .artistCircle ? .center : .leading, spacing: 8) {
                AsyncImage(url: URL(string: item.thumbnailUrl ?? "")) { phase in
                    if let img = phase.image {
                        img.resizable().scaledToFill()
                    } else {
                        Color.white.opacity(0.08)
                    }
                }
                .frame(width: cardW, height: artH)
                .clipShape(style == .artistCircle ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 10)))

                Text(item.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Text(item.subtitle.isEmpty ? badgeLabel(for: item) : item.subtitle)
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.62))
                    .lineLimit(1)
            }
            .frame(width: cardW, alignment: style == .artistCircle ? .center : .leading)
        }
    }

    @ViewBuilder
    private func searchItemActionWrapper<Content: View>(_ item: BrowseItem, @ViewBuilder content: () -> Content) -> some View {
        switch item {
        case .song(let track), .video(let track):
            Button {
                container.audioEngine.playTrack(track)
            } label: {
                content()
            }
            .buttonStyle(.plain)
        case .album(let id, _, _, _):
            NavigationLink(value: AppDestination.album(id)) { content() }
                .buttonStyle(.plain)
        case .playlist(let id, _, _, _):
            NavigationLink(value: AppDestination.playlist(id)) { content() }
                .buttonStyle(.plain)
        case .artist(let id, _, _, _):
            NavigationLink(value: AppDestination.artist(id)) { content() }
                .buttonStyle(.plain)
        }
    }

    private func isArtist(_ item: BrowseItem) -> Bool {
        if case .artist = item { return true }
        return false
    }

    private func badgeLabel(for item: BrowseItem) -> String {
        switch item {
        case .song: return "Song"
        case .video: return "Video"
        case .album: return "Album"
        case .playlist: return "Playlist"
        case .artist: return "Artist"
        }
    }
}

struct LibraryView: View {
    @ObservedObject var container: CadenceContainer
    @ObservedObject var authStore: AuthStore
    @State private var items: [BrowseItem] = []
    @State private var isLoading = false

    var body: some View {
        List {
            if !authStore.session.isSignedIn {
                Section {
                    Text("Sign in to YouTube Music in Settings to sync your playlists, liked songs, and recommendations across devices.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .listRowBackground(Color.clear)
            } else if isLoading && items.isEmpty {
                ProgressView().listRowBackground(Color.clear)
            } else {
                ForEach(items) { item in
                    BrowseItemRow(item: item, container: container)
                        .listRowBackground(Color.clear)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle("Your Library")
        #if os(iOS)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink(value: AppDestination.settings) {
                    Image(systemName: "gearshape.fill")
                }
            }
        }
        #endif
        .task(id: "\(authStore.session.isSignedIn)-\(authStore.cookieRevision)") {
            guard authStore.session.isSignedIn else { return }
            isLoading = true
            items = await container.ytmClient.fetchLibrary()
            isLoading = false
        }
        .refreshable {
            guard authStore.session.isSignedIn else { return }
            items = await container.ytmClient.fetchLibrary()
        }
    }
}

struct SettingsView: View {
    @ObservedObject var container: CadenceContainer
    @ObservedObject var authStore: AuthStore
    @ObservedObject var audioEngine: CadenceAudioEngine
    @ObservedObject var connectClient: CadenceConnectClient
    @State private var showSignIn = false
    @State private var showConnect = false
    @State private var cacheSizeText: String = "0.0 MB"
    @State private var cacheClearedBanner = false

    private let eqLabels = ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"]

    init(container: CadenceContainer, authStore: AuthStore, audioEngine: CadenceAudioEngine) {
        self.container = container
        self.authStore = authStore
        self.audioEngine = audioEngine
        self.connectClient = container.connectClient
    }

    var body: some View {
        Form {
            accountSection
            connectSection
            streamingSection
            storageSection
            soundSection
            appearanceSection
            cinematicAndWallpaperSection
            reliabilitySection
        }
        #if os(macOS)
        .formStyle(.grouped)
        #endif
        .scrollContentBackground(.hidden)
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle("Settings")
        .onAppear {
            refreshCacheSize()
        }
        .sheet(isPresented: $showSignIn) {
            SignInView(authStore: authStore, ytmClient: container.ytmClient) {
                container.syncConnectIfSignedIn()
            }
        }
        .sheet(isPresented: $showConnect) {
            ConnectDevicesSheet(
                connectClient: connectClient,
                audioEngine: audioEngine,
                authStore: authStore,
                onReconnect: { container.refreshAccountAndReconnect() }
            )
        }
    }

    private var accountSection: some View {
        Section("Account & YouTube Music") {
            if authStore.session.isSignedIn {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(authStore.session.accountName.isEmpty ? "Signed In" : authStore.session.accountName)
                            .font(.headline)
                        let identity = authStore.session.connectIdentityLabel
                        Text(identity)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Sign Out", role: .destructive) {
                        authStore.clearSession()
                        container.syncConnectIfSignedIn()
                    }
                }
            } else {
                Button("Sign in to YouTube Music") {
                    showSignIn = true
                }
            }
            Toggle("Pause History (Incognito)", isOn: $audioEngine.settings.incognitoMode)
                .onChange(of: audioEngine.settings.incognitoMode) { _, _ in audioEngine.saveSettings() }
            Toggle("Sync Listens to YouTube Music", isOn: $audioEngine.settings.syncHistoryToYtm)
                .onChange(of: audioEngine.settings.syncHistoryToYtm) { _, _ in audioEngine.saveSettings() }
        }
    }

    private var connectSection: some View {
        Section("Cadence Connect (Device Switching)") {
            Button {
                showConnect = true
            } label: {
                HStack {
                    Text("Open Connected Devices")
                    Spacer()
                    HStack(spacing: 6) {
                        Circle()
                            .fill(connectClient.isConnected ? Color.green : Color.orange)
                            .frame(width: 8, height: 8)
                        Text(connectClient.devices.isEmpty
                             ? (connectClient.isConnected ? "Online" : "Offline")
                             : "\(connectClient.devices.count) other")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            TextField("Device Name", text: $audioEngine.settings.deviceName)
                .onChange(of: audioEngine.settings.deviceName) { _, _ in
                    audioEngine.saveSettings()
                    container.syncConnectIfSignedIn()
                }
            DisclosureGroup("Advanced Connection") {
                TextField("Shared Room Code (Optional)", text: $audioEngine.settings.connectRoomOverride)
                    .onSubmit {
                        audioEngine.saveSettings()
                        container.syncConnectIfSignedIn()
                    }
                TextField("Relay URL", text: $audioEngine.settings.connectRelayUrl)
                    .onSubmit {
                        audioEngine.saveSettings()
                        container.syncConnectIfSignedIn()
                    }
            }
            HStack {
                Text("Version")
                    .foregroundStyle(.secondary)
                Spacer()
                let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0v2"
                let bld = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "2"
                Text("\(ver) (\(bld))")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var streamingSection: some View {
        Section("Audio & Streaming") {
            Picker("Wi-Fi Audio Quality", selection: $audioEngine.settings.wifiAudioQuality) {
                ForEach(AudioQualityTier.allCases) { tier in
                    Text(tier.label).tag(tier)
                }
            }
            .onChange(of: audioEngine.settings.wifiAudioQuality) { _, _ in audioEngine.saveSettings() }

            #if os(iOS)
            Picker("Mobile Data Audio Quality", selection: $audioEngine.settings.cellularAudioQuality) {
                ForEach(AudioQualityTier.allCases) { tier in
                    Text(tier.label).tag(tier)
                }
            }
            .onChange(of: audioEngine.settings.cellularAudioQuality) { _, _ in audioEngine.saveSettings() }
            #endif

            Toggle("Smart Instant Start", isOn: $audioEngine.settings.adaptiveFastStart)
                .onChange(of: audioEngine.settings.adaptiveFastStart) { _, _ in audioEngine.saveSettings() }
            Toggle("Preload Song Beginnings", isOn: $audioEngine.settings.smartHeadCaching)
                .onChange(of: audioEngine.settings.smartHeadCaching) { _, _ in audioEngine.saveSettings() }

            Picker("Wi-Fi Video Resolution", selection: $audioEngine.settings.wifiVideoQuality) {
                ForEach(VideoQualityTier.allCases) { tier in
                    Text(tier.label).tag(tier)
                }
            }
            .onChange(of: audioEngine.settings.wifiVideoQuality) { _, _ in audioEngine.saveSettings() }

            #if os(iOS)
            Picker("Mobile Data Video Resolution", selection: $audioEngine.settings.cellularVideoQuality) {
                ForEach(VideoQualityTier.allCases) { tier in
                    Text(tier.label).tag(tier)
                }
            }
            .onChange(of: audioEngine.settings.cellularVideoQuality) { _, _ in audioEngine.saveSettings() }

            Toggle("Audio-Only on Mobile Data", isOn: $audioEngine.settings.audioOnlyOnCellular)
                .onChange(of: audioEngine.settings.audioOnlyOnCellular) { _, _ in audioEngine.saveSettings() }
            #endif
            Toggle("Skip Non-Music Intros (SponsorBlock)", isOn: $audioEngine.settings.skipSponsorSegments)
                .onChange(of: audioEngine.settings.skipSponsorSegments) { _, _ in audioEngine.saveSettings() }

            Picker("Audio Format (Codec)", selection: $audioEngine.settings.audioCodecPreference) {
                ForEach(AudioCodecPref.allCases) { codec in
                    Text(codec.label).tag(codec)
                }
            }
            .onChange(of: audioEngine.settings.audioCodecPreference) { _, _ in audioEngine.saveSettings() }
        }
    }

    private var storageSection: some View {
        Section("Data Limits & Storage") {
            Toggle("Offline-Only Mode", isOn: $audioEngine.settings.offlineOnlyMode)
                .onChange(of: audioEngine.settings.offlineOnlyMode) { _, _ in audioEngine.saveSettings() }

            Picker("Download Quality", selection: $audioEngine.settings.downloadQuality) {
                ForEach(AudioQualityTier.allCases) { tier in
                    Text(tier.label).tag(tier)
                }
            }
            .onChange(of: audioEngine.settings.downloadQuality) { _, _ in audioEngine.saveSettings() }

            Toggle("Download on Wi-Fi Only", isOn: $audioEngine.settings.wifiOnlyDownloads)
                .onChange(of: audioEngine.settings.wifiOnlyDownloads) { _, _ in audioEngine.saveSettings() }

            VStack(alignment: .leading, spacing: 4) {
                Text("Smart Playback Cache Limit: \(audioEngine.settings.maxCacheSizeMb) MB")
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.maxCacheSizeMb) },
                        set: { audioEngine.settings.maxCacheSizeMb = Int($0.rounded()) }
                    ),
                    in: 512...16384,
                    step: 256,
                    onEditingChanged: { editing in
                        if !editing {
                            audioEngine.saveSettings()
                            audioEngine.enforceCacheLimit()
                            refreshCacheSize()
                        }
                    }
                )
            }

            VStack(alignment: .leading, spacing: 4) {
                Text("Preload Upcoming Songs: \(audioEngine.settings.prefetchCount)")
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.prefetchCount) },
                        set: { audioEngine.settings.prefetchCount = Int($0.rounded()) }
                    ),
                    in: 0...10,
                    step: 1,
                    onEditingChanged: { editing in
                        if !editing { audioEngine.saveSettings() }
                    }
                )
            }

            Toggle("Preload Only on Wi-Fi", isOn: $audioEngine.settings.prefetchWifiOnly)
                .onChange(of: audioEngine.settings.prefetchWifiOnly) { _, _ in audioEngine.saveSettings() }

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Playback Cache Used")
                    Text(cacheSizeText)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button(cacheClearedBanner ? "Cache Cleared" : "Clear Playback Cache") {
                    audioEngine.clearPlaybackCache()
                    cacheClearedBanner = true
                    refreshCacheSize()
                }
                .buttonStyle(.bordered)
            }
        }
    }

    private var soundSection: some View {
        Section("Sound & Equalizer") {
            Toggle("10-Band Equalizer (Cached/IOS tracks)", isOn: $audioEngine.settings.eqEnabled)
                .onChange(of: audioEngine.settings.eqEnabled) { _, _ in audioEngine.applyEqSettings() }

            if audioEngine.settings.eqEnabled {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(EqPreset.allCases.filter { $0 != .custom }) { preset in
                            let selected = audioEngine.settings.eqPreset == preset.rawValue
                            Button(preset.label) {
                                audioEngine.settings.eqPreset = preset.rawValue
                                audioEngine.settings.eqBandsDb = preset.bandsDb
                                audioEngine.applyEqSettings()
                            }
                            .buttonStyle(.bordered)
                            .tint(selected ? Color(red: 0.55, green: 0.48, blue: 1.0) : .gray)
                        }
                    }
                    .padding(.vertical, 4)
                }

                ForEach(0..<10, id: \.self) { idx in
                    HStack {
                        Text("\(eqLabels[idx]) Hz")
                            .font(.caption.monospacedDigit())
                            .frame(width: 54, alignment: .leading)
                        Slider(
                            value: Binding(
                                get: { Double(audioEngine.settings.eqBandsDb[idx]) },
                                set: {
                                    audioEngine.settings.eqBandsDb[idx] = Float($0)
                                    audioEngine.settings.eqPreset = EqPreset.custom.rawValue
                                    audioEngine.applyEqSettings()
                                }
                            ),
                            in: -12...12,
                            step: 0.5
                        )
                        Text(String(format: "%+.1f", audioEngine.settings.eqBandsDb[idx]))
                            .font(.caption.monospacedDigit())
                            .frame(width: 44, alignment: .trailing)
                    }
                }
            }

            VStack(alignment: .leading, spacing: 4) {
                Text("Bass Boost: \(audioEngine.settings.bassBoostStrength)%")
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.bassBoostStrength) },
                        set: {
                            audioEngine.settings.bassBoostStrength = Int($0.rounded())
                            audioEngine.applyEqSettings()
                        }
                    ),
                    in: 0...100,
                    step: 5
                )
            }

            Toggle("Volume Leveling", isOn: $audioEngine.settings.loudnessNormalization)
                .onChange(of: audioEngine.settings.loudnessNormalization) { _, _ in audioEngine.saveSettings() }

            VStack(alignment: .leading, spacing: 4) {
                Text("Smooth Transitions (Crossfade): \(audioEngine.settings.crossfadeSeconds)s")
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.crossfadeSeconds) },
                        set: { audioEngine.settings.crossfadeSeconds = Int($0.rounded()) }
                    ),
                    in: 0...12,
                    step: 1,
                    onEditingChanged: { editing in
                        if !editing { audioEngine.saveSettings() }
                    }
                )
            }

            Toggle("Skip Silent Gaps", isOn: $audioEngine.settings.skipSilence)
                .onChange(of: audioEngine.settings.skipSilence) { _, _ in audioEngine.saveSettings() }

            VStack(alignment: .leading, spacing: 4) {
                Text(String(format: "Playback Speed: %.2fx", audioEngine.settings.playbackSpeed))
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.playbackSpeed) },
                        set: {
                            audioEngine.settings.playbackSpeed = Float(($0 * 20.0).rounded() / 20.0)
                            audioEngine.applyPlaybackSpeed()
                        }
                    ),
                    in: 0.5...2.0,
                    step: 0.05
                )
            }
        }
    }

    private var appearanceSection: some View {
        Section("Lyrics & Look") {
            Picker("App Theme", selection: $audioEngine.settings.themeMode) {
                ForEach(AppThemeMode.allCases) { mode in
                    Text(mode.label).tag(mode)
                }
            }
            .onChange(of: audioEngine.settings.themeMode) { _, _ in audioEngine.saveSettings() }

            Toggle("Animated Now Playing Backdrop", isOn: $audioEngine.settings.animatedNowPlayingGradient)
                .onChange(of: audioEngine.settings.animatedNowPlayingGradient) { _, _ in audioEngine.saveSettings() }
            Toggle("Swipe Mini-Player to Skip", isOn: $audioEngine.settings.swipeMiniPlayerToSkip)
                .onChange(of: audioEngine.settings.swipeMiniPlayerToSkip) { _, _ in audioEngine.saveSettings() }
            Toggle("Show Romanized Pronunciation", isOn: $audioEngine.settings.showRomanization)
                .onChange(of: audioEngine.settings.showRomanization) { _, _ in audioEngine.saveSettings() }

            VStack(alignment: .leading, spacing: 4) {
                Text(String(format: "Lyrics Text Size: %.1fx", audioEngine.settings.lyricsFontScale))
                Slider(
                    value: Binding(
                        get: { Double(audioEngine.settings.lyricsFontScale) },
                        set: { audioEngine.settings.lyricsFontScale = Float(($0 * 10.0).rounded() / 10.0) }
                    ),
                    in: 0.8...1.5,
                    step: 0.1,
                    onEditingChanged: { editing in
                        if !editing { audioEngine.saveSettings() }
                    }
                )
            }
        }
    }

    private var cinematicAndWallpaperSection: some View {
        Section("Cinematic Mode & Desktop Background") {
            #if os(macOS)
            Toggle("Live Desktop Wallpaper (Word Sync & Visualizer)", isOn: $audioEngine.settings.desktopWallpaperEnabled)
                .onChange(of: audioEngine.settings.desktopWallpaperEnabled) { _, enabled in
                    audioEngine.saveSettings()
                    DesktopWallpaperManager.shared.sync(enabled: enabled, audioEngine: audioEngine)
                }

            if audioEngine.settings.desktopWallpaperEnabled {
                Toggle("Show Word-Synced Lyrics on Wallpaper", isOn: $audioEngine.settings.desktopWallpaperShowLyrics)
                    .onChange(of: audioEngine.settings.desktopWallpaperShowLyrics) { _, _ in audioEngine.saveSettings() }

                VStack(alignment: .leading, spacing: 4) {
                    Text("Wallpaper Dimming: \(Int(audioEngine.settings.desktopWallpaperDim * 100))%")
                    Slider(
                        value: Binding(
                            get: { Double(audioEngine.settings.desktopWallpaperDim) },
                            set: { audioEngine.settings.desktopWallpaperDim = Float($0) }
                        ),
                        in: 0.0...0.75,
                        step: 0.05,
                        onEditingChanged: { editing in
                            if !editing { audioEngine.saveSettings() }
                        }
                    )
                }
            }

            Toggle("Ambient Screen Edge-Lighting", isOn: $audioEngine.settings.ambientEdgeLightingEnabled)
                .onChange(of: audioEngine.settings.ambientEdgeLightingEnabled) { _, enabled in
                    audioEngine.saveSettings()
                    AmbientEdgeLightingManager.shared.sync(enabled: enabled, audioEngine: audioEngine)
                }

            if audioEngine.settings.ambientEdgeLightingEnabled {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Edge-Lighting Intensity: \(Int(audioEngine.settings.ambientEdgeLightingIntensity * 100))%")
                    Slider(
                        value: Binding(
                            get: { Double(audioEngine.settings.ambientEdgeLightingIntensity) },
                            set: { audioEngine.settings.ambientEdgeLightingIntensity = Float($0) }
                        ),
                        in: 0.25...1.0,
                        step: 0.05,
                        onEditingChanged: { editing in
                            if !editing { audioEngine.saveSettings() }
                        }
                    )
                }
            }
            #endif

            Toggle("Auto-Cycle Visualizer Scenes", isOn: $audioEngine.settings.stageAutoCycle)
                .onChange(of: audioEngine.settings.stageAutoCycle) { _, _ in audioEngine.saveSettings() }

            if !audioEngine.settings.stageAutoCycle {
                Picker("Default Scene", selection: $audioEngine.settings.stageSceneStyle) {
                    ForEach(StageVisualizerStyle.allCases) { style in
                        Text(style.rawValue).tag(style.rawValue)
                    }
                }
                .onChange(of: audioEngine.settings.stageSceneStyle) { _, _ in audioEngine.saveSettings() }
            }

            Picker("Lyrics Display Style", selection: $audioEngine.settings.stageLyricsStyle) {
                ForEach(StageLyricsStyle.allCases) { st in
                    Text(st.label).tag(st)
                }
            }
            .onChange(of: audioEngine.settings.stageLyricsStyle) { _, _ in audioEngine.saveSettings() }

            Picker("Lyrics Font Style", selection: $audioEngine.settings.stageFontDesign) {
                ForEach(StageFontDesign.allCases) { fd in
                    Text(fd.label).tag(fd)
                }
            }
            .onChange(of: audioEngine.settings.stageFontDesign) { _, _ in audioEngine.saveSettings() }

            Toggle("Album Art Backdrop Glow", isOn: $audioEngine.settings.stageShowAlbumArtBackdrop)
                .onChange(of: audioEngine.settings.stageShowAlbumArtBackdrop) { _, _ in audioEngine.saveSettings() }

            Toggle("Corner Track Watermark", isOn: $audioEngine.settings.stageShowTrackWatermark)
                .onChange(of: audioEngine.settings.stageShowTrackWatermark) { _, _ in audioEngine.saveSettings() }

            Toggle("Lock-Screen Clock in Stage", isOn: $audioEngine.settings.stageShowLockScreenClock)
                .onChange(of: audioEngine.settings.stageShowLockScreenClock) { _, _ in audioEngine.saveSettings() }

            #if os(macOS)
            Text("Shown on Stage Mode and Live Desktop Wallpaper. macOS blocks third-party apps from drawing over the system password lock screen.")
                .font(.caption)
                .foregroundStyle(.secondary)
            #endif
        }
    }

    private var reliabilitySection: some View {
        Section("Playback & Reliability") {
            Toggle("Endless Smart Radio", isOn: $audioEngine.settings.autoplayEnabled)
                .onChange(of: audioEngine.settings.autoplayEnabled) { _, _ in audioEngine.saveSettings() }
        }
    }

    private func refreshCacheSize() {
        cacheSizeText = String(format: "%.1f MB", audioEngine.cacheSizeMb())
    }
}

private struct SectionRowView: View {
    let section: BrowseSection
    @ObservedObject var container: CadenceContainer

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(section.title)
                .font(.title3.bold())
                .foregroundStyle(.white)
                .padding(.horizontal, 16)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 14) {
                    ForEach(section.items) { item in
                        BrowseCard(item: item, container: container)
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }
}

private struct BrowseCard: View {
    let item: BrowseItem
    @ObservedObject var container: CadenceContainer
    @State private var isHovered = false

    var body: some View {
        switch item {
        case .song(let track), .video(let track):
            Button {
                container.audioEngine.playTrack(track)
            } label: {
                cardContent(showPlayBadge: isHovered)
            }
            .buttonStyle(.plain)
            .onHover { isHovered = $0 }
        case .playlist(let id, _, _, _):
            NavigationLink(value: AppDestination.playlist(id)) { cardContent(showPlayBadge: false) }.buttonStyle(.plain)
        case .album(let id, _, _, _):
            NavigationLink(value: AppDestination.album(id)) { cardContent(showPlayBadge: false) }.buttonStyle(.plain)
        case .artist(let id, _, _, _):
            NavigationLink(value: AppDestination.artist(id)) { cardContent(showPlayBadge: false) }.buttonStyle(.plain)
        }
    }

    private func cardContent(showPlayBadge: Bool) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack(alignment: .bottomTrailing) {
                CadenceArtworkView(urlString: item.thumbnailUrl, cornerRadius: 10)
                    .frame(width: 152, height: 152)
                if showPlayBadge {
                    Circle()
                        .fill(Color(red: 0.55, green: 0.48, blue: 1.0))
                        .frame(width: 40, height: 40)
                        .overlay {
                            Image(systemName: "play.fill")
                                .font(.subheadline)
                                .foregroundStyle(.white)
                        }
                        .padding(8)
                        .shadow(radius: 6)
                }
            }
            Text(item.title)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.white)
                .lineLimit(1)
            Text(item.subtitle)
                .font(.caption)
                .foregroundStyle(.white.opacity(0.62))
                .lineLimit(1)
        }
        .frame(width: 152, alignment: .leading)
        .padding(8)
        .background(isHovered ? Color.white.opacity(0.06) : Color.clear, in: RoundedRectangle(cornerRadius: 12))
    }
}

private struct BrowseItemRow: View {
    let item: BrowseItem
    @ObservedObject var container: CadenceContainer

    var body: some View {
        switch item {
        case .song(let track), .video(let track):
            Button {
                container.audioEngine.playTrack(track)
            } label: {
                rowContent
            }
            .buttonStyle(.plain)
            .contextMenu {
                Button("Play Next") { container.audioEngine.addToQueueNext(track) }
                Button("Add to Queue") { container.audioEngine.addToQueueEnd(track) }
                Button("Download Offline") { container.audioEngine.downloadTrack(track) }
            }
        case .playlist(let id, _, _, _):
            NavigationLink(value: AppDestination.playlist(id)) { rowContent }
        case .album(let id, _, _, _):
            NavigationLink(value: AppDestination.album(id)) { rowContent }
        case .artist(let id, _, _, _):
            NavigationLink(value: AppDestination.artist(id)) { rowContent }
        }
    }

    private var rowContent: some View {
        HStack(spacing: 12) {
            CadenceArtworkView(urlString: item.thumbnailUrl, cornerRadius: 8)
                .frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title).font(.subheadline.weight(.medium)).foregroundStyle(.white).lineLimit(1)
                Text(item.subtitle).font(.caption).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
            }
            Spacer()
        }
        .contentShape(Rectangle())
    }
}

struct PlaylistDetailView: View {
    let playlistId: String
    @ObservedObject var container: CadenceContainer
    @State private var detail: PlaylistDetail?

    var body: some View {
        List {
            if let detail {
                Section {
                    HStack(spacing: 16) {
                        CadenceArtworkView(urlString: detail.thumbnailUrl, cornerRadius: 12)
                            .frame(width: 112, height: 112)
                        VStack(alignment: .leading, spacing: 8) {
                            Text(detail.title).font(.title2.bold()).foregroundStyle(.white)
                            Text(detail.subtitle).font(.caption).foregroundStyle(.white.opacity(0.68))
                            Button {
                                if let first = detail.tracks.first {
                                    container.audioEngine.playTrack(first, inQueue: detail.tracks, startIndex: 0, sourceLabel: detail.title)
                                }
                            } label: {
                                Label("Play", systemImage: "play.fill")
                                    .font(.subheadline.bold())
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(Color(red: 0.55, green: 0.48, blue: 1.0))
                        }
                    }
                    .padding(.vertical, 8)
                }
                .listRowBackground(Color.clear)

                ForEach(Array(detail.tracks.enumerated()), id: \.offset) { idx, track in
                    HStack(spacing: 12) {
                        Text("\(idx + 1)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.white.opacity(0.5))
                            .frame(width: 24)
                        CadenceArtworkView(urlString: track.thumbnailUrl, cornerRadius: 6)
                            .frame(width: 44, height: 44)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(track.title).foregroundStyle(.white).lineLimit(1)
                            Text(track.artistDisplay).font(.caption).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                        }
                        Spacer()
                    }
                    .listRowBackground(Color.clear)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        container.audioEngine.playTrack(track, inQueue: detail.tracks, startIndex: idx, sourceLabel: detail.title)
                    }
                }
            } else {
                ProgressView().listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle(detail?.title ?? "Playlist")
        .task { detail = await container.ytmClient.fetchPlaylist(playlistId: playlistId) }
    }
}

struct AlbumDetailView: View {
    let albumId: String
    @ObservedObject var container: CadenceContainer
    @State private var detail: AlbumDetail?

    var body: some View {
        List {
            if let detail {
                Section {
                    HStack(spacing: 16) {
                        CadenceArtworkView(urlString: detail.thumbnailUrl, cornerRadius: 12)
                            .frame(width: 112, height: 112)
                        VStack(alignment: .leading, spacing: 8) {
                            Text(detail.title).font(.title2.bold()).foregroundStyle(.white)
                            Text(detail.artist).font(.caption).foregroundStyle(.white.opacity(0.68))
                            Button {
                                if let first = detail.tracks.first {
                                    container.audioEngine.playTrack(first, inQueue: detail.tracks, startIndex: 0, sourceLabel: detail.title)
                                }
                            } label: {
                                Label("Play", systemImage: "play.fill")
                                    .font(.subheadline.bold())
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(Color(red: 0.55, green: 0.48, blue: 1.0))
                        }
                    }
                    .padding(.vertical, 8)
                }
                .listRowBackground(Color.clear)

                ForEach(Array(detail.tracks.enumerated()), id: \.offset) { idx, track in
                    HStack(spacing: 12) {
                        Text("\(idx + 1)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.white.opacity(0.5))
                            .frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(track.title).foregroundStyle(.white).lineLimit(1)
                            Text(track.artistDisplay).font(.caption).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                        }
                        Spacer()
                    }
                    .listRowBackground(Color.clear)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        container.audioEngine.playTrack(track, inQueue: detail.tracks, startIndex: idx, sourceLabel: detail.title)
                    }
                }
            } else {
                ProgressView().listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle(detail?.title ?? "Album")
        .task { detail = await container.ytmClient.fetchAlbum(albumId: albumId) }
    }
}

struct ArtistDetailView: View {
    let artistId: String
    @ObservedObject var container: CadenceContainer
    @State private var detail: ArtistDetail?

    var body: some View {
        ScrollView {
            if let detail {
                VStack(alignment: .leading, spacing: 18) {
                    HStack(spacing: 16) {
                        CadenceArtworkView(urlString: detail.thumbnailUrl, cornerRadius: 52)
                            .frame(width: 104, height: 104)
                        VStack(alignment: .leading, spacing: 6) {
                            Text(detail.name).font(.title.bold()).foregroundStyle(.white)
                            if let subs = detail.subscriberCount {
                                Text(subs).font(.caption).foregroundStyle(.white.opacity(0.65))
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)

                    ForEach(detail.sections) { section in
                        SectionRowView(section: section, container: container)
                    }
                }
                .padding(.bottom, 100)
            } else {
                ProgressView().frame(maxWidth: .infinity, minHeight: 240)
            }
        }
        .background(Color(red: 0.071, green: 0.071, blue: 0.086))
        .navigationTitle(detail?.name ?? "Artist")
        .task { detail = await container.ytmClient.fetchArtist(artistId: artistId) }
    }
}
