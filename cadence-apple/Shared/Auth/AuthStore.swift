import CryptoKit
import Foundation
import Security
import WebKit
#if os(macOS)
import AppKit
#else
import UIKit
#endif

struct AuthSession: Codable, Sendable {
    var cookie: String = ""
    var sapisid: String = ""
    var visitorData: String = ""
    var authUser: String = "0"
    var accountName: String = ""
    var accountEmail: String = ""
    var channelHandle: String = ""
    var avatarUrl: String = ""

    init(
        cookie: String = "",
        sapisid: String = "",
        visitorData: String = "",
        authUser: String = "0",
        accountName: String = "",
        accountEmail: String = "",
        channelHandle: String = "",
        avatarUrl: String = ""
    ) {
        self.cookie = cookie
        self.sapisid = sapisid
        self.visitorData = visitorData
        self.authUser = authUser
        self.accountName = accountName
        self.accountEmail = accountEmail
        self.channelHandle = channelHandle
        self.avatarUrl = avatarUrl
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        cookie = try c.decodeIfPresent(String.self, forKey: .cookie) ?? ""
        sapisid = try c.decodeIfPresent(String.self, forKey: .sapisid) ?? ""
        visitorData = try c.decodeIfPresent(String.self, forKey: .visitorData) ?? ""
        authUser = try c.decodeIfPresent(String.self, forKey: .authUser) ?? "0"
        accountName = try c.decodeIfPresent(String.self, forKey: .accountName) ?? ""
        accountEmail = try c.decodeIfPresent(String.self, forKey: .accountEmail) ?? ""
        channelHandle = try c.decodeIfPresent(String.self, forKey: .channelHandle) ?? ""
        avatarUrl = try c.decodeIfPresent(String.self, forKey: .avatarUrl) ?? ""
    }

    var isSignedIn: Bool {
        !cookie.isEmpty && !sapisid.isEmpty
    }

    var connectIdentityLabel: String {
        let email = accountEmail.trimmingCharacters(in: .whitespacesAndNewlines)
        if !email.isEmpty { return email }
        let handle = channelHandle.trimmingCharacters(in: .whitespacesAndNewlines)
        if !handle.isEmpty { return handle }
        let name = accountName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty { return name }
        return "Session-only (re-sign in or set Room Code)"
    }

    /// Stable account room key shared across Mac, iPhone, and Android for the same signed-in account.
    var connectAccountKey: String {
        let candidates = [
            accountEmail.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            channelHandle.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            accountName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            sapisid,
        ]
        guard let seed = candidates.first(where: { !$0.isEmpty }) else { return "" }
        let digest = SHA256.hash(data: Data(seed.utf8))
        return digest.map { String(format: "%02x", $0) }.joined().prefix(32).description
    }
}

enum AuthHashUtil {
    static func computeSapisidHash(
        sapisid: String,
        timestampSeconds: Int64 = Int64(Date().timeIntervalSince1970),
        origin: String = "https://music.youtube.com"
    ) -> String {
        let input = "\(timestampSeconds) \(sapisid) \(origin)"
        let digest = Insecure.SHA1.hash(data: Data(input.utf8))
        let hex = digest.map { String(format: "%02x", $0) }.joined()
        return "SAPISIDHASH \(timestampSeconds)_\(hex)"
    }

    static func extractSapisid(from cookie: String) -> String {
        for pair in cookie.split(separator: ";") {
            let trimmed = pair.trimmingCharacters(in: .whitespaces)
            guard let eqIdx = trimmed.firstIndex(of: "=") else { continue }
            let key = String(trimmed[..<eqIdx]).trimmingCharacters(in: .whitespaces)
            let value = String(trimmed[trimmed.index(after: eqIdx)...]).trimmingCharacters(in: .whitespaces)
            if key == "SAPISID" || key == "__Secure-3PAPISID" {
                return value
            }
        }
        return ""
    }
}

@MainActor
final class AuthStore: ObservableObject {
    @Published private(set) var session: AuthSession = AuthSession()
    @Published private(set) var cookieRevision: Int = 0
    @Published private(set) var sessionNeedsReauth: Bool = false

    private let service = "com.cadence.music.apple.auth"
    private let account = "ytm_session_v1"
    private var isRefreshingCookies = false
    private var lastWebKitSyncAt: Date = .distantPast

