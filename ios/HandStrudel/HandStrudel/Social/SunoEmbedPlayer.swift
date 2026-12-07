import SwiftUI
import UIKit
import WebKit

// Suno's own embed player for an AI song version whose `playback.kind` is "embed"
// (docs/ai-songs.md 2.11, 4.5, 15.10, 15.11). Suno does not let apps stream or download these
// songs, so the app shows Suno's player in a web view and never touches the audio itself.
//
// - Only `https://suno.com/embed/<uuid>` is loaded (`SunoLinks.embedURL`), and the page can't
//   take the web view anywhere else: every top-level navigation that leaves that embed is
//   blocked (the SUNO logo and other links do nothing), new windows are refused, and links
//   inside frames are blocked (`SunoEmbedPolicy`).
// - Nothing plays until the player taps Suno's play button (no autoplay).
// - Audio: WebKit plays the embed through the app's own audio session (category `.playback`).
//   The AI song screens pause the instrument while they are up (`AISongCenter.holdInstrument`)
//   and call `restoreInstrumentAudio()` when they close, so the instrument gets its session
//   back. Every embed is paused when its card goes away, when another embed or a native
//   version starts, and when the last AI song screen hands the instrument back
//   (`SunoEmbedModel.stopAll()`); a native version pauses when an embed starts
//   (`.sunoEmbedStartedPlaying`).

// MARK: - Policy (pure, unit-tested)

enum SunoEmbedPhase: Equatable {
    case idle
    case loading
    case ready
    /// Worth trying again (offline, a load error, a 5xx, 408 or 429, a crashed page).
    case failed(offline: Bool)
    /// Suno answered with a final error (any other 4xx: the clip is private, deleted or
    /// unpublished). Shown as unavailable, without Try again.
    case gone
}

enum SunoEmbedPolicy {
    enum Decision: Equatable {
        case allow
        case block
    }

    /// How the card shows an HTTP error on the embed page itself (the same rule as Android's
    /// `AISongEmbed.httpFailure`).
    enum HTTPFailure: Equatable {
        case retry
        case gone
    }

    /// Whether the web view may follow a navigation.
    /// - Top level: only the same Suno embed (exactly `https://suno.com/embed/<the same clip id>`,
    ///   at most with a fragment; no query), as on Android.
    /// - A frame inside the page: https (or `about:blank` / `about:srcdoc`), but never a link the
    ///   player tapped.
    /// - No target frame (a new window): never.
    static func navigation(to url: URL?, embed: URL, isMainFrame: Bool?, isLinkActivation: Bool) -> Decision {
        guard let url, let isMainFrame else { return .block }
        if isMainFrame { return isSameEmbed(url, as: embed) ? .allow : .block }
        if isLinkActivation { return .block }
        let scheme = url.scheme?.lowercased()
        if scheme == "https" { return .allow }
        if scheme == "about", ["blank", "srcdoc"].contains(url.absoluteString.dropFirst("about:".count).lowercased()) {
            return .allow
        }
        return .block
    }

    /// `url` is the Suno embed page of the same clip as `embed`: exactly
    /// `https://suno.com/embed/<id>`, at most followed by a fragment.
    static func isSameEmbed(_ url: URL, as embed: URL) -> Bool {
        let text = url.absoluteString
        let withoutFragment = text.firstIndex(of: "#").map { String(text[..<$0]) } ?? text
        guard let id = SunoLinks.clipID(withoutFragment, kind: "embed"),
              let expected = SunoLinks.clipID(embed.absoluteString, kind: "embed") else { return false }
        return id == expected
    }

    /// The top-level HTTP status as the card shows it, or nil when it is not an error (or is a
    /// frame's): 408, 429 and every 5xx can be retried; any other 4xx is final.
    static func httpFailure(statusCode: Int?, isMainFrame: Bool) -> HTTPFailure? {
        guard isMainFrame, let statusCode, statusCode >= 400 else { return nil }
        if (400...499).contains(statusCode), statusCode != 408, statusCode != 429 { return .gone }
        return .retry
    }

    /// What a load error of the player's own navigation means for the card.
    /// - While the player first loads (`isInitialLoad`), every error fails the card, our own
    ///   included: a redirect the policy blocked (WebKit 102, e.g. a removed clip sent to
    ///   suno.com or a sign-in page) or a cancelled load (-999) would otherwise leave it loading
    ///   for good. Offline when the device has no connection.
    /// - Once it has loaded, those two are ours (a link the policy blocked) and mean nothing: nil.
    static func phase(after error: Error, isInitialLoad: Bool) -> SunoEmbedPhase? {
        let error = error as NSError
        if error.domain == NSURLErrorDomain {
            if offlineCodes.contains(error.code) { return .failed(offline: true) }
            if error.code == NSURLErrorCancelled, !isInitialLoad { return nil }
            return .failed(offline: false)
        }
        // WebKitErrorFrameLoadInterruptedByPolicyChange: a navigation the policy blocked.
        if error.domain == WKErrorDomain || error.domain == "WebKitErrorDomain", error.code == 102, !isInitialLoad {
            return nil
        }
        return .failed(offline: false)
    }

