import CryptoKit
import Foundation
#if os(macOS)
import AppKit
#endif

@MainActor
final class CadenceContainer: ObservableObject {
    let authStore: AuthStore
    let ytmClient: YtmClient
    let streamResolver: StreamResolver
    let lyricsSponsorClient: LyricsAndSponsorClient
    let connectClient: CadenceConnectClient
    let audioEngine: CadenceAudioEngine

    var hasPlayedColdStartIntro: Bool = false
    @Published var searchQuery: String = ""
    @Published var searchTrigger: Int = 0

    init() {
        let auth = AuthStore()
        let ytm = YtmClient(authStore: auth)
        let resolver = StreamResolver(authStore: auth)
        let lyricsSponsor = LyricsAndSponsorClient(ytmClient: ytm)
        let connect = CadenceConnectClient()
        let audio = CadenceAudioEngine(
            ytmClient: ytm,
            streamResolver: resolver,
            lyricsSponsorClient: lyricsSponsor,
            connectClient: connect
        )

        self.authStore = auth
        self.ytmClient = ytm
        self.streamResolver = resolver
        self.lyricsSponsorClient = lyricsSponsor
        self.connectClient = connect
        self.audioEngine = audio

        resolver.onDebugLog = { [weak connect] level, category, message, meta in
            Task { @MainActor in
                connect?.sendDebugLog(level: level, category: category, message: message, meta: meta)
            }
        }
        Task {
            await resolver.fetchRemoteConfig()
        }
        startRemoteActionPolling()

        if audioEngine.settings.connectRelayUrl == "wss://cadence-connect.workers.dev" ||
            audioEngine.settings.connectRelayUrl.hasPrefix("https://") {
            audioEngine.settings.connectRelayUrl = "wss://cadence-connect.sidhparikh.workers.dev"
            audioEngine.saveSettings()
        }

        if audioEngine.settings.deviceName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            audioEngine.settings.deviceName = CadenceConnectClient.defaultLocalDeviceName()
            audioEngine.saveSettings()
        }

        connect.sendDebugLog(
            level: "info",
            category: "lifecycle",
            message: "app_started",
            meta: [
                "signedIn": "\(auth.session.isSignedIn)",
                "hasConnectKey": "\(!effectiveConnectAccountKey().isEmpty)",
            ]
        )

