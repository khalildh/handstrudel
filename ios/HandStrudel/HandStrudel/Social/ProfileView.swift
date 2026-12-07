import ImageIO
import PhotosUI
import Supabase
import SwiftUI
import UniformTypeIdentifiers

@MainActor
final class AccountPortfolio: ObservableObject {
    let images = ProfileImageStore()
    @Published private(set) var videos: [Video] = []
    @Published private(set) var counts: FeedService.ProfileCounts?
    @Published private(set) var more = false
    @Published private(set) var failed = false
    @Published private(set) var isLoadingMore = false
    @Published private(set) var hasLoadedPage = false
    private var account: UUID?
    private var requestID = UUID()
    private var loading = false
    private let fetchPage: (UUID, Video?) async throws -> [Video]
    private let fetchCounts: (UUID) async -> FeedService.ProfileCounts

    init(fetchPage: @escaping (UUID, Video?) async throws -> [Video] = FeedService.ownerPage,
         fetchCounts: @escaping (UUID) async -> FeedService.ProfileCounts = { await FeedService.profileCounts(for: $0, owner: true) }) {
        self.fetchPage = fetchPage
        self.fetchCounts = fetchCounts
    }

    func selectAccount(_ id: UUID?) {
        guard account != id else { return }
        account = id
        images.clear()
        requestID = UUID()
        loading = false
        videos = []
        counts = nil
        more = false
        failed = false
        isLoadingMore = false
        hasLoadedPage = false
    }

    func load(for id: UUID, append: Bool = false) async {
        guard id == account, !append || (more && !loading) else { return }

        let request = UUID()
        requestID = request
        loading = true
        isLoadingMore = append
        failed = false
        defer {
            if request == requestID {
                loading = false
                isLoadingMore = false
            }
        }
        async let metrics: Void = updateCounts(for: id, request: request, skip: append)
        do {
            let page = try await fetchPage(id, append ? videos.last : nil)
            guard request == requestID, !Task.isCancelled else { return }
            if append {
                let ids = Set(videos.map(\.id))
                videos += page.filter { !ids.contains($0.id) }
            } else {
                videos = page
                hasLoadedPage = true
            }
            more = page.count == FeedService.pageSize
        } catch {
            if request == requestID && !Task.isCancelled { failed = true }
        }
        await metrics
    }

    private func updateCounts(for id: UUID, request: UUID, skip: Bool) async {
        guard !skip else { return }
        let result = await fetchCounts(id)
        guard request == requestID, !Task.isCancelled else { return }
        let cached = counts
        let posts = result.posts ?? cached?.posts
        let followers = result.followers ?? cached?.followers
        let following = result.following ?? cached?.following
        let likes = result.likesReceived ?? cached?.likesReceived
        let views = result.viewsReceived ?? cached?.viewsReceived
        counts = FeedService.ProfileCounts(posts: posts, followers: followers, following: following,
                                           likesReceived: likes, viewsReceived: views)
    }

    func remove(_ video: UUID, from id: UUID) {
        guard id == account else { return }
        if let post = videos.first(where: { $0.id == video }) {
            images.discard(.init(url: post.thumbURL, kind: .thumbnail))
        }
        videos.removeAll { $0.id == video }
    }
}