    private static let offlineCodes: Set<Int> = [
        NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost, NSURLErrorDataNotAllowed,
        NSURLErrorInternationalRoamingOff,
    ]

    /// Pauses every media element of the page (WebKit's own pause covers the rest).
    static let pauseScript = "document.querySelectorAll('audio,video').forEach(function(m){try{m.pause()}catch(e){}});true"

    /// Tells the app when the page starts playing, so other players can pause.
    static let playWatcherScript = """
    (function(){
      if (window.__handStrudelEmbed) { return; }
      window.__handStrudelEmbed = true;
      document.addEventListener('play', function() {
        try { window.webkit.messageHandlers.handStrudelEmbed.postMessage('play'); } catch (e) {}
      }, true);
    })();
    """
}

// MARK: - The web view's owner

extension Notification.Name {
    /// Every Suno embed but the sender pauses.
    static let sunoEmbedStopAll = Notification.Name("HandStrudel.sunoEmbedStopAll")
    /// A Suno embed started playing: the native `AISongPlayer` pauses (one version at a time).
    static let sunoEmbedStartedPlaying = Notification.Name("HandStrudel.sunoEmbedStartedPlaying")
}

@MainActor
final class SunoEmbedModel: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published private(set) var phase: SunoEmbedPhase = .idle
    let embedURL: URL
    private var webViewStorage: WKWebView?
    /// The navigation of the latest `load()`: only its errors and finish move the phase, so a
    /// superseded load (cancelled by Try again) never fails the new one.
    private var currentNavigation: WKNavigation?

    /// One session for every embed: cookies (Suno's bot check) stay in memory, never on disk.
    private static let dataStore = WKWebsiteDataStore.nonPersistent()

    init(embedURL: URL) {
        self.embedURL = embedURL
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(stopAllNotification(_:)),
                                               name: .sunoEmbedStopAll, object: nil)
    }

    /// Pauses every embed (and, with a sender, all but that one).
    static func stopAll(except sender: AnyObject? = nil) {
        NotificationCenter.default.post(name: .sunoEmbedStopAll, object: sender)
    }

    var webView: WKWebView {
        if let webViewStorage { return webViewStorage }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = Self.dataStore
        configuration.allowsInlineMediaPlayback = true
        configuration.allowsPictureInPictureMediaPlayback = false
        // No autoplay: the player taps Suno's play button.
        configuration.mediaTypesRequiringUserActionForPlayback = .all
        configuration.dataDetectorTypes = []
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        let controller = WKUserContentController()
        controller.addUserScript(WKUserScript(source: SunoEmbedPolicy.playWatcherScript,
                                              injectionTime: .atDocumentEnd, forMainFrameOnly: false))
        controller.add(SunoEmbedMessages(owner: self), name: "handStrudelEmbed")
        configuration.userContentController = controller

        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = self
        view.uiDelegate = self
        view.isOpaque = false
        view.backgroundColor = .clear
        view.scrollView.backgroundColor = .clear
        view.scrollView.isScrollEnabled = false
        view.scrollView.bounces = false
        view.allowsBackForwardNavigationGestures = false
        view.allowsLinkPreview = false
        view.accessibilityIdentifier = "suno-embed-web-view"
        webViewStorage = view
        return view
    }

    /// Loads the player unless it is loading or loaded.
    func loadIfNeeded() {
        switch phase {
        case .idle, .failed: load()
        // Gone is final: Suno said the clip is not there.
        case .loading, .ready, .gone: break
        }
    }

    func retry() { load() }

    private func load() {
        phase = .loading
        #if DEBUG
        if AISongUITestScenario.current == .embed {
            // UI tests never reach Suno: a local page stands in, at the embed's own address, so
            // the navigation policy still decides it.
            currentNavigation = webView.loadHTMLString(Self.uiTestPage, baseURL: embedURL)
            return
        }
        #endif
        currentNavigation = webView.load(URLRequest(url: embedURL, cachePolicy: .useProtocolCachePolicy,
                                                    timeoutInterval: 30))
    }

    /// `navigation` belongs to the latest load (or WebKit gave that load no navigation object).
    private func isCurrent(_ navigation: WKNavigation?) -> Bool {
        guard let currentNavigation else { return true }
        return navigation === currentNavigation
    }

    func pause() {
        guard let webViewStorage else { return }
        webViewStorage.evaluateJavaScript(SunoEmbedPolicy.pauseScript, completionHandler: nil)
        webViewStorage.pauseAllMediaPlayback(completionHandler: nil)
    }

    @objc private func stopAllNotification(_ notification: Notification) {
        if let sender = notification.object as? SunoEmbedModel, sender === self { return }
        pause()
    }

    fileprivate func pageStartedPlaying() {
        // One version plays at a time: every other embed and the native player pause.
        Self.stopAll(except: self)
        NotificationCenter.default.post(name: .sunoEmbedStartedPlaying, object: self)
    }

    // MARK: WKNavigationDelegate

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping @MainActor @Sendable (WKNavigationActionPolicy) -> Void) {
        let decision = SunoEmbedPolicy.navigation(to: navigationAction.request.url, embed: embedURL,
                                                  isMainFrame: navigationAction.targetFrame?.isMainFrame,
                                                  isLinkActivation: navigationAction.navigationType == .linkActivated)
        decisionHandler(decision == .allow ? .allow : .cancel)
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse,
                 decisionHandler: @escaping @MainActor @Sendable (WKNavigationResponsePolicy) -> Void) {
        let status = (navigationResponse.response as? HTTPURLResponse)?.statusCode
        if let failure = SunoEmbedPolicy.httpFailure(statusCode: status, isMainFrame: navigationResponse.isForMainFrame) {
            switch failure {
            case .gone: phase = .gone
            case .retry: phase = .failed(offline: false)
            }
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if phase == .loading, isCurrent(navigation) { phase = .ready }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        navigationFailed(navigation, error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        navigationFailed(navigation, error)
    }

    /// Only the latest load's own errors move the card, and only while it is loading (then every
    /// error fails it, so a blocked redirect never leaves it loading for good).
    private func navigationFailed(_ navigation: WKNavigation?, _ error: Error) {
        guard phase == .loading, isCurrent(navigation),
              let next = SunoEmbedPolicy.phase(after: error, isInitialLoad: true) else { return }
        phase = next
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        phase = .failed(offline: false)
    }

    // MARK: WKUIDelegate

    /// `target="_blank"` and `window.open`: never a new window.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        nil
    }

    #if DEBUG
    static let uiTestPage = """
    <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
    <style>html,body{margin:0;background:transparent;color:#ccc;font:14px -apple-system}</style></head>
    <body><p>Suno player (UI test stand-in)</p><a id="logo" href="https://suno.com/">SUNO</a></body></html>
    """
    #endif
}

