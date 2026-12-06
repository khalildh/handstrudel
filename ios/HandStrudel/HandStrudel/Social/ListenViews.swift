import SwiftUI

// The Listen screens (docs/listen.md 3.1, 3.4, 3.5, 3.7). One full-screen cover per app,
// presented by the host it was opened from (`.listenHost`). Lists and the mini player use a
// 640 pt readable width on iPad.
// TODO(ipad/native): use .readableWidth()

enum ListenLayout {
    static let readableWidth: CGFloat = 640
}

/// What an empty list's button does.
enum ListenEmptyAction: Equatable {
    case seeLatest, browseTop, signIn, openSettings
}

extension ListenEmptyState {
    var title: String {
        switch self {
        case .top: return ListenText.emptyTopTitle
        case .latest: return ListenText.emptyTitle
        case .followingNone: return ListenText.followingNoneBody
        case .followingNoTracks: return ListenText.emptyFollowingTitle
        case .signedOut: return ListenText.signedOutFollowing
        case .creator: return ListenText.creatorEmpty
        case .creatorOwn: return ListenText.creatorEmptyOwn
        }
    }

    var detail: String? {
        self == .latest ? ListenText.emptyBody : nil
    }

    var button: (title: String, action: ListenEmptyAction)? {
        switch self {
        case .top: return (ListenText.seeLatest, .seeLatest)
        case .followingNoTracks: return (ListenText.browseTop, .browseTop)
        case .signedOut: return (ListenText.signIn, .signIn)
        case .creatorOwn: return (ListenText.openSettings, .openSettings)
        case .latest, .creator, .followingNone: return nil
        }
    }
}

struct ListenView: View {
    static let signInReason = "Sign in to save performances and join the community."

    @ObservedObject var presence: ListenPresence
    @ObservedObject var player: ListenPlayer
    @ObservedObject var auth: AuthManager
    let onStart: ((PerformanceStart) -> Void)?
    @Environment(\.studioPalette) private var palette
    @Environment(\.scenePhase) private var scenePhase
    @State private var signIn = false
    @State private var showSettings = false

    var body: some View {
        NavigationStack(path: $presence.path) {
            root
                .navigationDestination(for: ListenCreatorRoute.self) { route in
                    ListenCreatorScreen(route: route, list: presence.list(.creator(route.id)), presence: presence,
                                        player: player, auth: auth, signIn: { signIn = true },
                                        openSettings: { showSettings = true })
                }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if !presence.isOff {
                ListenMiniPlayer(player: player) { presence.showsPlayer = true }
            }
        }
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        .onChange(of: scenePhase) { phase in player.scenePhaseChanged(phase) }
        .sheet(isPresented: $presence.showsPlayer) {
            ListenFullPlayer(presence: presence, player: player, auth: auth, onStart: onStart)
                .presentationDetents([.large])
        }
        .sheet(isPresented: $signIn) { SignInView(auth: auth, reason: Self.signInReason) }
        .sheet(isPresented: $showSettings) { ListenSettingsView(auth: auth, service: presence.service) }
    }

    @ViewBuilder private var root: some View {
        if presence.isOff {
            ListenOffView { presence.close() }
                .navigationTitle(ListenText.title)
                .navigationBarTitleDisplayMode(.inline)
        } else {
            ListenBrowseScreen(presence: presence, player: player, signIn: { signIn = true })
        }
    }
}

private struct ListenModePicker: View {
    @Environment(\.studioPalette) private var palette
    @Binding var mode: ListenMode

    var body: some View {
        HStack(spacing: 4) {
            ForEach(ListenMode.segments, id: \.self) { option in
                Button { mode = option } label: {
                    Text(option.title)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundStyle(mode == option ? palette.ink : palette.muted)
                        .background(mode == option ? palette.surface : Color.clear, in: RoundedRectangle(cornerRadius: 10))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("listen-mode-\(option.rawValue)")
                .accessibilityAddTraits(mode == option ? .isSelected : [])
            }
        }
        .padding(3)
        .background(palette.surface.opacity(0.42), in: RoundedRectangle(cornerRadius: 13))
    }
}

private struct ListenBrowseScreen: View {
    @ObservedObject var presence: ListenPresence
    let player: ListenPlayer
    let signIn: () -> Void

