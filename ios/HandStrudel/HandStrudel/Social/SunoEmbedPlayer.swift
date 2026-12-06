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
//   (`SunoEmbedModel.stopAll()`).

// MARK: - Policy (pure, unit-tested)

enum SunoEmbedPhase: Equatable {
    case idle
    case loading
    case ready
    case failed(offline: Bool)
}

enum SunoEmbedPolicy {
    enum Decision: Equatable {
        case allow
        case block
    }

    /// Whether the web view may follow a navigation.
    /// - Top level: only the same Suno embed (`https://suno.com/embed/<the same clip id>`; a
    ///   query is allowed so a reload or bot check on the same page still works).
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

    /// `url` is the Suno embed page of the same clip as `embed`.
    static func isSameEmbed(_ url: URL, as embed: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "https", parts.host?.lowercased() == SunoLinks.host,
              parts.port == nil, parts.user == nil, parts.password == nil,
              let id = SunoLinks.clipID(inPath: parts.path, kind: "embed"),
              let expected = SunoLinks.clipID(inPath: embed.path, kind: "embed") else { return false }
        return id == expected
    }

    /// A top-level answer the player can't show (the song was taken down, Suno is down).
    static func responseFails(statusCode: Int?, isMainFrame: Bool) -> Bool {
        guard isMainFrame, let statusCode else { return false }
        return statusCode >= 400
    }

    /// What a load error means for the card: nil when it is ours (a navigation we blocked or
    /// cancelled), else failed, saying offline when the device has no connection.
    static func phase(after error: Error) -> SunoEmbedPhase? {
        let error = error as NSError
        if error.domain == NSURLErrorDomain {
            if error.code == NSURLErrorCancelled { return nil }
            return .failed(offline: offlineCodes.contains(error.code))
        }
        // WebKitErrorFrameLoadInterruptedByPolicyChange: a navigation the policy blocked.
        if error.domain == WKErrorDomain || error.domain == "WebKitErrorDomain", error.code == 102 {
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
}

@MainActor
final class SunoEmbedModel: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published private(set) var phase: SunoEmbedPhase = .idle
    let embedURL: URL
    private var webViewStorage: WKWebView?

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
        case .loading, .ready: break
        }
    }

    func retry() { load() }

    private func load() {
        phase = .loading
        #if DEBUG
        if AISongUITestScenario.current == .embed {
            // UI tests never reach Suno: a local page stands in, at the embed's own address, so
            // the navigation policy still decides it.
            webView.loadHTMLString(Self.uiTestPage, baseURL: embedURL)
            return
        }
        #endif
        webView.load(URLRequest(url: embedURL, cachePolicy: .useProtocolCachePolicy, timeoutInterval: 30))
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
        Self.stopAll(except: self)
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
        if SunoEmbedPolicy.responseFails(statusCode: status, isMainFrame: navigationResponse.isForMainFrame) {
            phase = .failed(offline: false)
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if phase == .loading { phase = .ready }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        if let next = SunoEmbedPolicy.phase(after: error), phase == .loading { phase = next }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        if let next = SunoEmbedPolicy.phase(after: error), phase == .loading { phase = next }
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
        case .ready:
            EmptyView()
        }
    }
}
