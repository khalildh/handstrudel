import SwiftUI

/// The one-line hooks other screens call (docs/listen.md section 8). Each renders nothing
/// unless its switch is on, so with Listen off the app looks and behaves as before.
@MainActor
enum ListenHooks {
    /// The Feed header's headphones button (`listen.enabled`).
    static func headerButton(host: String, auth: AuthManager, beforeOpen: @escaping () -> Void = {}) -> some View {
        ListenOpenButton(host: host, auth: auth, beforeOpen: beforeOpen, style: .icon)
    }

    /// "Listen" in the Feed options menu (`listen.enabled`).
    static func optionsMenuItem(host: String, auth: AuthManager, beforeOpen: @escaping () -> Void = {}) -> some View {
        ListenOpenButton(host: host, auth: auth, beforeOpen: beforeOpen, style: .menuItem)
    }

    /// "Play tracks" on a profile: the creator's tracks inside Listen (`listen.enabled`).
    static func playTracksButton(creator: UUID, username: String?, host: String, auth: AuthManager) -> some View {
        ListenPlayTracksButton(creator: creator, username: username, host: host, auth: auth)
    }

    /// "Listen" in the owner's post menu (`listen.creator_controls` or `listen.enabled`).
    static func postMenuItem(video: Video, host: String) -> some View {
        ListenPostMenuItem(video: video, host: host)
    }

    /// "Listen" in the account settings menu (`listen.creator_controls` or `listen.enabled`).
    static func settingsRow(host: String) -> some View {
        ListenSettingsRow(host: host)
    }

    /// Forwards a start from inside Listen to a host that has only the sound and play-along paths.
    static func forward(_ start: PerformanceStart, trySound: (SoundSetup) -> Void, playAlong: (Video) -> Void) {
        switch start {
        case .preset(let sound): trySound(sound)
        case .backing(let video): playAlong(video)
        case .learn(let request):
            request.send()
            trySound(request.setup)
        case .reply(let request):
            request.send()
            trySound(request.setup)
        }
    }

    /// The gates the hooks' bodies use, so tests can check them without rendering views.
    static func showsEntryPoints(_ config: RemoteConfig) -> Bool { config.listenEnabled }

    static func showsSettingsRow(_ config: RemoteConfig) -> Bool { config.listenCreatorControls }

    /// Only a post that can be a track gets the item: a hidden post is never in Listen (D1).
    static func showsPostItem(for video: Video, config: RemoteConfig) -> Bool {
        config.listenCreatorControls && video.hidden != true
    }

    /// The header icon is dropped at accessibility text sizes in compact width, where the
    /// header row has no room for it; the labelled options-menu item still opens Listen.
    static func showsHeaderIcon(typeSize: DynamicTypeSize, sizeClass: UserInterfaceSizeClass?) -> Bool {
        !(typeSize.isAccessibilitySize && sizeClass == .compact)
    }

    /// What Listen changed, applied to the feed when it closes: likes, and reported posts and
    /// blocked creators removed the way the feed's own Report and Block remove them.
    static func apply(_ changes: ListenCloseChanges, to model: FeedModel) {
        applyLikes(changes.likes, to: &model.videos)
        for creator in changes.blockedCreators { model.removeBlockedAuthor(creator) }
        guard !changes.reported.isEmpty else { return }
        let currentID = model.currentVideoID
        model.videos.removeAll { changes.reported.contains($0.id) }
        model.current = model.videos.firstIndex(where: { $0.id == currentID }) ?? min(model.current, max(model.videos.count - 1, 0))
    }

    /// Likes made in Listen, applied to a host's loaded posts when Listen closes.
    static func applyLikes(_ changes: [UUID: ListenLikeChange], to videos: inout [Video]) {
        guard !changes.isEmpty else { return }
        for index in videos.indices {
            guard let change = changes[videos[index].id] else { continue }
            videos[index].likedByMe = change.liked
            videos[index].likeCount = change.count
        }
    }
}

extension View {
    /// Lets this screen present Listen. Only the host Listen was opened from presents it, so
    /// there is one Listen at a time. `onStart` receives Play along / Try sound from "View post"
    /// after Listen has closed; nil hides those buttons.
    @MainActor
    func listenHost(id: String, auth: AuthManager, onStart: ((PerformanceStart) -> Void)?,
                    onListenClose: ((ListenCloseChanges) -> Void)? = nil) -> some View {
        modifier(ListenHostModifier(id: id, auth: auth, onStart: onStart, onListenClose: onListenClose))
    }
}