    #if os(macOS)
    private var sessionFileUrl: URL {
        let appSup = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        let dir = appSup.appendingPathComponent("Cadence", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("auth_session_v1.json")
    }
    #endif

    init() {
        loadSessionStorage()
    }

    func saveSession(_ newSession: AuthSession) {
        let cookieChanged = (newSession.cookie != session.cookie)
        let signedInChanged = (newSession.isSignedIn != session.isSignedIn)
        session = newSession
        if newSession.isSignedIn && cookieChanged {
            sessionNeedsReauth = false
            cookieRevision += 1
        } else if signedInChanged {
            cookieRevision += 1
        }
        guard let data = try? JSONEncoder().encode(newSession) else { return }
        #if os(macOS)
        try? data.write(to: sessionFileUrl, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: sessionFileUrl.path)
        #else
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
        var addQuery = query
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(addQuery as CFDictionary, nil)
        #endif
    }

    func updateVisitorData(_ visitorData: String) {
        guard !visitorData.isEmpty, visitorData != session.visitorData else { return }
        var updated = session
        updated.visitorData = visitorData
        saveSession(updated)
    }

    func updateAccountInfo(name: String, email: String, handle: String = "", avatarUrl: String) {
        var updated = session
        if !name.isEmpty { updated.accountName = name }
        if !email.isEmpty { updated.accountEmail = email }
        if !handle.isEmpty { updated.channelHandle = handle }
        if !avatarUrl.isEmpty { updated.avatarUrl = avatarUrl }
        saveSession(updated)
    }

    func clearSession() {
        let visitor = session.visitorData
        sessionNeedsReauth = false
        saveSession(AuthSession(visitorData: visitor))
    }

    func markNeedsReauth() {
        if !sessionNeedsReauth {
            sessionNeedsReauth = true
        }
    }

    func syncFromWebKitCookies(force: Bool = false) async -> Bool {
        if !force && Date().timeIntervalSince(lastWebKitSyncAt) < 45 {
            return session.isSignedIn
        }
        lastWebKitSyncAt = Date()
        let cookies = await WKWebsiteDataStore.default().httpCookieStore.allCookies()
        let now = Date()
        var byName: [String: HTTPCookie] = [:]
        for c in cookies where c.domain.contains("google.com") {
            if let exp = c.expiresDate, exp < now { continue }
            byName[c.name] = c
        }
        for c in cookies where c.domain.contains("youtube.com") {
            if let exp = c.expiresDate, exp < now { continue }
            byName[c.name] = c
        }
        let header = byName.values.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
        let sapisid = AuthHashUtil.extractSapisid(from: header)
        guard !sapisid.isEmpty else { return false }
        if header != session.cookie || sapisid != session.sapisid {
            var updated = session
            updated.cookie = header
            updated.sapisid = sapisid
            saveSession(updated)
        }
        return true
    }

    func refreshCookiesViaHiddenWebView() async -> Bool {
        if isRefreshingCookies {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            return session.isSignedIn
        }
        isRefreshingCookies = true
        defer { isRefreshingCookies = false }

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 320, height: 240), configuration: config)
        #if os(macOS)
        let win = NSWindow(
            contentRect: NSRect(x: -4000, y: -4000, width: 320, height: 240),
            styleMask: .borderless,
            backing: .buffered,
            defer: false
        )
        win.alphaValue = 0.01
        win.isReleasedWhenClosed = false
        win.contentView = wv
        win.orderBack(nil)
        #endif

        final class NavDelegate: NSObject, WKNavigationDelegate {
            var onFinish: (() -> Void)?
            func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
                onFinish?()
            }
        }
        let navDel = NavDelegate()
        wv.navigationDelegate = navDel

        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            var resumed = false
            let resumeOnce = {
                guard !resumed else { return }
                resumed = true
                cont.resume()
            }
            navDel.onFinish = {
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 600_000_000)
                    resumeOnce()
                }
            }
            wv.load(URLRequest(url: URL(string: "https://music.youtube.com/")!))
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 4_500_000_000)
                resumeOnce()
            }
        }

        wv.stopLoading()
        wv.navigationDelegate = nil
        wv.loadHTMLString("", baseURL: nil)
        wv.removeFromSuperview()
        #if os(macOS)
        win.close()
        #endif

        return await syncFromWebKitCookies(force: true)
    }

    private func loadSessionStorage() {
        #if os(macOS)
        if let data = try? Data(contentsOf: sessionFileUrl),
           let decoded = try? JSONDecoder().decode(AuthSession.self, from: data) {
            session = decoded
            return
        }
        #endif
        loadFromKeychain()
        #if os(macOS)
        if session.isSignedIn, let data = try? JSONEncoder().encode(session) {
            try? data.write(to: sessionFileUrl, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: sessionFileUrl.path)
        }
        #endif
    }

    private func loadFromKeychain() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: AnyObject?
        if SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
           let data = result as? Data,
           let decoded = try? JSONDecoder().decode(AuthSession.self, from: data) {
            session = decoded
        }
    }
}
