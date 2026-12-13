import Foundation
#if os(iOS)
import UIKit
#endif

@MainActor
final class CadenceConnectClient: ObservableObject {
    @Published private(set) var devices: [ConnectDevice] = []
    @Published private(set) var isConnected: Bool = false
    @Published private(set) var lastError: String? = nil
    @Published private(set) var roomFingerprint: String = ""

    let deviceId: String
    var onReceiveHandoff: ((ConnectHandoffState) -> Void)?
    var onReceiveRemoteCommand: ((String, Int?) -> Void)?
    var onConnected: (() -> Void)?

    private var webSocket: URLSessionWebSocketTask?
    private var receiveTask: Task<Void, Never>?
    private var heartbeatTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var currentRelayUrl: String = ""
    private var currentAccountKey: String = ""
    private var currentDeviceName: String = ""
    private var shouldStayConnected: Bool = false
    private var reconnectAttempt: Int = 0
    private var isSocketHandshakeComplete: Bool = false
    private var pendingDebugLogs: [[String: Any]] = []

    init(deviceIdOverride: String? = nil) {
        if let override = deviceIdOverride, !override.isEmpty {
            deviceId = override
            return
        }
        let key = "cadence_connect_device_id"
        if let existing = UserDefaults.standard.string(forKey: key), !existing.isEmpty {
            deviceId = existing
        } else {
            let fresh = UUID().uuidString
            UserDefaults.standard.set(fresh, forKey: key)
            deviceId = fresh
        }
    }

    static func defaultLocalDeviceName() -> String {
        #if os(macOS)
        return Host.current().localizedName ?? "Mac"
        #else
        return UIDevice.current.name
        #endif
    }

    var localDeviceName: String {
        Self.defaultLocalDeviceName()
    }

    var platformTag: String {
        #if os(macOS)
        return "macos"
        #else
        return "ios"
        #endif
    }

    func connect(relayBaseUrl: String, accountKey: String, customDeviceName: String = "") {
        var trimmedBase = relayBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedBase.hasPrefix("https://") {
            trimmedBase = "wss://" + trimmedBase.dropFirst("https://".count)
        } else if trimmedBase.hasPrefix("http://") {
            trimmedBase = "ws://" + trimmedBase.dropFirst("http://".count)
        } else if !trimmedBase.isEmpty && !trimmedBase.contains("://") {
            trimmedBase = "wss://" + trimmedBase
        }
        guard !trimmedBase.isEmpty, accountKey.count >= 8 else {
            disconnect()
            return
        }

        let trimmedName = customDeviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = trimmedName.isEmpty ? localDeviceName : trimmedName

        if trimmedBase == currentRelayUrl,
           accountKey == currentAccountKey,
           name == currentDeviceName,
           webSocket != nil,
           isConnected {
            return
        }

        closeSocketOnly()
        shouldStayConnected = true
        currentRelayUrl = trimmedBase
        currentAccountKey = accountKey
        currentDeviceName = name
        roomFingerprint = String(accountKey.prefix(8))
        lastError = nil
        reconnectAttempt = 0

        openSocket()
    }

    func disconnect() {
        shouldStayConnected = false
        reconnectTask?.cancel()
        reconnectTask = nil
        closeSocketOnly()
        devices = []
        currentRelayUrl = ""
        currentAccountKey = ""
        currentDeviceName = ""
        roomFingerprint = ""
        lastError = nil
    }

    private func closeSocketOnly() {
        receiveTask?.cancel()
        receiveTask = nil
        heartbeatTask?.cancel()
        heartbeatTask = nil
        webSocket?.cancel(with: .goingAway, reason: nil)
        webSocket = nil
        isConnected = false
        isSocketHandshakeComplete = false
    }