/// Forwards the page's messages without keeping the model alive (the content controller holds
/// its handlers strongly).
@MainActor
private final class SunoEmbedMessages: NSObject, WKScriptMessageHandler {
    weak var owner: SunoEmbedModel?

    init(owner: SunoEmbedModel) { self.owner = owner }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        if message.body as? String == "play" { owner?.pageStartedPlaying() }
    }
}

// MARK: - The view

private struct SunoEmbedWebView: UIViewRepresentable {
    let webView: WKWebView

    func makeUIView(context: Context) -> WKWebView { webView }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: ()) {
        uiView.evaluateJavaScript(SunoEmbedPolicy.pauseScript, completionHandler: nil)
        uiView.pauseAllMediaPlayback(completionHandler: nil)
    }
}

/// Suno's player for one version, about 120 pt tall (a little taller with large text), on the
/// app's own surface, with its loading and failure states.
struct SunoEmbedPlayer: View {
    let title: String
    let identifier: String

    @StateObject private var model: SunoEmbedModel
    @Environment(\.studioPalette) private var palette
    @ScaledMetric(relativeTo: .body) private var scaledHeight: CGFloat = 120

    init(embedURL: URL, title: String, identifier: String) {
        self.title = title
        self.identifier = identifier
        _model = StateObject(wrappedValue: SunoEmbedModel(embedURL: embedURL))
    }

    /// Dynamic Type grows the card only a little: Suno's player lays itself out inside.
    private var height: CGFloat { min(160, max(120, scaledHeight)) }

    var body: some View {
        ZStack {
            SunoEmbedWebView(webView: model.webView)
                .opacity(model.phase == .ready ? 1 : 0)
                .allowsHitTesting(model.phase == .ready)
            overlay
        }
        .frame(maxWidth: .infinity)
        .frame(height: height)
        .background(palette.background, in: RoundedRectangle(cornerRadius: 12))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(palette.border) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(AISongText.embedLabel(title: title))
        .accessibilityValue(stateText)
        .accessibilityIdentifier(identifier)
        .onAppear { model.loadIfNeeded() }
        .onDisappear { model.pause() }
    }

    private var stateText: String {
        switch model.phase {
        case .idle, .loading: return "Loading"
        case .ready: return "Ready"
        case .failed(let offline): return offline ? "Offline" : "Couldn't load"
        case .gone: return "Unavailable"
        }
    }

    @ViewBuilder private var overlay: some View {
        switch model.phase {
        case .idle, .loading:
            VStack(spacing: 8) {
                ProgressView().tint(palette.muted)
                Text(AISongText.embedLoading)
                    .font(.caption)
                    .foregroundStyle(palette.muted)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("\(identifier)-loading")
        case .failed(let offline):
            VStack(spacing: 8) {
                Text(offline ? AISongText.embedOffline : AISongText.embedFailed)
                    .font(.subheadline)
                    .foregroundStyle(palette.ink)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("\(identifier)-failed")
                Button(AISongText.embedRetry) { model.retry() }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("\(identifier)-retry")
            }
            .padding(.horizontal, 12)
        case .gone:
            // Final: Suno says the clip is not there, so there is nothing to try again.
            Text(AISongText.embedGone)
                .font(.subheadline)
                .foregroundStyle(palette.muted)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 12)
                .accessibilityIdentifier("\(identifier)-gone")
        case .ready:
            EmptyView()
        }
    }
}