struct ListenHostModifier: ViewModifier {
    @ObservedObject var presence = ListenPresence.shared
    let id: String
    @ObservedObject var auth: AuthManager
    let onStart: ((PerformanceStart) -> Void)?
    let onListenClose: ((ListenCloseChanges) -> Void)?

    init(id: String, auth: AuthManager, onStart: ((PerformanceStart) -> Void)?,
         onListenClose: ((ListenCloseChanges) -> Void)?) {
        self.id = id
        self.auth = auth
        self.onStart = onStart
        self.onListenClose = onListenClose
    }

    func body(content: Content) -> some View {
        content
            .fullScreenCover(isPresented: coverBinding, onDismiss: {
                let changes = presence.takeCloseChanges()
                if !changes.isEmpty { onListenClose?(changes) }
                presence.coverDidDismiss()
            }) {
                ListenView(presence: presence, player: presence.player, auth: auth, onStart: onStart)
            }
            .sheet(item: postBinding) { target in
                ListenPostSheet(video: target.video, auth: auth, service: presence.service)
                    .socialFormSheet()
            }
            .sheet(isPresented: settingsBinding) {
                ListenSettingsView(auth: auth, service: presence.service)
                    .socialFormSheet()
            }
            .onChange(of: auth.userId) { user in
                if presence.hostID == id { presence.setViewer(user) }
            }
    }

    private var coverBinding: Binding<Bool> {
        Binding(get: { presence.isPresented && presence.hostID == id },
                set: { shown in if !shown && presence.hostID == id { presence.close() } })
    }

    private var postBinding: Binding<ListenPostTarget?> {
        Binding(get: { presence.postTarget?.host == id ? presence.postTarget : nil },
                set: { target in if target == nil, presence.postTarget?.host == id { presence.postTarget = nil } })
    }

    private var settingsBinding: Binding<Bool> {
        Binding(get: { presence.settingsHost == id },
                set: { shown in if !shown, presence.settingsHost == id { presence.settingsHost = nil } })
    }
}

struct ListenOpenButton: View {
    enum Style { case icon, menuItem }

    @ObservedObject var config = RemoteConfig.shared
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.horizontalSizeClass) private var sizeClass
    let host: String
    @ObservedObject var auth: AuthManager
    let beforeOpen: () -> Void
    let style: Style

    init(host: String, auth: AuthManager, beforeOpen: @escaping () -> Void, style: Style) {
        self.host = host
        self.auth = auth
        self.beforeOpen = beforeOpen
        self.style = style
    }

    var body: some View {
        if ListenHooks.showsEntryPoints(config) {
            switch style {
            case .icon where ListenHooks.showsHeaderIcon(typeSize: typeSize, sizeClass: sizeClass):
                Button(action: open) {
                    Image(systemName: "headphones").font(.system(size: 18, weight: .semibold)).frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .hoverHighlight()
                .accessibilityLabel(ListenText.openButtonLabel)
                .accessibilityIdentifier("listen-open")
            case .icon:
                EmptyView()
            case .menuItem:
                Button(action: open) {
                    Label(ListenText.openButtonLabel, systemImage: "headphones")
                }
                .accessibilityIdentifier("listen-options-item")
            }
        }
    }

    private func open() {
        beforeOpen()
        ListenPresence.shared.open(.browse, host: host, viewer: auth.userId)
    }
}

struct ListenPlayTracksButton: View {
    @ObservedObject var config = RemoteConfig.shared
    let creator: UUID
    let username: String?
    let host: String
    @ObservedObject var auth: AuthManager

    init(creator: UUID, username: String?, host: String, auth: AuthManager) {
        self.creator = creator
        self.username = username
        self.host = host
        self.auth = auth
    }

    var body: some View {
        if ListenHooks.showsEntryPoints(config) {
            Button {
                ListenPresence.shared.open(.creator(creator, username: username), host: host, viewer: auth.userId)
            } label: {
                Label(ListenText.playTracks, systemImage: "headphones")
            }
            .buttonStyle(ProfileActionStyle())
            .accessibilityIdentifier("profile-play-tracks")
        }
    }
}

struct ListenPostMenuItem: View {
    @ObservedObject var config = RemoteConfig.shared
    let video: Video
    let host: String

    var body: some View {
        if ListenHooks.showsPostItem(for: video, config: config) {
            Button {
                ListenPresence.shared.openPostSheet(video, host: host)
            } label: {
                Label(ListenText.postMenuItem, systemImage: "headphones")
            }
            .accessibilityIdentifier("listen-post-item")
        }
    }
}

struct ListenSettingsRow: View {
    @ObservedObject var config = RemoteConfig.shared
    let host: String

