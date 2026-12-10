import SwiftUI
import WebKit

struct SignInView: View {
    @ObservedObject var authStore: AuthStore
    let ytmClient: YtmClient
    let onSignedIn: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            YtmWebAuthView { cookieString in
                let sapisid = AuthHashUtil.extractSapisid(from: cookieString)
                guard !sapisid.isEmpty else { return }
                var updated = authStore.session
                updated.cookie = cookieString
                updated.sapisid = sapisid
                authStore.saveSession(updated)
                Task {
                    await ytmClient.fetchAccountInfo()
                    onSignedIn()
                    dismiss()
                }
            }
            .navigationTitle("Sign in to YouTube Music")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 520, minHeight: 640)
        #endif
    }
}

#if os(iOS)
private struct YtmWebAuthView: UIViewRepresentable {
    let onCookiesCaptured: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCookiesCaptured: onCookiesCaptured) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: URL(string: "https://accounts.google.com/ServiceLogin?continue=https://music.youtube.com/")!))
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCookiesCaptured: (String) -> Void
        private var captured = false
        init(onCookiesCaptured: @escaping (String) -> Void) { self.onCookiesCaptured = onCookiesCaptured }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            guard !captured,
                  let host = webView.url?.host,
                  host.contains("music.youtube.com") else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                var byName: [String: HTTPCookie] = [:]
                for c in cookies where c.domain.contains("google.com") {
                    byName[c.name] = c
                }
                for c in cookies where c.domain.contains("youtube.com") {
                    byName[c.name] = c
                }
                let header = byName.values.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
                if !AuthHashUtil.extractSapisid(from: header).isEmpty {
                    self.captured = true
                    DispatchQueue.main.async {
                        self.onCookiesCaptured(header)
                    }
                }
            }
        }
    }
}
#else
private struct YtmWebAuthView: NSViewRepresentable {
    let onCookiesCaptured: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCookiesCaptured: onCookiesCaptured) }

    func makeNSView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: URL(string: "https://accounts.google.com/ServiceLogin?continue=https://music.youtube.com/")!))
        return webView
    }

    func updateNSView(_ nsView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCookiesCaptured: (String) -> Void
        private var captured = false
        init(onCookiesCaptured: @escaping (String) -> Void) { self.onCookiesCaptured = onCookiesCaptured }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            guard !captured,
                  let host = webView.url?.host,
                  host.contains("music.youtube.com") else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                var byName: [String: HTTPCookie] = [:]
                for c in cookies where c.domain.contains("google.com") {
                    byName[c.name] = c
                }
                for c in cookies where c.domain.contains("youtube.com") {
                    byName[c.name] = c
                }
                let header = byName.values.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
                if !AuthHashUtil.extractSapisid(from: header).isEmpty {
                    self.captured = true
                    DispatchQueue.main.async {
                        self.onCookiesCaptured(header)
                    }
                }
            }
        }
    }
}
#endif