    var body: some View {
        ListenListContent(list: presence.list(.segment(presence.mode)), presence: presence, player: player,
                          signIn: signIn, openSettings: {}) {
            ListenModePicker(mode: $presence.mode)
        }
        .id(presence.mode)
        .navigationTitle(ListenText.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button(ListenText.close) { presence.close() }
                    .accessibilityIdentifier("listen-close")
            }
        }
    }
}

/// A list of tracks with paging, pull to refresh and its empty, error and loading states.
private struct ListenListContent<Header: View>: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var list: ListenList
    let presence: ListenPresence
    @ObservedObject var player: ListenPlayer
    let signIn: () -> Void
    let openSettings: () -> Void
    @ViewBuilder let header: () -> Header

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 2) {
                header()
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                content
            }
            .frame(maxWidth: ListenLayout.readableWidth)
            .frame(maxWidth: .infinity)
            .padding(.bottom, 12)
        }
        .refreshable { await list.refresh() }
        .task(id: ObjectIdentifier(list)) { await list.loadIfNeeded() }
    }

    @ViewBuilder private var content: some View {
        if list.tracks.isEmpty {
            switch list.phase {
            case .idle, .loading:
                ProgressView()
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 40)
            case .failed:
                ListenMessageView(title: ListenText.errorTitle, detail: ListenText.errorBody,
                                  buttonTitle: ListenText.tryAgain, identifier: "listen-error") {
                    Task { await list.refresh() }
                }
            case .off:
                // Normally the root shows this (the path is cleared when Listen goes off).
                ListenOffView { presence.close() }
            case .loaded, .signedOut:
                emptyMessage(list.emptyState)
            }
        } else {
            ForEach(list.tracks) { track in
                row(track)
            }
            if list.loadingMore {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 12)
            }
        }
    }

    private func emptyMessage(_ state: ListenEmptyState) -> some View {
        ListenMessageView(title: state.title, detail: state.detail, buttonTitle: state.button?.title,
                          identifier: "listen-empty") {
            if let action = state.button?.action { perform(action) }
        }
    }

    private func row(_ track: ListenTrack) -> some View {
        let isCurrent = player.current?.id == track.id
        let failed = player.failedIDs.contains(track.id)
        return Button {
            presence.play(track, in: list)
        } label: {
            ListenTrackRow(track: track, isCurrent: isCurrent, isPlaying: isCurrent && player.playing, failed: failed)
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(track.rowLabel(playing: isCurrent && player.playing, noSound: failed))
        .accessibilityIdentifier("listen-row-\(track.id.uuidString.lowercased())")
        .onAppear { list.rowAppeared(track) }
    }

    private func perform(_ action: ListenEmptyAction) {
        switch action {
        case .seeLatest: presence.mode = .latest
        case .browseTop: presence.mode = .top
        case .signIn: signIn()
        case .openSettings: openSettings()
        }
    }
}

private struct ListenTrackRow: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dynamicTypeSize) private var typeSize
    let track: ListenTrack
    let isCurrent: Bool
    let isPlaying: Bool
    let failed: Bool

    var body: some View {
        HStack(spacing: 12) {
            ListenArtwork(url: track.thumbURL)
                .frame(width: 48, height: 48)
                .clipShape(RoundedRectangle(cornerRadius: 8))
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: track.title)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(isCurrent ? palette.accent : palette.ink)
                    .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                Text(verbatim: "@\(track.username)")
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .lineLimit(1)
                if failed {
                    Label(ListenText.noSound, systemImage: "speaker.slash")
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if isCurrent { ListenPlayingBars(animating: isPlaying) }
            if let duration = track.durationText {
                Text(duration)
                    .font(.subheadline.monospacedDigit())
                    .foregroundStyle(palette.muted)
            }
        }
        .frame(minHeight: 56)
        .opacity(failed ? 0.5 : 1)
        .contentShape(Rectangle())
    }
}

struct ListenArtwork: View {
    @Environment(\.studioPalette) private var palette
    let url: URL?