struct ProfileView: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var auth: AuthManager
    @ObservedObject var portfolio: AccountPortfolio
    @State private var playing: Video?
    @State private var pendingAction: (() -> Void)?
    @State private var confirmDeleteVideo: Video?
    @State private var confirmDeleteAccount = false
    @State private var showAccountDeletionFailure = false
    @State private var showSignIn = false
    @State private var showBlocked = false
    @State private var showAppearance = false
    @State private var showUsageAnalytics = false
    @State private var showNotifications = false
    @State private var showEdit = false
    @State private var deleteError = false

    let onMakeMusic: () -> Void
    let onTrySound: (SoundSetup) -> Void
    let onPlayAlong: (Video) -> Void
    @ObservedObject private var moderation = ModerationAccess.shared
    @ObservedObject private var remoteConfig = RemoteConfig.shared
    @State private var showModeration = false
    @Environment(\.layoutContext) private var layout

    /// Today's column in compact; in regular width 720 pt signed in, 640 pt otherwise, and the whole width in
    /// wide, where the account is two columns (docs/ipad-native.md, section 3.1).
    private var columnWidth: CGFloat? {
        guard layout.isRegular else { return 650 }
        guard hasProfile else { return 640 }
        return layout.isWide ? nil : 720
    }

    private var hasProfile: Bool {
        if let profile = auth.profile, profile.id == auth.userId, profile.username != nil, !auth.needsProfileSetup {
            return true
        }
        return false
    }

    /// Account settings, one array for the gear menu (compact) and the list (regular).
    @MainActor private var settingsItems: [AccountSettingsItem] {
        AccountSettings.items(
            signedIn: auth.isSignedIn, moderator: moderation.isModerator, regular: layout.isRegular,
            listen: ListenHooks.showsSettingsRow(remoteConfig),
            handlers: .init(appearance: { showAppearance = true },
                            analytics: { showUsageAnalytics = true },
                            notifications: { showNotifications = true },
                            store: { AppCommandRouter.shared.send(.openStore) },
                            blocked: { showBlocked = true },
                            signOut: { Task { await auth.signOut() } },
                            delete: { confirmDeleteAccount = true },
                            moderation: { showModeration = true },
                            listen: { ListenPresence.shared.openSettings(host: "profile") }))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            header
                .padding(.horizontal, layout.isWide && hasProfile ? layout.gutter : 21)
                .padding(.top, 9)
                .alert("Couldn't confirm account deletion", isPresented: $showAccountDeletionFailure) {
                    Button("OK", role: .cancel) {}
                } message: {
                    Text("Check your connection and try again. If the problem continues, choose Get help in Account settings.")
                }
            if let profile = auth.profile, profile.id == auth.userId, let username = profile.username, !auth.needsProfileSetup {
                content(profile, username: username)
                    .id(profile.id)
            } else if auth.isSignedIn && auth.profile == nil {
                if auth.isLoadingProfile {
                    ProgressView("Loading profile")
                        .frame(maxWidth: .infinity)
                        .padding(24)
                } else {
                    VStack(spacing: 12) {
                        Text("Couldn't load your profile.").foregroundStyle(palette.muted)
                        Button("Try again") { Task { await auth.refreshProfile() } }.buttonStyle(ProfileActionStyle())
                    }
                    .padding(24)
                }
                if layout.isRegular {
                    ScrollView {
                        AccountSettingsList(items: settingsItems).padding(.horizontal, 21).padding(.bottom, 24)
                    }
                }
            } else {
                signedOut
            }
        }
        .frame(maxWidth: columnWidth)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        .sheet(isPresented: $showSignIn) { SignInView(auth: auth).socialFormSheet() }
        .sheet(isPresented: $showBlocked) { BlockedUsersView(auth: auth).socialFormSheet() }
        .anchoredPresentation(to: layout.isRegular ? "account-appearance" : nil) { source in
            // Regular: a popover beside the settings row, opening into the free space to its right (the row sits
            // low in the leading column, so a popover below it would be squeezed). Compact: today's sheet.
            source.adaptivePopover(isPresented: $showAppearance, size: CGSize(width: 360, height: 460),
                                   arrowEdge: .leading) {
                StudioThemePicker()
            }
        }
        .sheet(isPresented: $showUsageAnalytics) { UsageAnalyticsSettings().socialFormSheet() }
        .sheet(isPresented: $showNotifications) { NotificationSettingsView(auth: auth).socialFormSheet() }
        .sheet(isPresented: $showEdit) { EditCreatorProfileView(auth: auth).socialFormSheet() }
        .fullScreenCover(item: $playing, onDismiss: {
            let action = pendingAction
            pendingAction = nil
            action?()
        }) { video in
            CreatorVideoView(video: video, auth: auth, onPlayAlong: { source in
                pendingAction = { onPlayAlong(source) }
                playing = nil
            }, onTrySound: { sound in
                pendingAction = { onTrySound(sound) }
                playing = nil
            }, allowsSharing: video.hidden != true, playlist: portfolio.videos)
        }
        .anchoredPresentation(to: confirmDeleteVideo?.id) { source in
            // Regular: points at the tile the post was deleted from. Compact: today's action sheet.
            source.confirmationDialog("Delete this post?", isPresented: Binding(
                get: { confirmDeleteVideo != nil }, set: { if !$0 { confirmDeleteVideo = nil } }),
                                titleVisibility: .visible) {
                Button("Delete", role: .destructive) {
                    if let v = confirmDeleteVideo { Task { await delete(v) } }
                }
            }
        }
        .alert("Delete your account?", isPresented: $confirmDeleteAccount) {
            Button("Delete forever", role: .destructive) {
                Task {
                    if await auth.deleteAccount() == .unconfirmed {
                        showAccountDeletionFailure = true
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This permanently removes your profile, videos, and comments. It can't be undone.")
        }
        .alert("Couldn't delete this post", isPresented: $deleteError) {
            Button("OK", role: .cancel) {}
        }
        .sheet(isPresented: $showModeration) { ModerationView().socialPageSheet() }
        .task(id: auth.userId) { await moderation.refresh(signedIn: auth.isSignedIn) }
        .environment(\.profileImageStore, portfolio.images)
        .listenHost(id: "profile", auth: auth, onStart: { ListenHooks.forward($0, trySound: onTrySound, playAlong: onPlayAlong) })
    }

    private var header: some View {
        HStack {
            Text("Account")
                .font(.system(.title, design: .serif))
                .accessibilityAddTraits(.isHeader)
            Spacer()
            if layout.isCompact {
                Menu {
                    AccountSettingsMenuItems(items: settingsItems)
                } label: {
                    Image(systemName: "gearshape")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.ink)
                        .frame(width: 44, height: 44)
                        .background(palette.surface, in: Circle())
                        .overlay { Circle().strokeBorder(palette.border) }
                }
                .accessibilityLabel("Account settings")
            }
        }
    }

    private var signedOut: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                VStack(alignment: .leading, spacing: 12) {
                    ProfileEyebrow(title: "HANDSTRUDEL / BACKSTAGE")
                    Text("Your music.\nYour stage.")
                        .font(.system(.largeTitle, design: .serif))
                        .accessibilityAddTraits(.isHeader)
                    Text("Give your performances a home. Share what you play and let others try your sounds.")
                        .font(.subheadline)
                        .foregroundStyle(palette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(24)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background { ProfileArtwork().clipShape(RoundedRectangle(cornerRadius: 24)) }
                .overlay { RoundedRectangle(cornerRadius: 24).strokeBorder(palette.border).allowsHitTesting(false) }
                Button(auth.needsProfileSetup ? "Finish setting up" : "Sign in") { showSignIn = true }
                    .buttonStyle(StudioActionStyle())
                Button("Make music as a guest", action: onMakeMusic)
                    .buttonStyle(ProfileActionStyle())
                    .frame(maxWidth: .infinity)
                if layout.isRegular {
                    AccountSettingsList(items: settingsItems).padding(.top, 12)
                }
            }
            .padding(.horizontal, 21)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func content(_ profile: Profile, username: String) -> some View {
        if layout.isWide {
            // Wide: the profile, invite card and settings in a 340 pt column; the clips fill the rest.
            HStack(alignment: .top, spacing: 24) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        profileHeader(profile, username: username)
                        ListenHooks.playTracksButton(creator: profile.id, username: username, host: "profile", auth: auth)
                        InviteFriendsCard(auth: auth, onTrySound: onTrySound, onPlayAlong: onPlayAlong)
                        AccountSettingsList(items: settingsItems)
                    }
                    .padding(.bottom, 24)
                }
                .frame(width: 340)
                .accessibilityIdentifier("account-leading-column")
                ScrollView {
                    portfolioGrid(profile).padding(.bottom, 24)
                }
                .refreshable { await reload(profile) }
                .accessibilityIdentifier("account-trailing-column")
            }
            .padding(.horizontal, layout.gutter)
            .task(id: profile.id) { await portfolio.load(for: profile.id) }
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    profileHeader(profile, username: username)
                    ListenHooks.playTracksButton(creator: profile.id, username: username, host: "profile", auth: auth)
                    InviteFriendsCard(auth: auth, onTrySound: onTrySound, onPlayAlong: onPlayAlong)
                    if layout.isRegular { AccountSettingsList(items: settingsItems) }
                    portfolioGrid(profile)
                }
                .padding(.horizontal, 21)
                .padding(.bottom, 24)
            }
            .refreshable { await reload(profile) }
            .task(id: profile.id) { await portfolio.load(for: profile.id) }
        }
    }

    private func profileHeader(_ profile: Profile, username: String) -> some View {
        CreatorProfileHeader(username: username, displayName: profile.displayName,
                             avatarKey: profile.avatarKey, counts: portfolio.counts,
                             likesReceived: portfolio.counts?.likesReceived,
                             viewsReceived: portfolio.counts?.viewsReceived, isOwner: true) {
            Button("Edit profile", systemImage: "pencil") { showEdit = true }
                .buttonStyle(ProfileActionStyle())
        }
    }

    private func portfolioGrid(_ profile: Profile) -> some View {
        CreatorPortfolio(videos: portfolio.videos, loading: !portfolio.hasLoadedPage || portfolio.isLoadingMore,
                         failed: portfolio.failed, more: portfolio.more, isOwner: true, open: { playing = $0 },
                         trySound: onTrySound, retry: { Task { await portfolio.load(for: profile.id) } },
                         loadMore: { Task { await portfolio.load(for: profile.id, append: true) } },
                         makeMusic: onMakeMusic, delete: { confirmDeleteVideo = $0 }, adaptiveGrid: layout.isRegular)
    }

    private func reload(_ profile: Profile) async {
        async let invites: Void = InviteManager.shared.loadSummary()
        await portfolio.load(for: profile.id)
        await invites
    }

    private func delete(_ v: Video) async {
        guard let uid = auth.userId, v.userId == uid else { return }
        do {
            struct Body: Encodable { let videoId: UUID }
            try await supabase.functions.invoke("delete-video", options: FunctionInvokeOptions(body: Body(videoId: v.id)))
            portfolio.remove(v.id, from: uid)
            await portfolio.load(for: uid)
        } catch {
            deleteError = true
        }
    }
}