        Task { @MainActor in
            if self.authStore.session.isSignedIn {
                _ = await self.authStore.syncFromWebKitCookies(force: true)
                await self.ytmClient.fetchAccountInfo()
            }
            self.syncConnectIfSignedIn()
            self.connectClient.sendDebugLog(
                level: "info",
                category: "lifecycle",
                message: "account_sync_done",
                meta: [
                    "signedIn": "\(self.authStore.session.isSignedIn)",
                    "hasConnectKey": "\(!self.effectiveConnectAccountKey().isEmpty)",
                ]
            )
        }
    }

    func effectiveConnectAccountKey() -> String {
        let overrideCode = audioEngine.settings.connectRoomOverride.trimmingCharacters(in: .whitespacesAndNewlines)
        if !overrideCode.isEmpty {
            let digest = SHA256.hash(data: Data(overrideCode.lowercased().utf8))
            return digest.map { String(format: "%02x", $0) }.joined().prefix(32).description
        }
        return authStore.session.connectAccountKey
    }

    func syncConnectIfSignedIn() {
        let key = effectiveConnectAccountKey()
        if !key.isEmpty {
            connectClient.connect(
                relayBaseUrl: audioEngine.settings.connectRelayUrl,
                accountKey: key,
                customDeviceName: audioEngine.settings.deviceName
            )
        } else {
            connectClient.disconnect()
        }
    }

    func refreshAccountAndReconnect() {
        Task { @MainActor in
            if authStore.session.isSignedIn {
                await ytmClient.fetchAccountInfo()
            }
            syncConnectIfSignedIn()
        }
    }

    private func startRemoteActionPolling() {
        let key = "cadence_last_remote_action_id"
        if UserDefaults.standard.object(forKey: key) == nil {
            UserDefaults.standard.set(Int64(Date().timeIntervalSince1970 * 1000), forKey: key)
        }
        Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard let self else { return }
                await self.pollRemoteActionOnce()
            }
        }
    }

    private func pollRemoteActionOnce() async {
        guard let url = URL(string: "https://cadence-connect.sidhparikh.workers.dev/remote-action") else { return }
        var req = URLRequest(url: url)
        req.timeoutInterval = 5
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200..<300).contains(http.statusCode),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let action = root["action"] as? [String: Any],
              let actionId = action["id"] as? Int64,
              let kind = action["action"] as? String else {
            return
        }

        let key = "cadence_last_remote_action_id"
        let lastId = Int64(UserDefaults.standard.integer(forKey: key))
        let storedLastId = (UserDefaults.standard.object(forKey: key) as? NSNumber)?.int64Value ?? lastId
        guard actionId > storedLastId else { return }
        UserDefaults.standard.set(actionId, forKey: key)

        guard let targetId = action["targetDeviceId"] as? String,
              !targetId.isEmpty,
              targetId == connectClient.deviceId else {
            return
        }

        switch kind {
        case "reload_config":
            await streamResolver.fetchRemoteConfig()
            connectClient.sendDebugLog(level: "info", category: "remote_action", message: "remote_action_done", meta: ["action": "reload_config"])
        case "test_play":
            let videoId = (action["videoId"] as? String) ?? "1k8craCGpgs"
            let title = (action["title"] as? String) ?? "Remote Test"
            let muted = (action["muted"] as? Bool) ?? true
            await audioEngine.runRemoteTest(videoId: videoId, title: title, muted: muted)
        case "relaunch":
            #if os(macOS)
            connectClient.sendDebugLog(level: "info", category: "remote_action", message: "remote_relaunch", meta: [:])
            let bundlePath = Bundle.main.bundlePath
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/open")
            p.arguments = ["-n", bundlePath]
            try? p.run()
            try? await Task.sleep(nanoseconds: 500_000_000)
            NSApp.terminate(nil)
            #endif
        case "update_app":
            #if os(macOS)
            let urlStr = (action["url"] as? String) ?? "https://cadence-connect.sidhparikh.workers.dev/app-update"
            guard let dlUrl = URL(string: urlStr) else { return }
            connectClient.sendDebugLog(level: "info", category: "remote_action", message: "remote_update_started", meta: ["url": urlStr])
            do {
                let (tmpFile, resp) = try await URLSession.shared.download(from: dlUrl)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? -1
                let zipPath = "/tmp/cadence-remote-update.zip"
                try? FileManager.default.removeItem(atPath: zipPath)
                try FileManager.default.moveItem(at: tmpFile, to: URL(fileURLWithPath: zipPath))
                let attrs = try FileManager.default.attributesOfItem(atPath: zipPath)
                let size = (attrs[.size] as? NSNumber)?.intValue ?? 0
                guard (200..<300).contains(code), size > 500_000 else {
                    connectClient.sendDebugLog(level: "error", category: "remote_action", message: "remote_update_failed", meta: ["httpStatus": "\(code)", "bytes": "\(size)"])
                    return
                }
                let targetApp = Bundle.main.bundlePath
                let pid = ProcessInfo.processInfo.processIdentifier
                let script = """
                for _ in {1..20}; do
                  if ! kill -0 \(pid) 2>/dev/null; then break; fi
                  sleep 0.25
                done
                rm -rf /tmp/cadence-remote-stage && mkdir -p /tmp/cadence-remote-stage
                ditto -xk "\(zipPath)" /tmp/cadence-remote-stage
                NEW_APP=$(find /tmp/cadence-remote-stage -maxdepth 3 -name "Cadence.app" -print -quit)
                if [ -d "$NEW_APP" ]; then
                  xattr -dr com.apple.quarantine "$NEW_APP" 2>/dev/null || true
                  rm -rf "\(targetApp)"
                  cp -R "$NEW_APP" "\(targetApp)"
                  xattr -dr com.apple.quarantine "\(targetApp)" 2>/dev/null || true
                  open "\(targetApp)"
                fi
                """
                let p = Process()
                p.executableURL = URL(fileURLWithPath: "/bin/bash")
                p.arguments = ["-c", script]
                try p.run()
                connectClient.sendDebugLog(level: "info", category: "remote_action", message: "remote_update_installing", meta: ["target": targetApp, "bytes": "\(size)"])
                try? await Task.sleep(nanoseconds: 500_000_000)
                NSApp.terminate(nil)
            } catch {
                connectClient.sendDebugLog(level: "error", category: "remote_action", message: "remote_update_failed", meta: ["error": error.localizedDescription])
            }
            #endif
        default:
            break
        }
    }
}