    var body: some View {
        ZStack {
            palette.surface
            Image(systemName: "waveform").foregroundStyle(palette.accent.opacity(0.8))
            if let url {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        Color.clear
                    }
                }
            }
        }
        .clipped()
        .accessibilityHidden(true)
    }
}

/// The current row's playing indicator; static with Reduce Motion or when paused.
private struct ListenPlayingBars: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let animating: Bool
    @State private var raised = false

    var body: some View {
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(0..<3, id: \.self) { bar in
                RoundedRectangle(cornerRadius: 1)
                    .fill(palette.accent)
                    .frame(width: 3, height: height(bar))
            }
        }
        .frame(width: 15, height: 14, alignment: .bottom)
        .onAppear(perform: update)
        .onChange(of: animating) { _ in update() }
        .accessibilityHidden(true)
    }

    private func height(_ bar: Int) -> CGFloat {
        let resting: [CGFloat] = [8, 13, 6]
        let moving: [CGFloat] = [13, 5, 11]
        return raised ? moving[bar] : resting[bar]
    }

    private func update() {
        guard animating, !reduceMotion else {
            raised = false
            return
        }
        withAnimation(.easeInOut(duration: 0.45).repeatForever(autoreverses: true)) { raised = true }
    }
}

private struct ListenMessageView: View {
    @Environment(\.studioPalette) private var palette
    let title: String
    let detail: String?
    let buttonTitle: String?
    let identifier: String
    let action: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "headphones")
                .font(.system(size: 36))
                .foregroundStyle(palette.accent)
                .accessibilityHidden(true)
            Text(title)
                .font(.title3.bold())
                .multilineTextAlignment(.center)
            if let detail {
                Text(detail)
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .multilineTextAlignment(.center)
            }
            if let buttonTitle {
                Button(buttonTitle, action: action)
                    .buttonStyle(StudioActionStyle())
            }
        }
        .padding(24)
        .frame(maxWidth: 420)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }
}

/// `LISTEN_OFF` while open: the switch was turned off.
private struct ListenOffView: View {
    @Environment(\.studioPalette) private var palette
    let close: () -> Void

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "headphones")
                .font(.system(size: 40))
                .foregroundStyle(palette.muted)
                .accessibilityHidden(true)
            Text(ListenText.offTitle)
                .font(.title3.bold())
                .multilineTextAlignment(.center)
            Button(ListenText.close, action: close)
                .buttonStyle(StudioActionStyle())
                .frame(maxWidth: 320)
                // The off root has no toolbar, so this is Listen's Close.
                .accessibilityIdentifier("listen-close")
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("listen-off")
    }
}

/// One creator's tracks, newest first, with Follow.
private struct ListenCreatorScreen: View {
    @Environment(\.studioPalette) private var palette
    let route: ListenCreatorRoute
    @ObservedObject var list: ListenList
    @ObservedObject var presence: ListenPresence
    let player: ListenPlayer
    @ObservedObject var auth: AuthManager
    let signIn: () -> Void
    let openSettings: () -> Void
    @State private var following = false
    @State private var changingFollow = false
    @State private var followError: String?
    @State private var followSignIn = false

    private var username: String { route.username ?? list.tracks.first?.username ?? "" }

