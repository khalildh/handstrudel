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
                    onListenClose: (([UUID: ListenLikeChange]) -> Void)? = nil) -> some View {
        modifier(ListenHostModifier(id: id, auth: auth, onStart: onStart, onListenClose: onListenClose))
    }
}

struct ListenHostModifier: ViewModifier {
    @ObservedObject var presence = ListenPresence.shared
    let id: String
    @ObservedObject var auth: AuthManager
    let onStart: ((PerformanceStart) -> Void)?
    let onListenClose: (([UUID: ListenLikeChange]) -> Void)?

    init(id: String, auth: AuthManager, onStart: ((PerformanceStart) -> Void)?,
         onListenClose: (([UUID: ListenLikeChange]) -> Void)?) {
        self.id = id
        self.auth = auth
        self.onStart = onStart
        self.onListenClose = onListenClose
    }

    func body(content: Content) -> some View {
        content
            .fullScreenCover(isPresented: coverBinding, onDismiss: {
                let changes = presence.takeLikeChanges()
                if !changes.isEmpty { onListenClose?(changes) }
                presence.coverDidDismiss()
            }) {
                ListenView(presence: presence, player: presence.player, auth: auth, onStart: onStart)
            }
            .sheet(item: postBinding) { target in
                ListenPostSheet(video: target.video, auth: auth, service: presence.service)
            }
            .sheet(isPresented: settingsBinding) {
                ListenSettingsView(auth: auth, service: presence.service)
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
        if config.listenEnabled {
            switch style {
            case .icon:
                Button(action: open) {
                    Image(systemName: "headphones").font(.system(size: 18, weight: .semibold)).frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(ListenText.openButtonLabel)
                .accessibilityIdentifier("listen-open")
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
        if config.listenEnabled {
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
        if config.listenCreatorControls {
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
        if config.listenCreatorControls {
            Button {
                ListenPresence.shared.openSettings(host: host)
            } label: {
                Label(ListenText.settingsRow, systemImage: "headphones")
            }
            .accessibilityIdentifier("listen-settings-row")
        }
    }
}
