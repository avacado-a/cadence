import Foundation

struct AudioStreamFormat: Sendable {
    let itag: Int
    let url: String
    let mimeType: String
    let bitrate: Int
    let contentLength: Int64
    let sourceClient: String
    let userAgent: String
    let loudnessDb: Float?
}

struct ResolvedStream: Sendable {
    let videoId: String
    let audio: AudioStreamFormat
    let playbackTrackingUrl: String?
    let watchtimeTrackingUrl: String?
    let expiresAt: Date

    var isExpired: Bool {
        Date() >= expiresAt
    }
}

struct RemoteInnerTubeClient: Codable, Sendable, Equatable {
    let tag: String
    let clientName: String
    let clientVersion: String
    let userAgent: String
    let osName: String
    let osVersion: String
    let deviceModel: String
    let clientIdHeader: String
    let useAuth: Bool
}

struct RemoteResolverConfig: Codable, Sendable, Equatable {
    let clients: [RemoteInnerTubeClient]?
    let webViewOrder: String?
    let webViewUrlTemplate: String?
    let webViewTimeoutSec: Double?
    let webViewHookJs: String?
    let playbackMode: String?
    let nativeDeviceIds: [String]?
    let webViewPlayerUrlTemplate: String?
    let webViewPlayerCustomJs: String?
}

final class StreamResolver: @unchecked Sendable {
    private let session: URLSession
    private let authStore: AuthStore
    private let webViewResolver = WebViewStreamResolver()
    private var cache: [String: ResolvedStream] = [:]
    private var failedClientsByTrack: [String: Set<String>] = [:]
    private var remoteConfig: RemoteResolverConfig?
    private let lock = NSLock()
    var onDebugLog: ((_ level: String, _ category: String, _ message: String, _ meta: [String: String]) -> Void)?

    var currentRemoteConfig: RemoteResolverConfig? {
        lock.lock()
        defer { lock.unlock() }
        return remoteConfig
    }

    init(session: URLSession = .shared, authStore: AuthStore) {
        self.session = session
        self.authStore = authStore
    }

    func markClientFailed(videoId: String, client: String) {
        lock.lock()
        failedClientsByTrack[videoId, default: []].insert(client)
        cache.removeValue(forKey: videoId)
        lock.unlock()
    }

    func clearFailedClients(videoId: String) {
        lock.lock()
        failedClientsByTrack.removeValue(forKey: videoId)
        lock.unlock()
    }

    func clearAll() {
        lock.lock()
        cache.removeAll()
        failedClientsByTrack.removeAll()
        lock.unlock()
    }