struct CreatorProfileHeader<Actions: View>: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dynamicTypeSize) private var typeSize
    let username: String
    let displayName: String?
    let avatarKey: String?
    let counts: FeedService.ProfileCounts?
    let likesReceived: Int?
    let viewsReceived: Int?
    let isOwner: Bool
    @ViewBuilder var actions: () -> Actions

    private var artistName: String {
        let name = displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? username : name
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 15) {
            ProfileEyebrow(title: isOwner ? "YOUR ARTIST PROFILE" : "HANDSTRUDEL ARTIST")
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 13))
                : AnyLayout(HStackLayout(spacing: 13))
            layout {
                avatar
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: artistName)
                        .font(.system(.largeTitle, design: .serif))
                        .accessibilityAddTraits(.isHeader)
                    Text(verbatim: "@\(username)")
                        .font(.system(.subheadline, design: .monospaced))
                        .foregroundStyle(palette.muted)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            stats.dailyStreakStrip(username: username)
            HStack(spacing: 8) {
                actions()
                    .frame(maxWidth: .infinity)
                ShareLink(item: SocialConfig.creatorURL(username)) {
                    Image(systemName: "square.and.arrow.up")
                        .font(.body.weight(.semibold))
                        .frame(width: 46, height: 46)
                        .background(palette.background.opacity(0.65), in: RoundedRectangle(cornerRadius: 13))
                        .overlay { RoundedRectangle(cornerRadius: 13).strokeBorder(palette.border) }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Share profile")
            }
        }
        .padding(17)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background { ProfileArtwork().clipShape(RoundedRectangle(cornerRadius: 23)) }
        .overlay { RoundedRectangle(cornerRadius: 23).strokeBorder(palette.border).allowsHitTesting(false) }
    }

    private var avatar: some View {
        ZStack {
            Circle().fill(palette.background)
            Text(artistName.prefix(1).uppercased())
                .font(.system(size: 30, weight: .regular, design: .serif))
                .foregroundStyle(palette.accent)
            if let avatarKey, !avatarKey.isEmpty {
                ProfileImage(resource: .init(url: SocialConfig.mediaURL(avatarKey), kind: .avatar)) { image in
                    image.resizable().scaledToFill()
                }
            }
        }
        .frame(width: 62, height: 62)
        .clipShape(Circle())
        .padding(3)
        .overlay { Circle().strokeBorder(palette.accent.opacity(0.45)) }
        .accessibilityHidden(true)
    }

    @ViewBuilder private var stats: some View {
        if typeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 10) {
                communityStats
                engagementStats
            }
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: 8) {
                    communityStats
                    engagementStats
                }
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .top, spacing: 10) { communityStats }
                    HStack(alignment: .top, spacing: 10) { engagementStats }
                }
            }
        }
    }

    @ViewBuilder private var communityStats: some View {
        stat("Posts", counts?.posts)
        stat("Followers", counts?.followers)
        stat("Following", counts?.following)
    }

    @ViewBuilder private var engagementStats: some View {
        stat("Likes", likesReceived, spokenName: "Likes received")
            .accessibilityIdentifier("profile-likes-received")
        stat("Views", viewsReceived, spokenName: "Total video views")
            .accessibilityIdentifier("profile-views-received")
    }

    private func stat(_ name: String, _ count: Int?, spokenName: String? = nil) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(count?.formatted(.number.notation(.compactName)) ?? "–")
                .font(.system(.title3, design: .monospaced).weight(.semibold))
            Text(name).font(.caption).foregroundStyle(palette.muted)
        }
        .fixedSize(horizontal: true, vertical: false)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spokenName ?? name)
        .accessibilityValue(count?.formatted() ?? "Unavailable")
    }
}

