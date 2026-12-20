#if os(macOS)
import AppKit
#else
import UIKit
#endif
import Foundation
import WebKit

@MainActor
final class WebViewStreamResolver: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
    private var webView: WKWebView?
    #if os(macOS)
    private var hostWindow: NSWindow?
    #endif
    private var continuation: CheckedContinuation<AudioStreamFormat?, Never>?
    private var timeoutTask: Task<Void, Never>?
    private var currentVideoId: String = ""
    private var onDebugLog: ((_ level: String, _ category: String, _ message: String, _ meta: [String: String]) -> Void)?

    nonisolated override init() {
        super.init()
    }

    func resolveAudio(
        videoId: String,
        isForeground: Bool = true,
        urlTemplate: String? = nil,
        timeoutSec: Double = 12.0,
        hookJsOverride: String? = nil,
        onDebugLog: ((_ level: String, _ category: String, _ message: String, _ meta: [String: String]) -> Void)? = nil
    ) async -> AudioStreamFormat? {
        if !isForeground && continuation != nil {
            // Never interrupt an active foreground stream resolution for background prefetch
            return nil
        }
        // Cancel any previous in-flight resolve when a newer foreground request arrives
        cleanup(result: nil, reason: "cancelled_by_new_request")
        self.currentVideoId = videoId
        self.onDebugLog = onDebugLog

        // Ensure YouTube doesn't stall on a region consent wall on fresh devices
        if let socsCookie = HTTPCookie(properties: [
            .domain: ".youtube.com",
            .path: "/",
            .name: "SOCS",
            .value: "CAI",
            .secure: "TRUE",
        ]) {
            await WKWebsiteDataStore.default().httpCookieStore.setCookie(socsCookie)
        }

        return await withCheckedContinuation { cont in
            self.continuation = cont

            let config = WKWebViewConfiguration()
            config.websiteDataStore = .default()
            #if os(iOS)
            config.allowsInlineMediaPlayback = true
            config.mediaTypesRequiringUserActionForPlayback = []
            #else
            config.mediaTypesRequiringUserActionForPlayback = []
            #endif

            let hookJs = """
            (function() {
              if (window.__cadenceHooked) return;
              window.__cadenceHooked = true;
              try {
                Object.defineProperty(window, 'MediaSource', { get: function() { return undefined; } });
                Object.defineProperty(window, 'ManagedMediaSource', { get: function() { return undefined; } });
              } catch (e) {
                window.MediaSource = undefined;
                window.ManagedMediaSource = undefined;
              }
              var sent = false;
              setInterval(function() {
                var skipBtn = document.querySelector('.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern');
                if (skipBtn) { try { skipBtn.click(); } catch(e) {} }
                if (document.querySelector('.ad-showing')) return;
                var els = document.querySelectorAll('video,audio');
                for (var i = 0; i < els.length; i++) {
                  var el = els[i];
                  el.muted = true;
                  el.volume = 0;
                  var src = el.currentSrc || el.src || '';
                  if (!sent && src.indexOf('https://') === 0 && src.indexOf('googlevideo.com') !== -1) {
                    sent = true;
                    window.webkit.messageHandlers.cadenceLog.postMessage('PROGRESSIVE: ' + src.substring(0, 120));
                    window.webkit.messageHandlers.cadenceStream.postMessage(src);
                  }
                  if (el.paused && el.play) { try { el.play(); } catch(e) {} }
                }
              }, 200);
            })();
            """

            let ucc = WKUserContentController()
            ucc.add(self, name: "cadenceStream")
            ucc.add(self, name: "cadenceLog")
            ucc.addUserScript(WKUserScript(source: hookJsOverride ?? hookJs, injectionTime: .atDocumentStart, forMainFrameOnly: false))
            config.userContentController = ucc

            let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 320, height: 240), configuration: config)
            wv.navigationDelegate = self
            self.webView = wv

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
            self.hostWindow = win
            #else
            if let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
               let keyWin = scene.windows.first {
                wv.alpha = 0.01
                wv.isUserInteractionEnabled = false
                keyWin.addSubview(wv)
            }
            #endif

            let targetStr = (urlTemplate ?? "https://www.youtube.com/watch?v={videoId}").replacingOccurrences(of: "{videoId}", with: videoId)
            if let url = URL(string: targetStr) {
                wv.load(URLRequest(url: url))
            } else {
                self.cleanup(result: nil, reason: "invalid_url")
                return
            }

            let nsTimeout = UInt64(max(3.0, timeoutSec) * 1_000_000_000)
            self.timeoutTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: nsTimeout)
                self?.cleanup(result: nil, reason: "timeout")
            }
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        webView.evaluateJavaScript("document.title + ' | vids=' + document.querySelectorAll('video,audio').length") { res, err in
            print("WEBVIEW didFinish:", res ?? "nil", "err:", err?.localizedDescription ?? "none")
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        print("WEBVIEW didFail:", error.localizedDescription)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        print("WEBVIEW didFailProvisional:", error.localizedDescription)
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        if message.name == "cadenceLog", let s = message.body as? String {
            print("WEBVIEW GV:", s)
            return
        }
        guard message.name == "cadenceStream",
              let rawUrl = message.body as? String,
              var comps = URLComponents(string: rawUrl) else {
            return
        }

        let stripKeys: Set<String> = ["range", "rn", "rbuf"]
        let items = (comps.queryItems ?? []).filter { !stripKeys.contains($0.name) }
        let clen = Int64(items.first(where: { $0.name == "clen" })?.value ?? "0") ?? 0
        let itag = Int(items.first(where: { $0.name == "itag" })?.value ?? "140") ?? 140
        comps.queryItems = items

        guard let cleanUrl = comps.url?.absoluteString else { return }

        let ua = webView?.value(forKey: "userAgent") as? String
            ?? "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15"

        let fmt = AudioStreamFormat(
            itag: itag,
            url: cleanUrl,
            mimeType: "audio/mp4; codecs=\"mp4a.40.2\"",
            bitrate: 128000,
            contentLength: clen,
            sourceClient: "WEBVIEW",
            userAgent: ua,
            loudnessDb: nil
        )
        cleanup(result: fmt, reason: "captured")
    }

    private func cleanup(result: AudioStreamFormat?, reason: String = "done") {
        timeoutTask?.cancel()
        timeoutTask = nil
        let finalUrl = webView?.url?.absoluteString ?? ""
        if continuation != nil {
            onDebugLog?(
                result != nil ? "info" : "warn",
                "stream",
                "webview_result",
                [
                    "videoId": currentVideoId,
                    "succeeded": "\(result != nil)",
                    "reason": reason,
                    "finalUrl": String(finalUrl.prefix(120)),
                ]
            )
        }
        if let wv = webView {
            wv.stopLoading()
            wv.configuration.userContentController.removeScriptMessageHandler(forName: "cadenceStream")
            wv.configuration.userContentController.removeScriptMessageHandler(forName: "cadenceLog")
            wv.loadHTMLString("", baseURL: nil)
            wv.removeFromSuperview()
        }
        #if os(macOS)
        hostWindow?.close()
        hostWindow = nil
        #endif
        webView = nil
        let cont = continuation
        continuation = nil
        cont?.resume(returning: result)
    }
}