    func fetchRemoteConfig() async {
        guard let url = URL(string: "https://cadence-connect.sidhparikh.workers.dev/resolver-config") else { return }
        var req = URLRequest(url: url)
        req.timeoutInterval = 5
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode) else {
            return
        }
        struct Wrapper: Codable { let config: RemoteResolverConfig? }
        guard let decoded = try? JSONDecoder().decode(Wrapper.self, from: data) else {
            return
        }
        lock.lock()
        let changed = (remoteConfig != decoded.config)
        remoteConfig = decoded.config
        if changed {
            cache.removeAll()
            failedClientsByTrack.removeAll()
        }
        lock.unlock()
    }

    func resolve(videoId: String, forceRefresh: BooleanLiteralType = false, isForeground: Bool = true) async -> ResolvedStream? {
        lock.lock()
        if !forceRefresh, let cached = cache[videoId], !cached.isExpired {
            lock.unlock()
            return cached
        }
        let failed = failedClientsByTrack[videoId] ?? []
        let cfg = remoteConfig
        lock.unlock()

        let auth = await authStore.session
        let isSignedIn = auth.isSignedIn

        let defaultClients: [RemoteInnerTubeClient] = [
            RemoteInnerTubeClient(tag: "IOS", clientName: "IOS", clientVersion: "20.10.4", userAgent: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X)", osName: "iPhone", osVersion: "18.2.1.22D72", deviceModel: "iPhone16,2", clientIdHeader: "5", useAuth: false),
            RemoteInnerTubeClient(tag: "ANDROID_VR", clientName: "ANDROID_VR", clientVersion: "1.60.19", userAgent: "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; Quest 3 Build/SQ3A.220605.009.A1) gzip", osName: "Android", osVersion: "12L", deviceModel: "Quest 3", clientIdHeader: "28", useAuth: false),
            RemoteInnerTubeClient(tag: "TVHTML5_SIMPLY_EMBEDDED_PLAYER", clientName: "TVHTML5_SIMPLY_EMBEDDED_PLAYER", clientVersion: "2.0", userAgent: "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version", osName: "SmartTV", osVersion: "1.0", deviceModel: "SmartTV", clientIdHeader: "85", useAuth: true),
            RemoteInnerTubeClient(tag: "TVHTML5", clientName: "TVHTML5", clientVersion: "7.20250101.00.00", userAgent: "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version", osName: "SmartTV", osVersion: "1.0", deviceModel: "SmartTV", clientIdHeader: "7", useAuth: true),
            RemoteInnerTubeClient(tag: "IOS_AUTH", clientName: "IOS", clientVersion: "20.10.4", userAgent: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X)", osName: "iPhone", osVersion: "18.2.1.22D72", deviceModel: "iPhone16,2", clientIdHeader: "5", useAuth: true),
        ]
        let clientsToTry = (cfg?.clients?.isEmpty == false) ? cfg!.clients! : defaultClients
        let webViewOrder = cfg?.webViewOrder ?? "after"

        if webViewOrder == "before", !failed.contains("WEBVIEW"),
           let webAudio = await webViewResolver.resolveAudio(
               videoId: videoId,
               isForeground: isForeground,
               urlTemplate: cfg?.webViewUrlTemplate,
               timeoutSec: cfg?.webViewTimeoutSec ?? 12.0,
               hookJsOverride: cfg?.webViewHookJs,
               onDebugLog: onDebugLog
           ) {
            let resolved = ResolvedStream(videoId: videoId, audio: webAudio, playbackTrackingUrl: nil, watchtimeTrackingUrl: nil, expiresAt: Date().addingTimeInterval(14400))
            lock.lock(); cache[videoId] = resolved; lock.unlock()
            return resolved
        }

        for c in clientsToTry {
            if failed.contains(c.tag) { continue }
            if c.useAuth && !isSignedIn { continue }
            if let resolved = await resolveViaInnerTube(
                videoId: videoId,
                tag: c.tag,
                clientName: c.clientName,
                clientVersion: c.clientVersion,
                userAgent: c.userAgent,
                osName: c.osName,
                osVersion: c.osVersion,
                deviceModel: c.deviceModel,
                clientIdHeader: c.clientIdHeader,
                useAuth: c.useAuth,
                auth: auth
            ) {
                lock.lock(); cache[videoId] = resolved; lock.unlock()
                return resolved
            }
        }

        if webViewOrder == "after", !failed.contains("WEBVIEW"),
           let webAudio = await webViewResolver.resolveAudio(
               videoId: videoId,
               isForeground: isForeground,
               urlTemplate: cfg?.webViewUrlTemplate,
               timeoutSec: cfg?.webViewTimeoutSec ?? 12.0,
               hookJsOverride: cfg?.webViewHookJs,
               onDebugLog: onDebugLog
           ) {
            let resolved = ResolvedStream(videoId: videoId, audio: webAudio, playbackTrackingUrl: nil, watchtimeTrackingUrl: nil, expiresAt: Date().addingTimeInterval(14400))
            lock.lock(); cache[videoId] = resolved; lock.unlock()
            return resolved
        }
        return nil
    }

    private func resolveViaInnerTube(
        videoId: String,
        tag: String,
        clientName: String,
        clientVersion: String,
        userAgent: String,
        osName: String,
        osVersion: String,
        deviceModel: String,
        clientIdHeader: String,
        useAuth: Bool,
        auth: AuthSession
    ) async -> ResolvedStream? {
        guard let url = URL(string: "https://www.youtube.com/youtubei/v1/player?prettyPrint=false") else { return nil }

        let body: [String: Any] = [
            "videoId": videoId,
            "contentCheckOk": true,
            "racyCheckOk": true,
            "playbackContext": [
                "contentPlaybackContext": [
                    "signatureTimestamp": 20779
                ]
            ],
            "context": [
                "client": [
                    "clientName": clientName,
                    "clientVersion": clientVersion,
                    "osName": osName,
                    "osVersion": osVersion,
                    "deviceModel": deviceModel,
                    "hl": "en",
                    "gl": "US",
                ]
            ],
        ]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return nil }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = bodyData
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(clientIdHeader, forHTTPHeaderField: "X-YouTube-Client-Name")
        req.setValue(clientVersion, forHTTPHeaderField: "X-YouTube-Client-Version")
        if useAuth && auth.isSignedIn {
            req.httpShouldHandleCookies = false
            req.setValue(auth.cookie, forHTTPHeaderField: "Cookie")
            req.setValue(
                AuthHashUtil.computeSapisidHash(sapisid: auth.sapisid, origin: "https://www.youtube.com"),
                forHTTPHeaderField: "Authorization"
            )
            req.setValue("https://www.youtube.com", forHTTPHeaderField: "Origin")
            req.setValue(auth.authUser.isEmpty ? "0" : auth.authUser, forHTTPHeaderField: "X-Goog-AuthUser")
        }

        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            let statusCode = (try? await session.data(for: req).1 as? HTTPURLResponse)?.statusCode ?? -1
            onDebugLog?("warn", "stream", "client_result", ["videoId": videoId, "tag": tag, "httpStatus": "\(statusCode)", "playabilityStatus": "HTTP_ERROR"])
            return nil
        }

        let playability = root["playabilityStatus"] as? [String: Any]
        let pStatus = playability?["status"] as? String ?? "UNKNOWN"
        let pReason = playability?["reason"] as? String ?? ""
        if pStatus != "OK" {
            onDebugLog?("warn", "stream", "client_result", ["videoId": videoId, "tag": tag, "httpStatus": "\(http.statusCode)", "playabilityStatus": pStatus, "reason": pReason])
            return nil
        }

        guard let streaming = root["streamingData"] as? [String: Any],
              let adaptive = streaming["adaptiveFormats"] as? [[String: Any]] else {
            onDebugLog?("warn", "stream", "client_result", ["videoId": videoId, "tag": tag, "httpStatus": "\(http.statusCode)", "playabilityStatus": pStatus, "reason": "no_adaptiveFormats"])
            return nil
        }
        let directCount = adaptive.filter { $0["url"] != nil }.count
        let cipherCount = adaptive.filter { $0["signatureCipher"] != nil || $0["cipher"] != nil }.count

        let loudnessDb = ((root["playerConfig"] as? [String: Any])?["audioConfig"] as? [String: Any])?["loudnessDb"] as? Float

        // Prefer AAC (mp4a) formats because AVAudioEngine/AVAudioFile decodes M4A natively on iOS & macOS
        let audioCandidates: [AudioStreamFormat] = adaptive.compactMap { fmt in
            guard let streamUrl = fmt["url"] as? String,
                  let mime = fmt["mimeType"] as? String,
                  mime.hasPrefix("audio/") else {
                return nil
            }
            let itag = fmt["itag"] as? Int ?? 0
            let bitrate = fmt["bitrate"] as? Int ?? 0
            let clen = Int64(fmt["contentLength"] as? String ?? "0") ?? 0
            return AudioStreamFormat(
                itag: itag,
                url: streamUrl,
                mimeType: mime,
                bitrate: bitrate,
                contentLength: clen,
                sourceClient: tag,
                userAgent: userAgent,
                loudnessDb: loudnessDb
            )
        }

        // Highest-bitrate AAC first, then any audio
        let bestAudio = audioCandidates
            .filter { $0.mimeType.contains("mp4a") }
            .max(by: { $0.bitrate < $1.bitrate })
            ?? audioCandidates.max(by: { $0.bitrate < $1.bitrate })

        onDebugLog?(
            bestAudio != nil ? "info" : "warn",
            "stream",
            "client_result",
            [
                "videoId": videoId,
                "tag": tag,
                "httpStatus": "\(http.statusCode)",
                "playabilityStatus": pStatus,
                "directCount": "\(directCount)",
                "cipherCount": "\(cipherCount)",
                "selectedItag": "\(bestAudio?.itag ?? 0)",
            ]
        )

        guard let chosen = bestAudio else { return nil }

        let tracking = root["playbackTracking"] as? [String: Any]
        let pbUrl = (tracking?["videostatsPlaybackUrl"] as? [String: Any])?["baseUrl"] as? String
        let wtUrl = (tracking?["videostatsWatchtimeUrl"] as? [String: Any])?["baseUrl"] as? String
        let expiresIn = Double(streaming["expiresInSeconds"] as? String ?? "18000") ?? 18000

        return ResolvedStream(
            videoId: videoId,
            audio: chosen,
            playbackTrackingUrl: pbUrl,
            watchtimeTrackingUrl: wtUrl,
            expiresAt: Date().addingTimeInterval(max(300, expiresIn - 300))
        )
    }
}