private struct ProfileArtwork: View {
    @Environment(\.studioPalette) private var palette

    var body: some View {
        ZStack {
            palette.surface
            RadialGradient(colors: [palette.glow, palette.surface.opacity(0.2), .clear],
                           center: .topTrailing, startRadius: 3, endRadius: 265)
            Canvas { context, size in
                let center = CGPoint(x: size.width * 0.85, y: size.height * 0.12)
                for index in 0..<15 {
                    let radius = 15 + Double(index) * 11
                    let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                    context.stroke(Path(ellipseIn: rect), with: .color(palette.overtone.opacity(index.isMultiple(of: 4) ? 0.24 : 0.10)),
                                   lineWidth: 0.75)
                }
            }
            .mask { LinearGradient(colors: [.clear, .black], startPoint: .leading, endPoint: .trailing) }
        }
        .accessibilityHidden(true)
    }
}

struct ProfileActionStyle: ButtonStyle {
    @Environment(\.studioPalette) private var palette
    var primary = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 46)
            .foregroundStyle(primary ? palette.onAccent : palette.ink)
            .background(primary ? palette.accent : palette.background.opacity(0.6), in: RoundedRectangle(cornerRadius: 13))
            .overlay { RoundedRectangle(cornerRadius: 13).strokeBorder(primary ? .clear : palette.border) }
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