    private func openSocket() {
        guard shouldStayConnected,
              !currentRelayUrl.isEmpty,
              currentAccountKey.count >= 8 else { return }

        var comps = URLComponents(string: currentRelayUrl)
        comps?.path = "/connect"
        comps?.queryItems = [
            URLQueryItem(name: "accountKey", value: currentAccountKey),
            URLQueryItem(name: "deviceId", value: deviceId),
            URLQueryItem(name: "deviceName", value: currentDeviceName.isEmpty ? localDeviceName : currentDeviceName),
            URLQueryItem(name: "platform", value: platformTag),
        ]
        guard let url = comps?.url,
              let scheme = url.scheme?.lowercased(),
              (scheme == "ws" || scheme == "wss"),
              url.host != nil else {
            lastError = "Invalid relay URL"
            return
        }

        let task = URLSession.shared.webSocketTask(with: url)
        webSocket = task
        isSocketHandshakeComplete = false
        task.resume()
        isConnected = true
        onConnected?()

        receiveTask = Task { [weak self] in
            await self?.listenLoop(task: task)
        }
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 25_000_000_000)
                await self?.sendRaw(["type": "ping"])
            }
        }
    }

    func publishState(track: Track?, isPlaying: Bool, positionMs: Int) {
        guard webSocket != nil else { return }
        var payload: [String: Any] = [
            "type": "state_update",
            "isPlaying": isPlaying,
            "positionMs": positionMs,
        ]
        if let track {
            payload["trackTitle"] = track.title
            payload["trackArtist"] = track.artistDisplay
            payload["trackId"] = track.id
        }
        Task { await sendRaw(payload) }
    }

    func sendHandoff(to targetDeviceId: String, state: ConnectHandoffState) {
        guard let stateData = try? JSONEncoder().encode(state),
              let stateObj = try? JSONSerialization.jsonObject(with: stateData) else {
            return
        }
        let payload: [String: Any] = [
            "type": "handoff",
            "targetDeviceId": targetDeviceId,
            "state": stateObj,
        ]
        Task { await sendRaw(payload) }
    }

    func sendRemoteCommand(to targetDeviceId: String, command: String, positionMs: Int? = nil) {
        var payload: [String: Any] = [
            "type": "remote_command",
            "targetDeviceId": targetDeviceId,
            "command": command,
        ]
        if let positionMs { payload["positionMs"] = positionMs }
        Task { await sendRaw(payload) }
    }

    func sendDebugLog(level: String = "info", category: String, message: String, meta: [String: String] = [:]) {
        var enrichedMeta = meta
        enrichedMeta["osVersion"] = ProcessInfo.processInfo.operatingSystemVersionString
        #if arch(arm64)
        enrichedMeta["arch"] = "arm64"
        #else
        enrichedMeta["arch"] = "x86_64"
        #endif
        enrichedMeta["appVersion"] = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "unknown"
        enrichedMeta["buildNumber"] = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0"

        let payload: [String: Any] = [
            "type": "debug_log",
            "level": level,
            "category": category,
            "message": message,
            "meta": enrichedMeta,
        ]

        let httpBody: [String: Any] = [
            "deviceId": deviceId,
            "deviceName": currentDeviceName.isEmpty ? localDeviceName : currentDeviceName,
            "platform": platformTag,
            "level": level,
            "category": category,
            "message": message,
            "meta": enrichedMeta,
        ]

        if let ws = webSocket, isSocketHandshakeComplete,
           let data = try? JSONSerialization.data(withJSONObject: payload),
           let str = String(data: data, encoding: .utf8) {
            Task {
                do {
                    try await ws.send(.string(str))
                } catch {
                    Self.postDebugLogHttp(httpBody)
                }
            }
            return
        }

        if pendingDebugLogs.count >= 100 {
            pendingDebugLogs.removeFirst(pendingDebugLogs.count - 99)
        }
        pendingDebugLogs.append(payload)

        // Best-effort HTTP fallback so logs arrive even before sign-in or before WSS handshake completes
        Self.postDebugLogHttp(httpBody)
    }

    private static func postDebugLogHttp(_ httpBody: [String: Any]) {
        guard let url = URL(string: "https://cadence-connect.sidhparikh.workers.dev/debug-log"),
              let bodyData = try? JSONSerialization.data(withJSONObject: httpBody) else {
            return
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = bodyData
        Task.detached {
            _ = try? await URLSession.shared.data(for: req)
        }
    }

    private func sendRaw(_ dict: [String: Any]) async {
        guard let ws = webSocket,
              let data = try? JSONSerialization.data(withJSONObject: dict),
              let str = String(data: data, encoding: .utf8) else {
            return
        }
        try? await ws.send(.string(str))
    }

    private func listenLoop(task: URLSessionWebSocketTask) async {
        while !Task.isCancelled {
            do {
                let message = try await task.receive()
                if case .string(let text) = message {
                    handleIncoming(text)
                }
            } catch {
                if webSocket === task {
                    webSocket = nil
                    isConnected = false
                    lastError = error.localizedDescription
                }
                if shouldStayConnected && !Task.isCancelled {
                    scheduleReconnect()
                }
                break
            }
        }
    }

    private func scheduleReconnect() {
        reconnectTask?.cancel()
        reconnectAttempt += 1
        let delaySec = min(15, Int(pow(2.0, Double(min(reconnectAttempt, 4)))))
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delaySec) * 1_000_000_000)
            guard let self, !Task.isCancelled, self.shouldStayConnected else { return }
            self.closeSocketOnly()
            self.openSocket()
        }
    }

    private func handleIncoming(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = json["type"] as? String else {
            return
        }

        switch type {
        case "roster":
            isConnected = true
            isSocketHandshakeComplete = true
            lastError = nil
            reconnectAttempt = 0
            if !pendingDebugLogs.isEmpty {
                let queued = pendingDebugLogs
                pendingDebugLogs.removeAll()
                Task {
                    for item in queued {
                        await sendRaw(item)
                    }
                }
            }
            if let arr = json["devices"],
               let raw = try? JSONSerialization.data(withJSONObject: arr),
               let decoded = try? JSONDecoder().decode([ConnectDevice].self, from: raw) {
                devices = decoded.filter { $0.deviceId != deviceId }
            }
        case "pong":
            isConnected = true
            isSocketHandshakeComplete = true
            lastError = nil
            reconnectAttempt = 0
        case "handoff":
            if let stateObj = json["state"],
               let raw = try? JSONSerialization.data(withJSONObject: stateObj),
               let handoff = try? JSONDecoder().decode(ConnectHandoffState.self, from: raw) {
                onReceiveHandoff?(handoff)
            }
        case "remote_command":
            if let cmd = json["command"] as? String {
                onReceiveRemoteCommand?(cmd, json["positionMs"] as? Int)
            }
        default:
            break
        }
    }
}