    var body: some View {
        if ListenHooks.showsSettingsRow(config) {
            Button {
                ListenPresence.shared.openSettings(host: host)
            } label: {
                Label(ListenText.settingsRow, systemImage: "headphones")
            }
            .accessibilityIdentifier("listen-settings-row")
        }
    }
}

// MARK: - One-time "Your posts are in Listen" notice

/// Creators are in Listen by default, so each signed-in creator with at least one public post
/// is told once, on this device, the first time Listen is on for them. Remembered per user id.
@MainActor
enum ListenIncludedNotice {
    static let defaultsKeyPrefix = "listenIncludedNoticeShown."

    static func defaultsKey(for user: UUID) -> String {
        defaultsKeyPrefix + user.uuidString.lowercased()
    }

    static func wasShown(to user: UUID, defaults: UserDefaults = .standard) -> Bool {
        defaults.bool(forKey: defaultsKey(for: user))
    }

    static func markShown(to user: UUID, defaults: UserDefaults = .standard) {
        defaults.set(true, forKey: defaultsKey(for: user))
    }

    /// The rule (docs/listen.md 3.2, contract `notice_cases`): Listen on, signed in, at least one post,
    /// not shown to this user yet, and not capturing.
    static func decide(enabled: Bool, signedIn: Bool, hasPosts: Bool, shownForUser: Bool, capturing: Bool) -> Bool {
        enabled && signedIn && hasPosts && !shownForUser && !capturing
    }

    /// `decide` with this device's memory; a failed probe (`hasPosts == nil`) is not "yes".
    static func shouldShow(enabled: Bool, user: UUID?, hasPosts: Bool?, capturing: Bool = false,
                           defaults: UserDefaults = .standard) -> Bool {
        decide(enabled: enabled, signedIn: user != nil, hasPosts: hasPosts == true,
               shownForUser: user.map { wasShown(to: $0, defaults: defaults) } ?? false, capturing: capturing)
    }

    /// Asks the server about posts only when the notice could still show. When it returns true the
    /// notice is marked shown, so the caller must present it right away.
    static func check(enabled: Bool, user: UUID?, service: ListenServicing,
                      defaults: UserDefaults = .standard) async -> Bool {
        guard enabled, let user, !wasShown(to: user, defaults: defaults) else { return false }
        let hasPosts = await service.hasAnyPosts(user: user)
        guard !Task.isCancelled, shouldShow(enabled: enabled, user: user, hasPosts: hasPosts, defaults: defaults) else {
            return false
        }
        markShown(to: user, defaults: defaults)
        return true
    }
}

extension View {
    /// Shows the one-time notice on this screen while `isCalm` (visible, nothing else presented,
    /// not capturing). "Settings" opens Listen settings through this screen's `listenHost(id: host)`.
    @MainActor
    func listenIncludedNotice(host: String, auth: AuthManager, isCalm: Bool) -> some View {
        modifier(ListenIncludedNoticeModifier(host: host, auth: auth, isCalm: isCalm))
    }
}

@MainActor
struct ListenIncludedNoticeModifier: ViewModifier {
    private struct Trigger: Equatable {
        let enabled: Bool
        let user: UUID?
        let calm: Bool
    }

    @ObservedObject var config = RemoteConfig.shared
    let host: String
    @ObservedObject var auth: AuthManager
    let isCalm: Bool
    @State private var showing = false

    init(host: String, auth: AuthManager, isCalm: Bool) {
        self.host = host
        self.auth = auth
        self.isCalm = isCalm
    }

    func body(content: Content) -> some View {
        content
            .task(id: Trigger(enabled: config.listenEnabled, user: auth.userId, calm: isCalm)) {
                guard isCalm, config.listenEnabled, auth.userId != nil, !showing else { return }
                // Never during launch: let the screen settle first. A change cancels this.
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                guard !Task.isCancelled else { return }
                if await ListenIncludedNotice.check(enabled: config.listenEnabled, user: auth.userId,
                                                    service: ListenPresence.shared.service) {
                    showing = true
                }
            }
            .alert(ListenText.includedNoticeTitle, isPresented: $showing) {
                Button(ListenText.includedNoticeSettings) {
                    // Present the settings sheet once the alert has gone.
                    Task { @MainActor in
                        try? await Task.sleep(nanoseconds: 400_000_000)
                        ListenPresence.shared.openSettings(host: host)
                    }
                }
                Button(ListenText.includedNoticeOK, role: .cancel) {}
            } message: {
                Text(ListenText.includedNoticeBody)
            }
    }
}