private struct ProfileEyebrow: View {
    @Environment(\.studioPalette) private var palette
    let title: String

    var body: some View {
        Label(title, systemImage: "waveform")
            .font(.system(.caption2, design: .monospaced).weight(.semibold))
            .tracking(1.35)
            .foregroundStyle(palette.accent)
    }
}

struct CreatorPortfolio: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var tab: Tab = .clips
    @State private var reposts: [Video] = []
    @State private var repostRequest = UUID()
    @State private var loadingReposts = true
    @State private var moreReposts = false
    @State private var repostError: String?
    @State private var repostRemovalFailed = false

    let videos: [Video]
    let loading: Bool
    let failed: Bool
    let more: Bool
    let isOwner: Bool
    let open: (Video) -> Void
    let trySound: (SoundSetup) -> Void
    let retry: () -> Void
    let loadMore: () -> Void
    var makeMusic: (() -> Void)? = nil
    var delete: ((Video) -> Void)? = nil
    /// Regular width: tiles 150 to 220 pt wide, as many as fit. Compact: today's three (two at accessibility sizes).
    var adaptiveGrid = false

    private enum Tab: String, CaseIterable {
        case clips = "Performances", sounds = "Sounds", reposts = "Reposts"

        var icon: String {
            switch self {
            case .clips: return "rectangle.grid.3x2"
            case .sounds: return "waveform"
            case .reposts: return "arrow.triangle.2.circlepath"
            }
        }

        var accessibilityID: String { "profile-\(rawValue.lowercased())" }
    }

    private var sharedSounds: [Video] {
        var seen: [SoundSetup] = []
        return videos.filter { video in
            guard video.hidden != true, let sound = video.soundSetup, !seen.contains(sound) else { return false }
            seen.append(sound)
            return true
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            tabs.zIndex(1)
            if tab == .clips, let latest = videos.first(where: { $0.hidden != true }) {
                spotlight(latest)
            }
            if tab == .reposts {
                repostGallery
            } else {
                if tab == .clips { gallery }
                else { sounds }
                if failed {
                    Text("Couldn't load performances.").font(.footnote).foregroundStyle(palette.muted)
                    Button("Try again", action: retry).buttonStyle(ProfileActionStyle())
                } else if loading {
                    ProgressView("Loading performances")
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 16)
                } else if more {
                    Button("Load more performances", action: loadMore).buttonStyle(ProfileActionStyle())
                }
            }
        }
        .task(id: tab) { if tab == .reposts { await loadReposts() } }
        .alert("Couldn't remove repost", isPresented: $repostRemovalFailed) {
            Button("OK", role: .cancel) {}
        }
    }

    private var tabs: some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 3)) : AnyLayout(HStackLayout(spacing: 4))
        return layout {
            ForEach(isOwner ? Tab.allCases : [.clips, .sounds], id: \.self) { option in
                Button { tab = option } label: {
                    Label(option.rawValue, systemImage: option.icon)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.78)
                        .padding(.vertical, 6)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundStyle(tab == option ? palette.ink : palette.muted)
                        .background(tab == option ? palette.surface : .clear, in: RoundedRectangle(cornerRadius: 10))
                        .overlay {
                            RoundedRectangle(cornerRadius: 10)
                                .strokeBorder(tab == option ? palette.border : .clear)
                                .allowsHitTesting(false)
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier(option.accessibilityID)
                .accessibilityAddTraits(tab == option ? .isSelected : [])
            }
        }
        .padding(3)
        .background(palette.surface.opacity(0.42), in: RoundedRectangle(cornerRadius: 13))
    }

    private func spotlight(_ video: Video) -> some View {
        Button { open(video) } label: {
            HStack(spacing: 13) {
                ProfileThumbnail(video: video)
                    .frame(width: 60, height: 69)
                    .clipShape(RoundedRectangle(cornerRadius: 9))
                VStack(alignment: .leading, spacing: 4) {
                    ProfileEyebrow(title: "LATEST PERFORMANCE")
                    Text(verbatim: clipTitle(video))
                        .font(.system(.title3, design: .serif))
                        .lineLimit(2)
                    if let instrument = video.soundSetup?.instrumentName ?? video.instrument, !instrument.isEmpty {
                        Text(instrument).font(.caption).foregroundStyle(palette.muted).lineLimit(1)
                    }
                    VideoViewLabel(count: video.viewCount).foregroundStyle(palette.muted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "play.fill")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(palette.accent)
                    .frame(width: 36, height: 36)
                    .background(palette.accent.opacity(0.12), in: Circle())
                    .accessibilityHidden(true)
            }
            .padding(10)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay {
                RoundedRectangle(cornerRadius: 16).strokeBorder(palette.border)
                    .allowsHitTesting(false)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("profile-latest-performance")
        .accessibilityLabel("Watch latest performance: \(clipTitle(video))")
    }

    @ViewBuilder private var gallery: some View {
        if videos.isEmpty && !loading && !failed {
            empty(icon: "play.rectangle", title: "No performances yet",
                  subtitle: isOwner ? "Record a clip and post it to give people a first listen." : "Check back when this artist shares a clip.")
            if let makeMusic { Button("Make music", action: makeMusic).buttonStyle(ProfileActionStyle(primary: true)) }
        } else {
            LazyVGrid(columns: gridColumns, spacing: 5) {
                ForEach(videos) { video in
                    if let delete {
                        tile(video).contextMenu {
                            ListenHooks.postMenuItem(video: video, host: "profile")
                            Button("Delete post", systemImage: "trash", role: .destructive) { delete(video) }
                        }
                        .popoverAnchorSource(video.id)
                    } else {
                        tile(video)
                    }
                }
            }
        }
    }

    private var gridColumns: [GridItem] {
        ClipGrid.columns(adaptive: adaptiveGrid, accessibilitySize: typeSize.isAccessibilitySize)
    }

    @ViewBuilder private var repostGallery: some View {
        if !reposts.isEmpty {
            LazyVGrid(columns: gridColumns, spacing: 5) {
                ForEach(reposts) { video in
                    tile(video, creditCreator: true).contextMenu {
                        Button("Remove repost", systemImage: "arrow.uturn.backward") {
                            Task {
                                do {
                                    _ = try await FeedService.setReposted(false, video: video.id)
                                    reposts.removeAll { $0.id == video.id }
                                    await loadReposts()
                                } catch { repostRemovalFailed = true }
                            }
                        }
                    }
                }
            }
        } else if !loadingReposts, repostError == nil {
            empty(icon: "arrow.triangle.2.circlepath", title: "No reposts yet",
                  subtitle: "Repost a clip from the feed to share it with your followers and find it here.")
        }
        if let repostError {
            Text(repostError).font(.footnote).foregroundStyle(palette.muted)
            Button("Try again") { Task { await loadReposts() } }.buttonStyle(ProfileActionStyle())
        } else if loadingReposts {
            ProgressView("Loading reposts").frame(maxWidth: .infinity).padding(.vertical, 16)
        } else if moreReposts {
            Button("Load more reposts") { Task { await loadReposts(append: true) } }.buttonStyle(ProfileActionStyle())
        }
    }

    private func loadReposts(append: Bool = false) async {
        guard isOwner, !append || (!loadingReposts && moreReposts && !reposts.isEmpty) else { return }
        let request = UUID()
        repostRequest = request
        loadingReposts = true
        repostError = nil
        defer { if repostRequest == request { loadingReposts = false } }
        do {
            let page = try await FeedService.myReposts(after: append ? reposts.last : nil)
            guard repostRequest == request, !Task.isCancelled else { return }
            if append {
                let ids = Set(reposts.map(\.id))
                reposts += page.filter { !ids.contains($0.id) }
            } else {
                reposts = page
            }
            moreReposts = page.count == FeedService.pageSize
        } catch {
            guard repostRequest == request, !Task.isCancelled else { return }
            repostError = (error as? FeedService.Unavailable)?.localizedDescription ?? "Couldn't load your reposts."
        }
    }

    private func tile(_ video: Video, creditCreator: Bool = false) -> some View {
        Button { open(video) } label: {
            Color.clear.aspectRatio(3 / 4, contentMode: .fit)
                .overlay { ProfileThumbnail(video: video) }
                .overlay(alignment: .topTrailing) {
                    if video.hidden == true {
                        Image(systemName: "eye.slash.fill").font(.caption2).foregroundStyle(.white)
                            .padding(6).background(.black.opacity(0.65), in: Capsule()).padding(5)
                    }
                }
                .overlay(alignment: .bottomLeading) {
                    VStack(alignment: .leading, spacing: 2) {
                        if creditCreator, let username = video.username {
                            Text(verbatim: "@\(username)").lineLimit(1)
                        }
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 6) { tileCounts(video) }
                            VStack(alignment: .leading, spacing: 3) { tileCounts(video) }
                        }
                    }
                    .font(.caption2.weight(.semibold).monospacedDigit())
                    .foregroundStyle(.white)
                    .padding(5)
                    .background(.black.opacity(0.72), in: RoundedRectangle(cornerRadius: 7))
                    .padding(5)
                    .accessibilityHidden(true)
                }
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .hoverLift()
        .accessibilityLabel("Watch \(clipTitle(video))" + (creditCreator ? video.username.map { " by @\($0)" } ?? "" : ""))
        .accessibilityValue(tileAccessibilityValue(video))
    }

    @ViewBuilder private func tileCounts(_ video: Video) -> some View {
        Label(video.likeCount.formatted(.number.notation(.compactName)), systemImage: "heart.fill")
            .fixedSize()
        if let views = video.viewCount {
            Label(views.formatted(.number.notation(.compactName)), systemImage: "eye")
                .fixedSize()
        }
    }

    private func tileAccessibilityValue(_ video: Video) -> String {
        var details = video.hidden == true ? ["Hidden"] : []
        details.append(video.likeCount == 1 ? "1 like" : "\(video.likeCount.formatted()) likes")
        if let views = video.viewCount { details.append(views == 1 ? "1 view" : "\(views.formatted()) views") }
        return details.joined(separator: ", ")
    }

    @ViewBuilder private var sounds: some View {
        let clips = sharedSounds
        if clips.isEmpty && !loading && !failed {
            empty(icon: "waveform", title: "No playable sounds yet",
                  subtitle: "When a performance includes a sound setup, you can play it here.")
        }
        ForEach(clips) { video in
            if let sound = video.soundSetup {
                Button { trySound(sound) } label: {
                    HStack(spacing: 11) {
                        Image(systemName: "waveform")
                            .foregroundStyle(palette.accent)
                            .frame(width: 42, height: 42)
                            .background(palette.accent.opacity(0.09), in: RoundedRectangle(cornerRadius: 10))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(sound.instrumentName ?? "Performance sound").font(.headline)
                            Text(sound.presetDetails).font(.caption).foregroundStyle(palette.muted)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: "play.fill").font(.caption.weight(.semibold)).foregroundStyle(palette.accent)
                            .accessibilityHidden(true)
                    }
                    .padding(11)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 13))
                    .overlay { RoundedRectangle(cornerRadius: 13).strokeBorder(palette.border) }
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("profile-play-sound")
                .accessibilityHint("Opens this setup in the instrument")
            }
        }
    }

    private func empty(icon: String, title: String, subtitle: String) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Label(title, systemImage: icon).font(.headline)
            Text(subtitle).font(.subheadline).foregroundStyle(palette.muted)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 14))
    }

    private func clipTitle(_ video: Video) -> String {
        let caption = video.caption.trimmingCharacters(in: .whitespacesAndNewlines)
        return caption.isEmpty ? video.instrument ?? "Performance" : caption
    }
}

