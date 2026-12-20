import Foundation

private typealias JsonDict = [String: Any]

final class YtmClient: @unchecked Sendable {
    private let session: URLSession
    private let authStore: AuthStore

    init(session: URLSession = .shared, authStore: AuthStore) {
        self.session = session
        self.authStore = authStore
    }

    // MARK: - Public API

    func fetchHome(ctoken: String? = nil, params: String? = nil) async -> HomeFeed {
        var extra: JsonDict = ["browseId": "FEmusic_home"]
        if let params, !params.isEmpty { extra["params"] = params }
        guard let root = await postInnerTube(endpoint: "browse", extra: extra, ctoken: ctoken) else {
            return HomeFeed(sections: [], chips: [], continuation: nil)
        }
        let sections = parseHomeSections(root)
        let chips = parseChips(root)
        let nextCont = findContinuation(root)
        return HomeFeed(sections: sections, chips: chips, continuation: nextCont)
    }

    func fetchExplore() async -> HomeFeed {
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": "FEmusic_explore"]) else {
            return HomeFeed(sections: [], chips: [], continuation: nil)
        }
        return HomeFeed(sections: parseHomeSections(root), chips: [], continuation: nil)
    }

    func search(query: String, filter: SearchFilter = .all) async -> SearchResults {
        if filter == .all {
            async let allTask = postInnerTube(endpoint: "search", extra: ["query": query])
            async let songsTask = postInnerTube(
                endpoint: "search",
                extra: ["query": query, "params": SearchFilter.songs.params ?? ""]
            )
            let (allRoot, songsRoot) = await (allTask, songsTask)
            var sections = allRoot.map(parseSearchSections) ?? []
            if let songsRoot {
                let extraSongs = parseSearchSections(songsRoot).flatMap(\.items)
                if !extraSongs.isEmpty {
                    if let idx = sections.firstIndex(where: { $0.title.localizedCaseInsensitiveContains("song") }) {
                        var seen = Set(sections[idx].items.map(\.id))
                        var merged = sections[idx].items
                        for item in extraSongs where seen.insert(item.id).inserted {
                            merged.append(item)
                        }
                        sections[idx] = BrowseSection(title: sections[idx].title, items: merged)
                    } else {
                        let insertIdx = sections.first?.title == "Top Result" ? 1 : 0
                        sections.insert(BrowseSection(title: "Songs", items: extraSongs), at: insertIdx)
                    }
                }
            }
            return SearchResults(sections: sections)
        } else {
            var extra: JsonDict = ["query": query]
            if let params = filter.params { extra["params"] = params }
            guard let root = await postInnerTube(endpoint: "search", extra: extra) else {
                return SearchResults(sections: [])
            }
            return SearchResults(sections: parseSearchSections(root))
        }
    }

    func fetchSearchSuggestions(query: String) async -> [String] {
        guard !query.trimmingCharacters(in: .whitespaces).isEmpty,
              let root = await postInnerTube(endpoint: "music/get_search_suggestions", extra: ["input": query]) else {
            return []
        }
        var results: [String] = []
        collectStrings(in: root, key: "searchSuggestionRenderer", into: &results)
        return Array(NSOrderedSet(array: results)) as? [String] ?? results
    }

    func fetchUpNext(videoId: String, playlistId: String? = nil, continuation: String? = nil) async -> UpNextResult {
        var extra: JsonDict = [
            "videoId": videoId,
            "isAudioOnly": true,
            "enablePersistentPlaylistPanel": true,
        ]
        if let playlistId, !playlistId.isEmpty {
            extra["playlistId"] = playlistId
        } else {
            extra["playlistId"] = "RDAMVM\(videoId)"
        }
        if let continuation, !continuation.isEmpty {
            extra["continuation"] = continuation
        }
        guard let root = await postInnerTube(endpoint: "next", extra: extra) else {
            return UpNextResult(tracks: [], relatedBrowseId: nil)
        }
        let tracks = parseUpNextTracks(root)
        let relatedId = findRelatedBrowseId(root)
        var automixId: String? = nil
        walkDict(root) { dict in
            if automixId == nil,
               let preview = dict["automixPreviewVideoRenderer"] as? JsonDict,
               let content = preview["content"] as? JsonDict,
               let video = content["automixPlaylistVideoRenderer"] as? JsonDict,
               let nav = video["navigationEndpoint"] as? JsonDict,
               let watch = nav["watchPlaylistEndpoint"] as? JsonDict,
               let pid = watch["playlistId"] as? String, !pid.isEmpty {
                automixId = pid
            }
        }
        let nextToken = findContinuation(root)
        return UpNextResult(tracks: tracks, relatedBrowseId: relatedId, automixPlaylistId: automixId, continuation: nextToken)
    }

    func fetchRelated(browseId: String) async -> [Track] {
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": browseId]) else {
            return []
        }
        return parseHomeSections(root).flatMap { sec in
            sec.items.compactMap { item in
                if case .song(let t) = item { return t }
                if case .video(let t) = item { return t }
                return nil
            }
        }
    }

    func fetchPlaylist(playlistId: String) async -> PlaylistDetail? {
        let normalized = playlistId.hasPrefix("VL") ? playlistId : "VL\(playlistId)"
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": normalized]) else {
            return nil
        }
        let header = findHeader(root)
        let title = extractText(header?["title"]) ?? "Playlist"
        let subtitle = extractText(header?["subtitle"]) ?? ""
        let thumb = extractThumbnail(header)
        let tracks = parseTrackList(root)
        return PlaylistDetail(id: playlistId, title: title, subtitle: subtitle, thumbnailUrl: thumb, tracks: tracks)
    }

    func fetchAlbum(albumId: String) async -> AlbumDetail? {
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": albumId]) else {
            return nil
        }
        let header = findHeader(root)
        let title = extractText(header?["title"]) ?? "Album"
        let subtitle = extractText(header?["subtitle"]) ?? ""
        let thumb = extractThumbnail(header)
        let tracks = parseTrackList(root).map { t in
            var copy = t
            if copy.thumbnailUrl == nil { copy.thumbnailUrl = thumb }
            if copy.album == nil { copy.album = title }
            return copy
        }
        return AlbumDetail(id: albumId, title: title, artist: subtitle, year: nil, thumbnailUrl: thumb, tracks: tracks)
    }

    func fetchArtist(artistId: String) async -> ArtistDetail? {
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": artistId]) else {
            return nil
        }
        let header = findHeader(root)
        let name = extractText(header?["title"]) ?? "Artist"
        let desc = extractText(header?["description"])
        let subs = extractText(header?["subscriptionButton"] as? JsonDict)
        let thumb = extractThumbnail(header)
        let sections = parseHomeSections(root)
        let topSongs = sections.first(where: { $0.title.localizedCaseInsensitiveContains("song") })?.items.compactMap { item -> Track? in
            if case .song(let t) = item { return t }
            return nil
        } ?? []
        return ArtistDetail(id: artistId, name: name, description: desc, subscriberCount: subs, thumbnailUrl: thumb, topSongs: topSongs, sections: sections)
    }

    func fetchLibrary(browseId: String = "FEmusic_liked_playlists") async -> [BrowseItem] {
        guard let root = await postInnerTube(endpoint: "browse", extra: ["browseId": browseId]) else {
            return []
        }
        return parseHomeSections(root).flatMap(\.items)
    }

    func setLikeStatus(videoId: String, status: LikeStatus) async -> Bool {
        let endpoint: String
        switch status {
        case .like: endpoint = "like/like"
        case .dislike: endpoint = "like/dislike"
        case .indifferent: endpoint = "like/removelike"
        }
        let res = await postInnerTube(endpoint: endpoint, extra: ["target": ["videoId": videoId]])
        return res != nil
    }

    func fetchYtmLyrics(videoId: String) async -> String? {
        guard let nextRoot = await postInnerTube(endpoint: "next", extra: ["videoId": videoId]),
              let browseId = findLyricsBrowseId(nextRoot),
              let lyricsRoot = await postInnerTube(endpoint: "browse", extra: ["browseId": browseId]) else {
            return nil
        }
        var found: String?
        walkDict(lyricsRoot) { dict in
            if found == nil, let desc = dict["description"] as? JsonDict, let text = extractText(desc), !text.isEmpty {
                found = text
            }
        }
        return found
    }

    func fetchAccountInfo() async {
        guard let root = await postInnerTube(endpoint: "account/account_menu", extra: [:]) else { return }
        var name = ""
        var email = ""
        var handle = ""
        var avatar = ""
        walkDict(root) { dict in
            if dict["accountName"] != nil, let text = extractText(dict["accountName"]), !text.isEmpty {
                name = text
            }
            if dict["email"] != nil, let text = extractText(dict["email"]), !text.isEmpty {
                email = text
            }
            if dict["channelHandle"] != nil, let text = extractText(dict["channelHandle"]), !text.isEmpty {
                handle = text
            }
            if email.isEmpty,
               (dict["accountItemRenderer"] != nil || dict["activeAccountHeaderRenderer"] != nil),
               let sub = extractText(dict["accountByline"]) ?? extractText(dict["secondaryText"]) {
                if sub.contains("@") && !sub.hasPrefix("@") {
                    email = sub
                } else if sub.hasPrefix("@") && handle.isEmpty {
                    handle = sub
                }
            }
            if let photo = dict["accountPhoto"] as? JsonDict {
                avatar = extractThumbnail(photo) ?? avatar
            }
        }
        if !name.isEmpty || !email.isEmpty || !handle.isEmpty {
            await authStore.updateAccountInfo(name: name, email: email, handle: handle, avatarUrl: avatar)
        }
    }

    func pingTrackingUrl(_ rawUrl: String, cpn: String? = nil, extraParams: [String: String] = [:]) async {
        let normalized = rawUrl.replacingOccurrences(of: "https://s.youtube.com", with: "https://music.youtube.com")
        guard var comps = URLComponents(string: normalized) else { return }
        let effectiveCpn = (cpn?.isEmpty == false) ? cpn! : Self.randomCpn()
        var items = comps.queryItems ?? []
        func setParam(_ name: String, _ value: String) {
            if let idx = items.firstIndex(where: { $0.name == name }) {
                items[idx] = URLQueryItem(name: name, value: value)
            } else {
                items.append(URLQueryItem(name: name, value: value))
            }
        }
        setParam("ver", "2")
        setParam("c", "WEB_REMIX")
        setParam("cver", "1.20250101.01.00")
        setParam("cpn", effectiveCpn)
        setParam("muted", "0")
        setParam("volume", "100")
        setParam("lact", "1000")
        for (k, v) in extraParams {
            setParam(k, v)
        }
        comps.queryItems = items
        guard let url = comps.url else { return }

        let auth = await authStore.session
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.httpShouldHandleCookies = false
        req.setValue("https://music.youtube.com", forHTTPHeaderField: "Origin")
        req.setValue("https://music.youtube.com", forHTTPHeaderField: "X-Origin")
        req.setValue("https://music.youtube.com/", forHTTPHeaderField: "Referer")
        if !auth.visitorData.isEmpty {
            req.setValue(auth.visitorData, forHTTPHeaderField: "X-Goog-Visitor-Id")
        }
        if auth.isSignedIn {
            req.setValue(auth.cookie, forHTTPHeaderField: "Cookie")
            req.setValue(AuthHashUtil.computeSapisidHash(sapisid: auth.sapisid), forHTTPHeaderField: "Authorization")
            req.setValue(auth.authUser.isEmpty ? "0" : auth.authUser, forHTTPHeaderField: "X-Goog-AuthUser")
        }
        _ = try? await session.data(for: req)
    }

    // MARK: - InnerTube Transport

    private static func isResponseLoggedOut(_ root: JsonDict) -> Bool {
        guard let ctx = root["responseContext"] as? JsonDict,
              let services = ctx["serviceTrackingParams"] as? [JsonDict] else {
            return false
        }
        for svc in services {
            guard let params = svc["params"] as? [JsonDict] else { continue }
            for param in params {
                if (param["key"] as? String) == "logged_in" {
                    return (param["value"] as? String) == "0"
                }
            }
        }
        return false
    }

    private func postInnerTube(endpoint: String, extra: JsonDict, ctoken: String? = nil, allowAuthRetry: Bool = true) async -> JsonDict? {
        if await authStore.session.isSignedIn {
            _ = await authStore.syncFromWebKitCookies(force: false)
        }
        let auth = await authStore.session
        let lang = Locale.current.language.languageCode?.identifier ?? "en"
        let region = Locale.current.region?.identifier ?? "US"

        var clientObj: JsonDict = [
            "clientName": "WEB_REMIX",
            "clientVersion": "1.20250101.01.00",
            "hl": lang,
            "gl": region,
        ]
        if !auth.visitorData.isEmpty {
            clientObj["visitorData"] = auth.visitorData
        }

        var body: JsonDict = [
            "context": [
                "client": clientObj,
                "user": ["lockedSafetyMode": false],
            ]
        ]
        for (k, v) in extra { body[k] = v }

        var urlStr = "https://music.youtube.com/youtubei/v1/\(endpoint)?prettyPrint=false"
        if let ctoken, !ctoken.isEmpty {
            urlStr += "&ctoken=\(ctoken)&continuation=\(ctoken)"
        }
        guard let url = URL(string: urlStr),
              let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            return nil
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpShouldHandleCookies = false
        req.httpBody = bodyData
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("https://music.youtube.com", forHTTPHeaderField: "Origin")
        req.setValue("https://music.youtube.com", forHTTPHeaderField: "X-Origin")
        req.setValue("https://music.youtube.com/", forHTTPHeaderField: "Referer")
        req.setValue("67", forHTTPHeaderField: "X-YouTube-Client-Name")
        req.setValue("1.20250101.01.00", forHTTPHeaderField: "X-YouTube-Client-Version")
        req.setValue(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            forHTTPHeaderField: "User-Agent"
        )
        if !auth.visitorData.isEmpty {
            req.setValue(auth.visitorData, forHTTPHeaderField: "X-Goog-Visitor-Id")
        }
        if auth.isSignedIn {
            req.setValue(auth.cookie, forHTTPHeaderField: "Cookie")
            req.setValue(AuthHashUtil.computeSapisidHash(sapisid: auth.sapisid), forHTTPHeaderField: "Authorization")
            req.setValue(auth.authUser.isEmpty ? "0" : auth.authUser, forHTTPHeaderField: "X-Goog-AuthUser")
        }

        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode),
              let parsed = try? JSONSerialization.jsonObject(with: data) as? JsonDict else {
            return nil
        }

        if let respCtx = parsed["responseContext"] as? JsonDict,
           let visitor = respCtx["visitorData"] as? String,
           !visitor.isEmpty {
            await authStore.updateVisitorData(visitor)
        }
        if auth.isSignedIn && Self.isResponseLoggedOut(parsed) {
            if allowAuthRetry {
                _ = await authStore.refreshCookiesViaHiddenWebView()
                return await postInnerTube(endpoint: endpoint, extra: extra, ctoken: ctoken, allowAuthRetry: false)
            } else {
                await authStore.markNeedsReauth()
            }
        }
        return parsed
    }

    // MARK: - Parsers

    private func parseHomeSections(_ root: JsonDict) -> [BrowseSection] {
        var sections: [BrowseSection] = []
        walkDict(root) { dict in
            if let carousel = dict["musicCarouselShelfRenderer"] as? JsonDict {
                let headerRenderer = (carousel["header"] as? JsonDict)?["musicCarouselShelfBasicHeaderRenderer"] as? JsonDict
                let title = extractText(headerRenderer?["title"]) ?? "Recommended"
                let contents = carousel["contents"] as? [JsonDict] ?? []
                let items = contents.compactMap(parseShelfItem)
                if !items.isEmpty { sections.append(BrowseSection(title: title, items: items)) }
            } else if let shelf = dict["musicShelfRenderer"] as? JsonDict {
                let title = extractText(shelf["title"]) ?? "Tracks"
                let contents = shelf["contents"] as? [JsonDict] ?? []
                let items = contents.compactMap(parseShelfItem)
                if !items.isEmpty { sections.append(BrowseSection(title: title, items: items)) }
            } else if let grid = dict["gridRenderer"] as? JsonDict {
                let gridHeader = (grid["header"] as? JsonDict)?["gridHeaderRenderer"] as? JsonDict
                let title = extractText(gridHeader?["title"]) ?? "Library"
                let items = (grid["items"] as? [JsonDict] ?? []).compactMap(parseShelfItem)
                if !items.isEmpty { sections.append(BrowseSection(title: title, items: items)) }
            }
        }
        return sections
    }

    private func parseSearchSections(_ root: JsonDict) -> [BrowseSection] {
        var sections: [BrowseSection] = []
        var ungrouped: [BrowseItem] = []

        walkDict(root) { dict in
            if let shelf = dict["musicShelfRenderer"] as? JsonDict {
                let title = extractText(shelf["title"]) ?? "Results"
                let items = (shelf["contents"] as? [JsonDict] ?? []).compactMap(parseShelfItem)
                if !items.isEmpty { sections.append(BrowseSection(title: title, items: items)) }
            } else if let card = dict["musicCardShelfRenderer"] as? JsonDict {
                if let item = parseCardShelf(card) {
                    sections.insert(BrowseSection(title: "Top Result", items: [item]), at: 0)
                }
                if let contents = card["contents"] as? [JsonDict] {
                    for entry in contents {
                        if let parsed = parseShelfItem(entry) {
                            ungrouped.append(parsed)
                        }
                    }
                }
            } else if let itemSection = dict["itemSectionRenderer"] as? JsonDict,
                      let contents = itemSection["contents"] as? [JsonDict] {
                for entry in contents {
                    if let parsed = parseShelfItem(entry) {
                        ungrouped.append(parsed)
                    }
                }
            }
        }

        if !ungrouped.isEmpty {
            let topResultIds = Set(sections.first(where: { $0.title == "Top Result" })?.items.map(\.id) ?? [])
            var seen = Set<String>()
            var songs: [BrowseItem] = []
            var artists: [BrowseItem] = []
            var albums: [BrowseItem] = []
            var playlists: [BrowseItem] = []
            var videos: [BrowseItem] = []

            for item in ungrouped where seen.insert(item.id).inserted {
                switch item {
                case .song:
                    songs.append(item)
                case .artist:
                    if !topResultIds.contains(item.id) { artists.append(item) }
                case .album:
                    if !topResultIds.contains(item.id) { albums.append(item) }
                case .playlist:
                    if !topResultIds.contains(item.id) { playlists.append(item) }
                case .video:
                    videos.append(item)
                }
            }

            if !songs.isEmpty { sections.append(BrowseSection(title: "Songs", items: songs)) }
            if !artists.isEmpty { sections.append(BrowseSection(title: "Artists", items: artists)) }
            if !albums.isEmpty { sections.append(BrowseSection(title: "Albums", items: albums)) }
            if !playlists.isEmpty { sections.append(BrowseSection(title: "Playlists", items: playlists)) }
            if !videos.isEmpty { sections.append(BrowseSection(title: "Videos", items: videos)) }
        }

        return sections
    }

    private func parseChips(_ root: JsonDict) -> [MoodChip] {
        var chips: [MoodChip] = []
        walkDict(root) { dict in
            if let chip = dict["musicNavigationButtonRenderer"] as? JsonDict,
               let title = extractText(chip["buttonText"]),
               let browse = (chip["clickCommand"] as? JsonDict)?["browseEndpoint"] as? JsonDict,
               let params = browse["params"] as? String {
                chips.append(MoodChip(title: title, params: params))
            } else if let chip = dict["chipCloudChipRenderer"] as? JsonDict,
                      let title = extractText(chip["text"]),
                      let browse = (chip["navigationEndpoint"] as? JsonDict)?["browseEndpoint"] as? JsonDict,
                      let params = browse["params"] as? String {
                chips.append(MoodChip(title: title, params: params))
            }
        }
        return chips
    }

    private func parseShelfItem(_ wrapper: JsonDict) -> BrowseItem? {
        if let twoRow = wrapper["musicTwoRowItemRenderer"] as? JsonDict {
            return parseTwoRow(twoRow)
        }
        if let resp = wrapper["musicResponsiveListItemRenderer"] as? JsonDict {
            return parseResponsiveListItem(resp)
        }
        return nil
    }

    private func parseTwoRow(_ d: JsonDict) -> BrowseItem? {
        let title = extractText(d["title"]) ?? returnNil()
        guard let title else { return nil }
        let subtitle = extractText(d["subtitle"]) ?? ""
        let thumb = extractThumbnail(d["thumbnailRenderer"])
        let nav = d["navigationEndpoint"] as? JsonDict
        if let watch = nav?["watchEndpoint"] as? JsonDict, let videoId = watch["videoId"] as? String {
            let track = Track(id: videoId, title: title, artists: [subtitle], thumbnailUrl: thumb)
            return .song(track)
        }
        if let browse = nav?["browseEndpoint"] as? JsonDict, let browseId = browse["browseId"] as? String {
            if browseId.hasPrefix("MPREb_") || browseId.hasPrefix("OLAK") {
                return .album(id: browseId, title: title, subtitle: subtitle, thumbnailUrl: thumb)
            }
            if browseId.hasPrefix("UC") {
                return .artist(id: browseId, name: title, subtitle: subtitle, thumbnailUrl: thumb)
            }
            return .playlist(id: browseId, title: title, subtitle: subtitle, thumbnailUrl: thumb)
        }
        return nil
    }

    private func parseResponsiveListItem(_ d: JsonDict) -> BrowseItem? {
        let cols = d["flexColumns"] as? [JsonDict] ?? []
        let title = cols.first.flatMap { extractFlexColumnText($0) }
        guard let title, !title.isEmpty else { return nil }
        let subText = cols.dropFirst().first.flatMap { extractFlexColumnText($0) } ?? ""
        let thumb = extractThumbnail(d["thumbnail"])
        let nav = d["navigationEndpoint"] as? JsonDict

        if let browse = nav?["browseEndpoint"] as? JsonDict, let browseId = browse["browseId"] as? String {
            if browseId.hasPrefix("MPREb_") || browseId.hasPrefix("OLAK") {
                return .album(id: browseId, title: title, subtitle: subText, thumbnailUrl: thumb)
            }
            if browseId.hasPrefix("UC") {
                return .artist(id: browseId, name: title, subtitle: subText, thumbnailUrl: thumb)
            }
            return .playlist(id: browseId, title: title, subtitle: subText, thumbnailUrl: thumb)
        }

        let isVideoItem = subText.localizedCaseInsensitiveContains("video •") ||
            subText.lowercased().hasPrefix("video")

        if let watch = ((d["overlay"] as? JsonDict)?["musicItemThumbnailOverlayRenderer"] as? JsonDict)?["content"] as? JsonDict,
           let playBtn = watch["musicPlayButtonRenderer"] as? JsonDict,
           let ep = (playBtn["playNavigationEndpoint"] as? JsonDict)?["watchEndpoint"] as? JsonDict,
           let videoId = ep["videoId"] as? String {
            let (artists, artistIds) = extractArtists(cols: cols)
            let track = Track(
                id: videoId,
                title: title,
                artists: artists.isEmpty ? [subText] : artists,
                artistIds: artistIds,
                thumbnailUrl: thumb,
                isVideo: isVideoItem
            )
            return isVideoItem ? .video(track) : .song(track)
        }

        if let videoId = (d["playlistItemData"] as? JsonDict)?["videoId"] as? String {
            let (artists, artistIds) = extractArtists(cols: cols)
            let track = Track(
                id: videoId,
                title: title,
                artists: artists.isEmpty ? [subText] : artists,
                artistIds: artistIds,
                thumbnailUrl: thumb,
                isVideo: isVideoItem
            )
            return isVideoItem ? .video(track) : .song(track)
        }
        return nil
    }

    private func parseCardShelf(_ d: JsonDict) -> BrowseItem? {
        guard let title = extractText(d["title"]) else { return nil }
        let subtitle = extractText(d["subtitle"]) ?? ""
        let thumb = extractThumbnail(d["thumbnail"])
        let onTap = d["onTap"] as? JsonDict
        if let watch = onTap?["watchEndpoint"] as? JsonDict, let videoId = watch["videoId"] as? String {
            return .song(Track(id: videoId, title: title, artists: [subtitle], thumbnailUrl: thumb))
        }
        if let browse = onTap?["browseEndpoint"] as? JsonDict, let browseId = browse["browseId"] as? String {
            if browseId.hasPrefix("UC") {
                return .artist(id: browseId, name: title, subtitle: subtitle, thumbnailUrl: thumb)
            }
            return .album(id: browseId, title: title, subtitle: subtitle, thumbnailUrl: thumb)
        }
        return nil
    }

    private func parseUpNextTracks(_ root: JsonDict) -> [Track] {
        var tracks: [Track] = []
        walkDict(root) { dict in
            if let item = dict["playlistPanelVideoRenderer"] as? JsonDict,
               let videoId = item["videoId"] as? String,
               let title = extractText(item["title"]) {
                let artist = extractText(item["longBylineText"]) ?? extractText(item["shortBylineText"]) ?? "Unknown"
                let thumb = extractThumbnail(item["thumbnail"])
                let durationStr = extractText(item["lengthText"]) ?? ""
                tracks.append(
                    Track(
                        id: videoId,
                        title: title,
                        artists: [artist.components(separatedBy: " • ").first ?? artist],
                        durationSeconds: parseDuration(durationStr),
                        thumbnailUrl: thumb
                    )
                )
            }
        }
        return tracks
    }

    private func parseTrackList(_ root: JsonDict) -> [Track] {
        var tracks: [Track] = []
        walkDict(root) { dict in
            if let resp = dict["musicResponsiveListItemRenderer"] as? JsonDict,
               case .song(let track) = parseResponsiveListItem(resp) {
                tracks.append(track)
            }
        }
        return tracks
    }

    private func findHeader(_ root: JsonDict) -> JsonDict? {
        let header = root["header"] as? JsonDict
        if let h = header?["musicDetailHeaderRenderer"] as? JsonDict { return h }
        if let h = header?["musicImmersiveHeaderRenderer"] as? JsonDict { return h }
        var responsive: JsonDict?
        walkDict(root) { dict in
            if responsive == nil, let r = dict["musicResponsiveHeaderRenderer"] as? JsonDict {
                responsive = r
            }
        }
        return responsive
    }

    private func findContinuation(_ root: JsonDict) -> String? {
        var token: String?
        walkDict(root) { dict in
            if token == nil,
               let next = dict["nextContinuationData"] as? JsonDict,
               let c = next["continuation"] as? String {
                token = c
            }
        }
        return token
    }

    private func findRelatedBrowseId(_ root: JsonDict) -> String? {
        var result: String?
        walkDict(root) { dict in
            if result == nil,
               let tab = dict["tabRenderer"] as? JsonDict,
               let title = tab["title"] as? String,
               title.localizedCaseInsensitiveContains("related"),
               let browse = (tab["endpoint"] as? JsonDict)?["browseEndpoint"] as? JsonDict,
               let id = browse["browseId"] as? String {
                result = id
            }
        }
        return result
    }

    private func findLyricsBrowseId(_ root: JsonDict) -> String? {
        var result: String?
        walkDict(root) { dict in
            if result == nil,
               let tab = dict["tabRenderer"] as? JsonDict,
               let title = tab["title"] as? String,
               title.localizedCaseInsensitiveContains("lyrics"),
               let browse = (tab["endpoint"] as? JsonDict)?["browseEndpoint"] as? JsonDict,
               let id = browse["browseId"] as? String {
                result = id
            }
        }
        return result
    }

    // MARK: - Helpers

    private func walkDict(_ any: Any, visitor: (JsonDict) -> Void) {
        if let dict = any as? JsonDict {
            visitor(dict)
            for (_, v) in dict {
                walkDict(v, visitor: visitor)
            }
        } else if let arr = any as? [Any] {
            for item in arr {
                walkDict(item, visitor: visitor)
            }
        }
    }

    private func extractText(_ any: Any?) -> String? {
        guard let dict = any as? JsonDict else { return nil }
        if let simple = dict["simpleText"] as? String { return simple }
        if let runs = dict["runs"] as? [JsonDict] {
            let joined = runs.compactMap { $0["text"] as? String }.joined()
            return joined.isEmpty ? nil : joined
        }
        return nil
    }

    private func extractFlexColumnText(_ col: JsonDict) -> String? {
        let renderer = col["musicResponsiveListItemFlexColumnRenderer"] as? JsonDict
        return extractText(renderer?["text"])
    }

    private func extractArtists(cols: [JsonDict]) -> ([String], [String]) {
        guard cols.count > 1,
              let renderer = cols[1]["musicResponsiveListItemFlexColumnRenderer"] as? JsonDict,
              let text = renderer["text"] as? JsonDict,
              let runs = text["runs"] as? [JsonDict] else {
            return ([], [])
        }
        var names: [String] = []
        var ids: [String] = []
        for run in runs {
            guard let t = run["text"] as? String else { continue }
            if let browse = (run["navigationEndpoint"] as? JsonDict)?["browseEndpoint"] as? JsonDict,
               let id = browse["browseId"] as? String,
               id.hasPrefix("UC") {
                names.append(t)
                ids.append(id)
            }
        }
        return (names, ids)
    }

    private func extractThumbnail(_ any: Any?) -> String? {
        var bestUrl: String?
        var bestWidth = -1
        if let any {
            walkDict(any) { dict in
                if let thumbs = dict["thumbnails"] as? [JsonDict] {
                    for t in thumbs {
                        if let u = t["url"] as? String {
                            let w = t["width"] as? Int ?? 0
                            if w >= bestWidth {
                                bestWidth = w
                                bestUrl = u.hasPrefix("//") ? "https:\(u)" : u
                            }
                        }
                    }
                }
            }
        }
        return bestUrl
    }

    private func collectStrings(in any: Any, key: String, into out: inout [String]) {
        walkDict(any) { dict in
            if let r = dict[key] as? JsonDict, let t = extractText(r["suggestion"]) {
                out.append(t)
            }
        }
    }

    private func parseDuration(_ str: String) -> Int {
        let parts = str.split(separator: ":").compactMap { Int($0) }
        switch parts.count {
        case 2: return parts[0] * 60 + parts[1]
        case 3: return parts[0] * 3600 + parts[1] * 60 + parts[2]
        default: return 0
        }
    }

    private func returnNil() -> String? { nil }

    static func randomCpn() -> String {
        let chars = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_")
        return String((0..<16).map { _ in chars.randomElement()! })
    }
}