    var body: some View {
        ListenListContent(list: list, presence: presence, player: player, signIn: signIn, openSettings: openSettings) {
            header
        }
        .navigationTitle(username.isEmpty ? ListenText.title : "@\(username)")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button(ListenText.close) { presence.close() }
            }
        }
        .task(id: "\(route.id.uuidString)|\(auth.userId?.uuidString ?? "-")") { await loadFollow() }
        .sheet(isPresented: $followSignIn) { SignInView(auth: auth, reason: ListenText.followSignInReason) }
    }

    private var header: some View {
        let first = list.tracks.first
        let name = first?.displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return HStack(spacing: 12) {
            ListenArtwork(url: first?.avatarKey.flatMap { $0.isEmpty ? nil : SocialConfig.mediaURL($0) })
                .frame(width: 52, height: 52)
                .clipShape(Circle())
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: name.isEmpty ? username : name)
                    .font(.headline)
                    .lineLimit(2)
                if !username.isEmpty {
                    Text(verbatim: "@\(username)")
                        .font(.subheadline)
                        .foregroundStyle(palette.muted)
                }
                if let followError {
                    Text(followError).font(.caption).foregroundStyle(palette.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if auth.userId != route.id {
                Button(action: toggleFollow) {
                    Text(following ? ListenText.followingButton : ListenText.follow)
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 14)
                        .frame(minHeight: 44)
                        .foregroundStyle(following ? palette.ink : palette.onAccent)
                        .background(following ? palette.surface : palette.accent, in: Capsule())
                }
                .buttonStyle(.plain)
                .disabled(changingFollow)
                .accessibilityIdentifier("listen-creator-follow")
            }
        }
    }

    private func loadFollow() async {
        guard let user = auth.userId, user != route.id else {
            following = false
            return
        }
        let result = await presence.service.isFollowing(route.id, user: user)
        if !Task.isCancelled, !changingFollow { following = result }
    }

    private func toggleFollow() {
        guard let user = auth.userId, !auth.needsProfileSetup else {
            followSignIn = true
            return
        }
        let target = !following
        changingFollow = true
        followError = nil
        Task {
            defer { changingFollow = false }
            do {
                try await presence.service.setFollowing(target, creator: route.id, user: user)
                following = target
            } catch {
                followError = "Couldn't update your follows."
            }
        }
    }
}