private struct ProfileThumbnail: View {
    @Environment(\.studioPalette) private var palette
    let video: Video

    var body: some View {
        ProfileArtwork()
            .overlay { Image(systemName: "waveform").foregroundStyle(palette.accent.opacity(0.8)) }
            .overlay {
                if video.hidden != true {
                    GeometryReader { proxy in
                        ProfileImage(resource: .init(url: video.thumbURL, kind: .thumbnail)) { image in
                            image.resizable().scaledToFill()
                                .frame(width: proxy.size.width, height: proxy.size.height)
                                .clipped()
                        }
                    }
                }
            }
            .clipped()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

enum AvatarPhoto {
    static func jpeg(from input: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(input as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 1024,
              ] as CFDictionary) else { return nil }
        let side = min(image.width, image.height)
        guard side > 0, let crop = image.cropping(to: CGRect(x: (image.width - side) / 2,
            y: (image.height - side) / 2, width: side, height: side)),
              let context = CGContext(data: nil, width: min(side, 512), height: min(side, 512),
                                      bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        let bounds = CGRect(x: 0, y: 0, width: context.width, height: context.height)
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(bounds)
        context.interpolationQuality = .high
        context.draw(crop, in: bounds)
        guard let resized = context.makeImage() else { return nil }
        let data = NSMutableData()
        guard let writer = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(writer, resized, [kCGImageDestinationLossyCompressionQuality: 0.84] as CFDictionary)
        return CGImageDestinationFinalize(writer) && data.length <= 384 * 1024 ? data as Data : nil
    }
}

private struct EditCreatorProfileView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.studioPalette) private var palette
    @ObservedObject var auth: AuthManager
    @State private var name = ""
    @State private var saving = false
    @State private var error: String?
    @State private var selection: PhotosPickerItem?
    @State private var pendingPhoto: Data?
    @State private var removePhoto = false
    @State private var loadingPhoto = false
    @State private var confirmingRemoval = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack(spacing: 14) {
                        photoPreview
                        PhotosPicker(selection: $selection, matching: .images) {
                            Label("Choose photo", systemImage: "photo")
                        }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("profile-choose-photo")
                        if loadingPhoto { ProgressView() }
                    }
                    if pendingPhoto != nil || (!removePhoto && auth.profile?.avatarKey != nil) {
                        Button("Remove photo", role: .destructive) {
                            if pendingPhoto != nil && auth.profile?.avatarKey == nil {
                                pendingPhoto = nil
                                selection = nil
                            } else {
                                confirmingRemoval = true
                            }
                        }
                        // On the button, so in regular width the dialog is a popover pointing at it.
                        .confirmationDialog("Remove your profile photo?", isPresented: $confirmingRemoval,
                                            titleVisibility: .visible) {
                            Button("Remove photo", role: .destructive) {
                                selection = nil
                                pendingPhoto = nil
                                removePhoto = true
                            }
                            .accessibilityIdentifier("profile-confirm-remove-photo")
                            Button("Cancel", role: .cancel) {}
                        }
                    }
                } header: {
                    Text("Profile photo")
                } footer: {
                    Text("Your photo is public. Only the selected image is uploaded, after you tap Save.")
                }
                Section {
                    TextField("Display name", text: $name).textContentType(.nickname)
                } footer: {
                    Text("Leave blank to show your username instead.")
                }
                if let error { Text(error).foregroundStyle(palette.muted).accessibilityIdentifier("profile-edit-error") }
            }
            .disabled(saving)
            .navigationTitle("Edit profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await save() } }
                        .disabled(saving || loadingPhoto || name.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars.count >
                                  AuthManager.displayNameLimit)
                }
            }
            .onAppear { name = auth.profile?.displayName ?? "" }
            .task(id: selection) {
                guard let item = selection else { loadingPhoto = false; return }
                loadingPhoto = true
                error = nil
                let data = try? await item.loadTransferable(type: Data.self)
                guard !Task.isCancelled else { return }
                let jpeg = await Task.detached(priority: .userInitiated) {
                    data.flatMap(AvatarPhoto.jpeg)
                }.value
                guard !Task.isCancelled else { return }
                loadingPhoto = false
                if let jpeg {
                    pendingPhoto = jpeg
                    removePhoto = false
                } else {
                    selection = nil
                    error = "Couldn't open that image. Choose another photo and try again."
                }
            }
            .interactiveDismissDisabled(saving)
        }
        .tint(palette.accent)
    }

    private var photoPreview: some View {
        ZStack {
            Circle().fill(palette.surface)
            Image(systemName: "person.crop.circle").font(.title2).foregroundStyle(palette.muted)
            if let pendingPhoto, let image = UIImage(data: pendingPhoto) {
                Image(uiImage: image).resizable().scaledToFill()
            } else if !removePhoto, let key = auth.profile?.avatarKey {
                ProfileImage(resource: .init(url: SocialConfig.mediaURL(key), kind: .avatar)) { image in
                    image.resizable().scaledToFill()
                }
            }
        }
        .frame(width: 58, height: 58)
        .clipShape(Circle())
        .accessibilityHidden(true)
    }

    private func save() async {
        saving = true
        error = nil
        defer { saving = false }
        do {
            if name.trimmingCharacters(in: .whitespacesAndNewlines) != (auth.profile?.displayName ?? "") {
                try await auth.updateDisplayName(name)
            }
            if pendingPhoto != nil || removePhoto {
                do { try await auth.updateAvatar(pendingPhoto) }
                catch FunctionsError.httpError(code: 429, data: _) {
                    self.error = "Wait a few seconds before uploading another photo."
                    return
                }
                catch {
                    self.error = "Couldn't update your profile photo. Try again."
                    return
                }
            }
            dismiss()
        } catch {
            self.error = "Couldn't save your display name. Try again."
        }
    }
}

/// People you've blocked, with unblock.
struct BlockedUsersView: View {
    @ObservedObject var auth: AuthManager
    @Environment(\.dismiss) private var dismiss
    @State private var blocked: [FeedService.BlockedUser] = []
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            List {
                if loaded && blocked.isEmpty {
                    Text("You haven't blocked anyone.").foregroundStyle(.secondary)
                }
                ForEach(blocked) { b in
                    HStack {
                        Text("@\(b.profile?.username ?? "user")")
                        Spacer()
                        Button("Unblock") {
                            guard let uid = auth.userId else { return }
                            Task {
                                try? await FeedService.unblock(b.blockedId, user: uid)
                                blocked.removeAll { $0.id == b.id }
                            }
                        }
                        .buttonStyle(.bordered)
                    }
                }
            }
            .navigationTitle("Blocked users")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task {
                if let uid = auth.userId { blocked = (try? await FeedService.blockedUsers(user: uid)) ?? [] }
                loaded = true
            }
        }
    }
}