@MainActor
final class WebViewAudioPlayer: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
    private var webView: WKWebView?
    #if os(macOS)
    private var hostWindow: NSWindow?
    private var preloadedWindow: NSWindow?
    #endif
    private var preloadedWebView: WKWebView?
    private var preloadedVideoId: String?
    private var timeoutTask: Task<Void, Never>?
    private var hasReportedReady = false
    private var hasReportedEnded = false
    private var lastJsState: String = "no_message"
    private var lastNavError: String = ""
    private var currentVideoId = ""
    private var adTicks = 0
    #if os(macOS)
    private weak var videoContainer: NSView?
    #endif
    var onRemoteAction: ((String) -> Void)?
    var onSpectrum: (([Float], Float) -> Void)?
    var onNavEvent: ((String, String) -> Void)?

    var onReady: ((Int) -> Void)?
    var onProgress: ((Int, Int, Bool) -> Void)?
    var onEnded: (() -> Void)?
    var onError: ((String) -> Void)?

    nonisolated override init() {
        super.init()
    }

    func preload(
        videoId: String,
        urlTemplate: String? = nil,
        customJs: String? = nil
    ) {
        guard preloadedVideoId != videoId, currentVideoId != videoId else { return }
        clearPreloaded()
        let urlStr = (urlTemplate ?? "https://www.youtube.com/watch?v={videoId}").replacingOccurrences(of: "{videoId}", with: videoId)
        guard let url = URL(string: urlStr) else { return }

        let (wv, win) = makeWebView(
            expectedVideoId: videoId,
            startAtMs: 0,
            volume: 0,
            rate: 1.0,
            shouldAutoPlay: false,
            customJs: customJs
        )
        preloadedWebView = wv
        #if os(macOS)
        preloadedWindow = win as? NSWindow
        #endif
        preloadedVideoId = videoId
        wv.load(URLRequest(url: url))
    }

    func clearPreloaded() {
        if let wv = preloadedWebView {
            wv.stopLoading()
            wv.configuration.userContentController.removeScriptMessageHandler(forName: "cadencePlayer")
            wv.loadHTMLString("", baseURL: nil)
            wv.removeFromSuperview()
        }
        #if os(macOS)
        preloadedWindow?.close()
        preloadedWindow = nil
        #endif
        preloadedWebView = nil
        preloadedVideoId = nil
    }

    func load(
        videoId: String,
        startAtMs: Int,
        volume: Float,
        rate: Float,
        urlTemplate: String? = nil,
        customJs: String? = nil
    ) {
        if preloadedVideoId == videoId, let readyWv = preloadedWebView {
            stop()
            currentVideoId = videoId
            hasReportedReady = false
            hasReportedEnded = false
            webView = readyWv
            #if os(macOS)
            hostWindow = preloadedWindow
            preloadedWindow = nil
            #endif
            preloadedWebView = nil
            preloadedVideoId = nil

            let clampedVol = max(0, min(1, volume))
            let clampedRate = max(0.5, min(2.0, rate))
            let seekSec = Double(max(0, startAtMs)) / 1000.0
            let js = """
            window.__cadenceTargetVol = \(clampedVol);
            window.__cadenceTargetRate = \(clampedRate);
            window.__cadenceShouldPlay = true;
            var v = document.querySelector('video');
            if (v) {
              v.muted = (\(clampedVol) <= 0.001);
              v.volume = \(clampedVol);
              v.playbackRate = \(clampedRate);
              if (\(seekSec) > 0.5 && v.readyState >= 2) { try { v.currentTime = \(seekSec); } catch(e) {} }
              if (v.paused && v.play) { try { v.play(); } catch(e) {} }
            }
            """
            readyWv.evaluateJavaScript(js, completionHandler: nil)

            timeoutTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 25_000_000_000)
                guard let self, !Task.isCancelled, !self.hasReportedReady else { return }
                let detail = self.lastNavError.isEmpty ? self.lastJsState : "\(self.lastJsState),navErr=\(self.lastNavError)"
                let errMsg = "WebView player timed out (\(detail))"
                self.stop()
                self.onError?(errMsg)
            }
            return
        }

        stop()
        clearPreloaded()
        currentVideoId = videoId
        hasReportedReady = false
        hasReportedEnded = false
        lastJsState = "no_message"
        lastNavError = ""
        adTicks = 0

        let urlStr = (urlTemplate ?? "https://www.youtube.com/watch?v={videoId}").replacingOccurrences(of: "{videoId}", with: videoId)
        guard let url = URL(string: urlStr) else {
            onError?("Invalid WebView player URL")
            return
        }

        let (wv, win) = makeWebView(
            expectedVideoId: videoId,
            startAtMs: startAtMs,
            volume: volume,
            rate: rate,
            shouldAutoPlay: true,
            customJs: customJs
        )
        self.webView = wv
        #if os(macOS)
        self.hostWindow = win as? NSWindow
        if let container = self.videoContainer {
            mountWebView(wv, into: container)
        }
        #endif
        wv.load(URLRequest(url: url))

        timeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 25_000_000_000)
            guard let self, !Task.isCancelled, !self.hasReportedReady else { return }
            let detail = self.lastNavError.isEmpty ? self.lastJsState : "\(self.lastJsState),navErr=\(self.lastNavError)"
            let errMsg = "WebView player timed out (\(detail))"
            self.stop()
            self.onError?(errMsg)
        }
    }

    private func makeWebView(
        expectedVideoId: String,
        startAtMs: Int,
        volume: Float,
        rate: Float,
        shouldAutoPlay: Bool,
        customJs: String?
    ) -> (WKWebView, AnyObject?) {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        #if os(iOS)
        config.allowsInlineMediaPlayback = true
        #endif
        config.mediaTypesRequiringUserActionForPlayback = []

        let startSec = Double(max(0, startAtMs)) / 1000.0
        let defaultJs = """
        (function() {
          if (window.__cadencePlayerHooked) return;
          window.__cadencePlayerHooked = true;
          window.__cadenceTargetVol = \(volume);
          window.__cadenceTargetRate = \(rate);
          window.__cadenceShouldPlay = \(shouldAutoPlay ? "true" : "false");
          var initialSeekPending = \(startSec > 0.5 ? "true" : "false");
          var initialSeekSec = \(startSec);
          var expectedVid = "\(expectedVideoId)";

          try {
            if (navigator.mediaSession) {
              var origSetHandler = navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
              var postAction = function(act) {
                try { window.webkit.messageHandlers.cadencePlayer.postMessage({ remoteAction: act }); } catch(e) {}
              };
              origSetHandler('nexttrack', function() { postAction('next'); });
              origSetHandler('previoustrack', function() { postAction('prev'); });
              origSetHandler('play', function() { postAction('play'); });
              origSetHandler('pause', function() { postAction('pause'); });
              navigator.mediaSession.setActionHandler = function(action, handler) {
                if (action === 'nexttrack' || action === 'previoustrack' || action === 'play' || action === 'pause') {
                  return;
                }
                return origSetHandler(action, handler);
              };
            }
          } catch(e) {}

          setInterval(function() {
            var q = window.location.search || '';
            if (expectedVid && q.indexOf('v=') !== -1 && q.indexOf('v=' + expectedVid) === -1) {
              document.querySelectorAll('video, audio').forEach(function(m) {
                try { m.muted = true; m.pause(); } catch(e) {}
              });
              try {
                window.webkit.messageHandlers.cadencePlayer.postMessage({ t: 0, dur: 1, rs: 4, paused: true, ended: true, ad: false, err: 0 });
              } catch(e) {}
              return;
            }
            var skip = document.querySelector('.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern');
            if (skip) { try { skip.click(); } catch(e) {} }
            var ad = !!document.querySelector('.ad-showing');
            var v = document.querySelector('video');
            if (!v) {
              try {
                window.webkit.messageHandlers.cadencePlayer.postMessage({ noVideo: true, href: location.href });
              } catch(e) {}
              return;
            }
            if (!v.__cadenceEndedHooked) {
              v.__cadenceEndedHooked = true;
              v.addEventListener('ended', function() {
                if (window.__cadenceShouldPlay && !document.querySelector('.ad-showing')) {
                  try {
                    window.webkit.messageHandlers.cadencePlayer.postMessage({
                      t: isFinite(v.duration) ? v.duration : 0,
                      dur: isFinite(v.duration) ? v.duration : 0,
                      rs: 4,
                      paused: true,
                      ended: true,
                      ad: false,
                      err: 0
                    });
                  } catch(e) {}
                }
              });
            }
            if (ad) {
              v.muted = true;
              v.volume = 0;
              if (v.paused && v.play) { try { v.play(); } catch(e) {} }
              try {
                window.webkit.messageHandlers.cadencePlayer.postMessage({
                  t: isFinite(v.currentTime) ? v.currentTime : 0,
                  dur: isFinite(v.duration) ? v.duration : 0,
                  rs: v.readyState || 0,
                  paused: !!v.paused,
                  ended: false,
                  ad: true,
                  err: v.error ? v.error.code : 0
                });
              } catch(e) {}
              return;
            }
            try { v.preload = 'auto'; } catch(e) {}
            v.muted = (window.__cadenceTargetVol <= 0.001);
            v.volume = Math.max(0, Math.min(1, window.__cadenceTargetVol));
            if (Math.abs(v.playbackRate - window.__cadenceTargetRate) > 0.05) {
              v.playbackRate = window.__cadenceTargetRate;
            }
            if (initialSeekPending && v.readyState >= 2 && v.duration > initialSeekSec) {
              initialSeekPending = false;
              try { v.currentTime = initialSeekSec; } catch(e) {}
            }
            if (v.readyState === 1 && v.currentTime < 0.05 && window.__cadenceShouldPlay && !v.ended) {
              window.__cadenceRs1Ticks = (window.__cadenceRs1Ticks || 0) + 1;
              if (window.__cadenceRs1Ticks === 40) {
                try { v.currentTime = 0.01; } catch(e) {}
                try { v.play(); } catch(e) {}
              }
            } else if (v.readyState >= 2) {
              window.__cadenceRs1Ticks = 0;
            }
            if (window.__cadenceShouldPlay && v.paused && !v.ended && v.play) {
              try { v.play(); } catch(e) {}
            } else if (!window.__cadenceShouldPlay && !v.paused && v.pause) {
              try { v.pause(); } catch(e) {}
            }
            window.webkit.messageHandlers.cadencePlayer.postMessage({
              t: isFinite(v.currentTime) ? v.currentTime : 0,
              dur: isFinite(v.duration) ? v.duration : 0,
              rs: v.readyState || 0,
              paused: !!v.paused,
              ended: !!v.ended,
              ad: ad,
              err: v.error ? v.error.code : 0
            });
          }, 120);
        })();
        """

        let ucc = WKUserContentController()
        ucc.add(self, name: "cadencePlayer")
        ucc.addUserScript(WKUserScript(source: customJs ?? defaultJs, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        config.userContentController = ucc

        let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 320, height: 240), configuration: config)
        wv.navigationDelegate = self

        #if os(macOS)
        // Keep the host window on-screen (behind other windows, click-through, 0.01 alpha)
        // so macOS WindowServer/WebKit does NOT treat it as occluded and throttle MSE decoding.
        let screenOrigin = NSScreen.main?.frame.origin ?? .zero
        let win = NSWindow(
            contentRect: NSRect(x: screenOrigin.x, y: screenOrigin.y, width: 320, height: 240),
            styleMask: .borderless,
            backing: .buffered,
            defer: false
        )
        win.alphaValue = 0.01
        win.ignoresMouseEvents = true
        win.hasShadow = false
        win.isReleasedWhenClosed = false
        win.isExcludedFromWindowsMenu = true
        win.collectionBehavior = [.canJoinAllSpaces, .ignoresCycle, .stationary]
        win.contentView = wv
        win.orderBack(nil)
        return (wv, win)
        #else
        if let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
           let keyWin = scene.windows.first {
            wv.alpha = 0.01
            wv.isUserInteractionEnabled = false
            keyWin.addSubview(wv)
        }
        return (wv, nil)
        #endif
    }

    func play() {
        webView?.evaluateJavaScript("window.__cadenceShouldPlay = true; var v = document.querySelector('video'); if (v && v.paused) { try { v.play(); } catch(e) {} }", completionHandler: nil)
    }

    func pause() {
        webView?.evaluateJavaScript("window.__cadenceShouldPlay = false; var v = document.querySelector('video'); if (v && !v.paused) { try { v.pause(); } catch(e) {} }", completionHandler: nil)
    }

    func seek(toMs: Int) {
        let sec = Double(max(0, toMs)) / 1000.0
        webView?.evaluateJavaScript("var v = document.querySelector('video'); if (v) { try { v.currentTime = \(sec); } catch(e) {} }", completionHandler: nil)
    }

    func setVolume(_ v: Float) {
        let clamped = max(0, min(1, v))
        webView?.evaluateJavaScript("window.__cadenceTargetVol = \(clamped); var v = document.querySelector('video'); if (v) { v.muted = (\(clamped) <= 0.001); v.volume = \(clamped); }", completionHandler: nil)
    }

    func setRate(_ r: Float) {
        let clamped = max(0.5, min(2.0, r))
        webView?.evaluateJavaScript("window.__cadenceTargetRate = \(clamped); var v = document.querySelector('video'); if (v) { v.playbackRate = \(clamped); }", completionHandler: nil)
    }

    func stop() {
        timeoutTask?.cancel()
        timeoutTask = nil
        if let wv = webView {
            wv.navigationDelegate = nil
            wv.stopLoading()
            wv.configuration.userContentController.removeScriptMessageHandler(forName: "cadencePlayer")
            wv.loadHTMLString("", baseURL: nil)
            wv.removeFromSuperview()
        }
        #if os(macOS)
        hostWindow?.close()
        hostWindow = nil
        #endif
        webView = nil
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        guard webView === self.webView else { return }
        let msg = "\(error.localizedDescription)"
        lastNavError = msg
        onNavEvent?("did_fail", msg)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        guard webView === self.webView else { return }
        let msg = "\(error.localizedDescription)"
        lastNavError = msg
        onNavEvent?("did_fail_provisional", msg)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard webView === self.webView else { return }
        lastNavError = "webcontent_terminated"
        onNavEvent?("process_terminated", "WebContent process terminated")
    }

    #if os(macOS)
    func attachVideoContainer(_ container: NSView) {
        self.videoContainer = container
        if let wv = webView {
            mountWebView(wv, into: container)
        }
    }

    func detachVideoContainer() {
        self.videoContainer = nil
        guard let wv = webView else { return }
        wv.evaluateJavaScript("""
        (function() {
          var s = document.getElementById('cadence-video-mode-css');
          if (s) s.remove();
        })();
        """, completionHandler: nil)
        wv.removeFromSuperview()
        if let win = hostWindow {
            wv.frame = NSRect(origin: .zero, size: win.contentLayoutRect.size)
            wv.autoresizingMask = [.width, .height]
            win.contentView = wv
            win.orderBack(nil)
        }
    }

    func reapplyVideoModeCss() {
        guard videoContainer != nil, let wv = webView else { return }
        wv.evaluateJavaScript("""
        (function() {
          if (document.getElementById('cadence-video-mode-css')) return;
          var style = document.createElement('style');
          style.id = 'cadence-video-mode-css';
          style.textContent = 'html, body { background:#000 !important; overflow:hidden !important; } ' +
            'video { position:fixed !important; inset:0 !important; width:100vw !important; height:100vh !important; object-fit:contain !important; background:#000 !important; z-index:2147483647 !important; } ' +
            '#masthead-container, #secondary, #below, #comments, #guide, .ytp-chrome-top, .ytp-chrome-bottom, .ytp-gradient-top, .ytp-gradient-bottom, .ytp-watermark, ytd-popup-container, tp-yt-paper-dialog { display:none !important; }';
          (document.head || document.documentElement).appendChild(style);
        })();
        """, completionHandler: nil)
    }

    private func mountWebView(_ wv: WKWebView, into container: NSView) {
        if let win = hostWindow, win.contentView === wv {
            win.contentView = NSView(frame: NSRect(x: 0, y: 0, width: 320, height: 240))
        }
        wv.removeFromSuperview()
        wv.frame = container.bounds
        wv.autoresizingMask = [.width, .height]
        container.addSubview(wv)
        wv.evaluateJavaScript("""
        (function() {
          if (document.getElementById('cadence-video-mode-css')) return;
          var style = document.createElement('style');
          style.id = 'cadence-video-mode-css';
          style.textContent = 'html, body { background:#000 !important; overflow:hidden !important; } ' +
            'video { position:fixed !important; inset:0 !important; width:100vw !important; height:100vh !important; object-fit:contain !important; background:#000 !important; z-index:2147483647 !important; } ' +
            '#masthead-container, #secondary, #below, #comments, #guide, .ytp-chrome-top, .ytp-chrome-bottom, .ytp-gradient-top, .ytp-gradient-bottom, .ytp-watermark, ytd-popup-container, tp-yt-paper-dialog { display:none !important; }';
          (document.head || document.documentElement).appendChild(style);
        })();
        """, completionHandler: nil)
    }
    #endif

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.name == "cadencePlayer",
              message.webView === self.webView,
              let dict = message.body as? [String: Any] else {
            return
        }
        if let remoteAction = dict["remoteAction"] as? String {
            onRemoteAction?(remoteAction)
            return
        }
        if dict["noVideo"] as? Bool == true {
            let href = dict["href"] as? String ?? ""
            lastJsState = "no_video:\(href.prefix(80))"
            return
        }
        if let fft = dict["fft"] as? [Double], fft.count == 32 {
            let bands = fft.map { Float($0) }
            let beat = Float(dict["beat"] as? Double ?? 0)
            onSpectrum?(bands, beat)
            return
        }
        let t = dict["t"] as? Double ?? 0
        let dur = dict["dur"] as? Double ?? 0
        let rs = dict["rs"] as? Int ?? 0
        let paused = dict["paused"] as? Bool ?? true
        let ended = dict["ended"] as? Bool ?? false
        let ad = dict["ad"] as? Bool ?? false
        let err = dict["err"] as? Int ?? 0
        lastJsState = "rs=\(rs),dur=\(Int(dur)),t=\(Int(t)),paused=\(paused),ad=\(ad),err=\(err)"

        if ad && !hasReportedReady {
            adTicks += 1
            // Don't time out during pre-roll ads (extend up to ~60s while ad plays)
            if adTicks % 25 == 0 && adTicks <= 500 {
                timeoutTask?.cancel()
                timeoutTask = Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 30_000_000_000)
                    guard let self, !Task.isCancelled, !self.hasReportedReady else { return }
                    let errMsg = "WebView player timed out (\(self.lastJsState))"
                    self.stop()
                    self.onError?(errMsg)
                }
            }
            return
        }

        if err != 0 && !hasReportedReady {
            let errMsg = "WebView media error (\(err))"
            stop()
            onError?(errMsg)
            return
        }

        let posMs = Int(max(0, t) * 1000.0)
        let durMs = Int(max(0, dur) * 1000.0)

        let readyEnough = (rs >= 3) || (rs >= 2 && (!paused || t > 0.05))
        if !hasReportedReady && readyEnough && dur > 0 && !ad && !ended {
            hasReportedReady = true
            timeoutTask?.cancel()
            timeoutTask = nil
            onReady?(durMs)
        }

        if hasReportedReady && !ad {
            onProgress?(posMs, durMs, !paused && !ended)
        }

        if hasReportedReady && ended && !ad && dur > 0 && !hasReportedEnded {
            hasReportedEnded = true
            onEnded?()
        }
    }
}