/// Docked above the bottom safe area on every Listen screen once something has played.
private struct ListenMiniPlayer: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var player: ListenPlayer
    let open: () -> Void

    var body: some View {
        if let track = player.current {
            VStack(spacing: 0) {
                progress
                if player.error != nil {
                    HStack {
                        Text(ListenText.playFailed).font(.footnote.weight(.semibold))
                        Spacer(minLength: 8)
                        Button(ListenText.tryAgain) { player.play() }
                            .font(.footnote.weight(.semibold))
                            .frame(minHeight: 44)
                    }
                    .padding(.horizontal, 14)
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("listen-play-error")
                }
                HStack(spacing: 6) {
                    Button(action: open) {
                        HStack(spacing: 10) {
                            ListenArtwork(url: track.thumbURL)
                                .frame(width: 44, height: 44)
                                .clipShape(RoundedRectangle(cornerRadius: 7))
                            VStack(alignment: .leading, spacing: 1) {
                                Text(verbatim: track.title)
                                    .font(.subheadline.weight(.semibold))
                                    .lineLimit(1)
                                Text(verbatim: "@\(track.username)")
                                    .font(.caption)
                                    .foregroundStyle(palette.muted)
                                    .lineLimit(1)
                            }
                            Spacer(minLength: 0)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(track.title), by @\(track.username)")
                    .accessibilityHint(ListenText.openPlayerHint)
                    .accessibilityIdentifier("listen-mini")
                    Button { player.togglePlay() } label: {
                        Image(systemName: player.playing ? "pause.fill" : "play.fill")
                            .font(.title3)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(player.playing ? ListenText.pause : ListenText.play)
                    .accessibilityIdentifier("listen-mini-play")
                    Button { player.next() } label: {
                        Image(systemName: "forward.fill")
                            .font(.title3)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(ListenText.next)
                    .accessibilityIdentifier("listen-mini-next")
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
            }
            .frame(maxWidth: ListenLayout.readableWidth)
            .frame(maxWidth: .infinity)
            .background(.bar)
        }
    }

    private var progress: some View {
        let total = player.duration ?? 0
        let fraction = total > 0 ? min(1, max(0, player.position / total)) : 0
        return GeometryReader { geometry in
            Rectangle()
                .fill(palette.accent)
                .frame(width: geometry.size.width * fraction, alignment: .leading)
        }
        .frame(height: 2)
        .accessibilityHidden(true)
    }
}

/// The full player sheet. Report, Block, sign-in and "View post" are hosted here, so they show
/// above Listen.
private struct ListenFullPlayer: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var presence: ListenPresence
    @ObservedObject var player: ListenPlayer
    @ObservedObject var auth: AuthManager
    let onStart: ((PerformanceStart) -> Void)?
    @State private var viewing: Video?
    @State private var loadingPost = false
    @State private var reporting: ListenTrack?
    @State private var blocking: ListenTrack?
    @State private var signIn = false
    @State private var message: String?
    @State private var scrubbing = false
    @State private var scrubValue: Double = 0

    var body: some View {
        Group {
            if let track = player.current {
                content(track)
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        .fullScreenCover(item: $viewing) { video in
            CreatorVideoView(video: video, auth: auth, onPlayAlong: playAlongAction, onTrySound: trySoundAction)
        }
        .sheet(isPresented: $signIn) { SignInView(auth: auth, reason: ListenView.signInReason) }
        .confirmationDialog("Report this post", isPresented: Binding(
            get: { reporting != nil }, set: { if !$0 { reporting = nil } }), titleVisibility: .visible,
                            presenting: reporting) { track in
            ForEach(FeedService.ReportReason.allCases) { reason in
                Button(reason.rawValue) { report(track, reason: reason) }
            }
        } message: { _ in
            Text("Reports are anonymous. Posts with several reports are hidden while we review them.")
        }
        .confirmationDialog("Block this creator?", isPresented: Binding(
            get: { blocking != nil }, set: { if !$0 { blocking = nil } }), titleVisibility: .visible,
                            presenting: blocking) { track in
            Button("Block @\(track.username)", role: .destructive) { block(track) }
        }
    }

    private func content(_ track: ListenTrack) -> some View {
        ScrollView {
            VStack(spacing: 18) {
                HStack {
                    Button { dismiss() } label: {
                        Image(systemName: "chevron.down")
                            .font(.headline)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("Close player")
                    .accessibilityIdentifier("listen-player-close")
                    Spacer()
                    Menu {
                        Button { requireSignIn { reporting = track } } label: {
                            Label("Report post", systemImage: "flag")
                        }
                        Button(role: .destructive) { requireSignIn { blocking = track } } label: {
                            Label("Block @\(track.username)", systemImage: "hand.raised")
                        }
                    } label: {
                        Image(systemName: "ellipsis")
                            .font(.headline)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("More")
                    .accessibilityIdentifier("listen-player-more")
                }
                .buttonStyle(.plain)
                artwork(track)
                VStack(spacing: 6) {
                    Text(verbatim: track.title)
                        .font(.title2.bold())
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                    Button {
                        presence.push(track.userId, username: track.username)
                    } label: {
                        Text(verbatim: "@\(track.username)")
                            .font(.headline)
                            .frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("listen-player-creator")
                    if let instrument = track.instrumentName {
                        Text(verbatim: instrument)
                            .font(.subheadline)
                            .foregroundStyle(palette.muted)
                    }
                }
                scrubber
                transport
                HStack(spacing: 10) {
                    Button { like(track) } label: {
                        Label(track.likeCount.formatted(), systemImage: track.likedByMe ? "heart.fill" : "heart")
                    }
                    .buttonStyle(ProfileActionStyle())
                    .accessibilityLabel(track.likedByMe ? ListenText.unlike : ListenText.like)
                    .accessibilityValue("\(track.likeCount.formatted()) likes")
                    .accessibilityIdentifier("listen-player-like")
                    Button { viewPost(track) } label: {
                        Label(ListenText.viewPost, systemImage: "play.rectangle")
                    }
                    .buttonStyle(ProfileActionStyle())
                    .disabled(loadingPost)
                    .accessibilityIdentifier("listen-player-view-post")
                }
                if let message {
                    Text(message)
                        .font(.footnote)
                        .foregroundStyle(palette.muted)
                        .multilineTextAlignment(.center)
                }
            }
            .padding(20)
            .frame(maxWidth: ListenLayout.readableWidth)
            .frame(maxWidth: .infinity)
        }
        .accessibilityIdentifier("listen-player")
    }

    private func artwork(_ track: ListenTrack) -> some View {
        ZStack {
            ListenArtwork(url: track.thumbURL)
                .blur(radius: 30)
                .opacity(0.6)
            ListenArtwork(url: track.thumbURL)
                .clipShape(RoundedRectangle(cornerRadius: 16))
                .padding(28)
        }
        .aspectRatio(1, contentMode: .fit)
        .frame(maxWidth: 380)
        .clipShape(RoundedRectangle(cornerRadius: 22))
        .accessibilityHidden(true)
    }

    private var scrubber: some View {
        let total = max(0, player.duration ?? 0)
        let upper = max(total, 0.1)
        let shown = min(scrubbing ? scrubValue : player.position, upper)
        return VStack(spacing: 4) {
            Slider(value: Binding(get: { shown }, set: { scrubValue = $0 }), in: 0...upper, onEditingChanged: { editing in
                if editing {
                    scrubValue = player.position
                    scrubbing = true
                } else {
                    player.seek(to: scrubValue)
                    scrubbing = false
                }
            })
            .disabled(total <= 0)
            .accessibilityLabel("Position")
            .accessibilityValue("\(ListenFormat.time(shown)) of \(ListenFormat.time(total))")
            .accessibilityAdjustableAction { direction in
                switch direction {
                case .increment: player.skip(by: ListenPlayer.scrubberStep)
                case .decrement: player.skip(by: -ListenPlayer.scrubberStep)
                @unknown default: break
                }
            }
            .accessibilityIdentifier("listen-player-scrubber")
            HStack {
                Text(ListenFormat.time(shown))
                Spacer()
                Text("-" + ListenFormat.time(max(0, total - shown)))
            }
            .font(.caption.monospacedDigit())
            .foregroundStyle(palette.muted)
            .accessibilityHidden(true)
        }
    }

    private var transport: some View {
        HStack(spacing: 28) {
            Button { player.previous() } label: {
                Image(systemName: "backward.fill").font(.title2).frame(width: 56, height: 56).contentShape(Rectangle())
            }
            .accessibilityLabel(ListenText.previous)
            .accessibilityIdentifier("listen-player-previous")
            Button { player.togglePlay() } label: {
                Image(systemName: player.playing ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 64))
                    .frame(width: 72, height: 72)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel(player.playing ? ListenText.pause : ListenText.play)
            .accessibilityIdentifier("listen-player-play")
            Button { player.next() } label: {
                Image(systemName: "forward.fill").font(.title2).frame(width: 56, height: 56).contentShape(Rectangle())
            }
            .accessibilityLabel(ListenText.next)
            .accessibilityIdentifier("listen-player-next")
        }
        .buttonStyle(.plain)
    }

    /// Play along / Try sound from "View post": Listen closes first, then the host starts.
    /// Without a start path they are nil, and the post hides those buttons.
    private var playAlongAction: ((Video) -> Void)? {
        guard let onStart else { return nil }
        let presence = presence
        return { video in
            viewing = nil
            presence.closeThen { onStart(.backing(video)) }
        }
    }

    private var trySoundAction: ((SoundSetup) -> Void)? {
        guard let onStart else { return nil }
        let presence = presence
        return { sound in
            viewing = nil
            presence.closeThen { onStart(.preset(sound)) }
        }
    }

    private func requireSignIn(_ action: () -> Void) {
        guard auth.userId != nil, !auth.needsProfileSetup else {
            signIn = true
            return
        }
        presence.setViewer(auth.userId)
        action()
    }

    private func like(_ track: ListenTrack) {
        requireSignIn {
            message = nil
            Task {
                do { try await presence.toggleLike(track) } catch { message = "Couldn't update your like. Try again." }
            }
        }
    }

    private func viewPost(_ track: ListenTrack) {
        player.pause()
        loadingPost = true
        message = nil
        Task {
            defer { loadingPost = false }
            do {
                if let video = try await presence.service.video(id: track.id) {
                    viewing = video
                } else {
                    presence.removeEverywhere { $0.id == track.id }
                    message = "This post is no longer available."
                }
            } catch {
                message = "Couldn't open this post. Check your connection and try again."
            }
        }
    }

    private func report(_ track: ListenTrack, reason: FeedService.ReportReason) {
        Task {
            do {
                try await presence.report(track, reason: reason)
                message = "Thanks — we'll review it within 24 hours"
            } catch {
                message = "Couldn't report this post. Try again."
            }
        }
    }

    private func block(_ track: ListenTrack) {
        Task {
            do {
                try await presence.block(track)
                message = "Blocked @\(track.username)"
            } catch {
                message = "Couldn't block this creator. Try again."
            }
        }
    }
}
