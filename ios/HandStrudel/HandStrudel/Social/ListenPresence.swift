import Foundation
import SwiftUI
import UIKit

/// Which list: a segment, or one creator's tracks.
struct ListenListKey: Hashable {
    let mode: ListenMode
    let creator: UUID?

    static func segment(_ mode: ListenMode) -> ListenListKey { ListenListKey(mode: mode, creator: nil) }
    static func creator(_ id: UUID) -> ListenListKey { ListenListKey(mode: .creator, creator: id) }
}

/// What an empty list says (docs/listen.md 3.1).
enum ListenEmptyState: Equatable {
    case top, latest, followingNone, followingNoTracks, signedOut, creator, creatorOwn

    static func resolve(key: ListenListKey, viewer: UUID?, noFollows: Bool) -> ListenEmptyState {
        switch key.mode {
        case .top: return .top
        case .latest: return .latest
        case .following:
            if viewer == nil { return .signedOut }
            return noFollows ? .followingNone : .followingNoTracks
        case .creator:
            return key.creator != nil && key.creator == viewer ? .creatorOwn : .creator
        }
    }
}

/// One loaded list with keyset paging. Rows are de-duplicated by id as pages merge.
@MainActor
final class ListenList: ObservableObject, ListenQueueSource {
    enum Phase: Equatable { case idle, loading, loaded, failed, signedOut, off }

    let key: ListenListKey
    @Published private(set) var tracks: [ListenTrack] = []
    @Published private(set) var phase: Phase = .idle
    @Published private(set) var hasMore = false
    @Published private(set) var loadingMore = false
    /// Following only: the first empty page found that the viewer follows nobody.
    @Published private(set) var noFollows = false

    var onOff: (() -> Void)?
    private let service: ListenServicing
    private let pageSize: Int
    private let viewer: () -> UUID?
    private var generation = 0
    /// The keyset cursor after the last row the server sent, kept as it arrived: likes made in
    /// Listen change a row's `likeCount`, and a cursor built from the edited row would skip rows.
    private var nextCursor: ListenCursor?

    init(key: ListenListKey, service: ListenServicing, pageSize: Int, viewer: @escaping () -> UUID?) {
        self.key = key
        self.service = service
        self.pageSize = pageSize
        self.viewer = viewer
    }

    var emptyState: ListenEmptyState { ListenEmptyState.resolve(key: key, viewer: viewer(), noFollows: noFollows) }

    static func merge(_ existing: [ListenTrack], _ page: [ListenTrack]) -> [ListenTrack] {
        var seen = Set(existing.map(\.id))
        var merged = existing
        for track in page where seen.insert(track.id).inserted { merged.append(track) }
        return merged
    }

    func loadIfNeeded() async {
        if phase == .idle { await refresh() }
    }

    /// The first page again. Rows already shown stay until the new page arrives.
    func refresh() async {
        generation += 1
        let request = generation
        if key.mode == .following && viewer() == nil {
            tracks = []
            hasMore = false
            phase = .signedOut
            return
        }
        if tracks.isEmpty || phase != .loaded { phase = .loading }
        do {
            let page = try await service.tracks(ListenPageRequest(mode: key.mode, creator: key.creator, after: nil, limit: pageSize))
            guard request == generation else { return }
            var none = false
            if key.mode == .following, page.isEmpty, let user = viewer() {
                none = await service.hasAnyFollows(user: user) == false
                guard request == generation else { return }
            }
            tracks = Self.merge([], page)
            nextCursor = page.last.map { ListenCursor(after: $0, mode: key.mode) }
            hasMore = page.count >= pageSize
            noFollows = none
            phase = .loaded
        } catch {
            guard request == generation, !(error is CancellationError) else { return }
            if ListenError.from(error) == .off {
                phase = .off
                onOff?()
            } else {
                phase = .failed
            }
        }
    }

    func loadMore() async {
        guard hasMore, !loadingMore, phase == .loaded, let cursor = nextCursor else { return }
        let request = generation
        loadingMore = true
        do {
            let page = try await service.tracks(ListenPageRequest(mode: key.mode, creator: key.creator,
                                                                  after: cursor, limit: pageSize))
            guard request == generation else { return }
            tracks = Self.merge(tracks, page)
            if let last = page.last { nextCursor = ListenCursor(after: last, mode: key.mode) }
            hasMore = page.count >= pageSize
            loadingMore = false
        } catch {
            guard request == generation else { return }
            loadingMore = false
            // A failed next page keeps what is loaded; reaching the end again retries.
            if ListenError.from(error) == .off {
                phase = .off
                onOff?()
            }
        }
    }

    /// Load the next page when a row within 3 of the end shows.
    func rowAppeared(_ track: ListenTrack) {
        guard let position = tracks.firstIndex(where: { $0.id == track.id }), position >= tracks.count - 3 else { return }
        Task { await loadMore() }
    }

    func remove(where match: (ListenTrack) -> Bool) {
        tracks.removeAll(where: match)
    }

    func update(_ id: UUID, _ change: (inout ListenTrack) -> Void) {
        guard let position = tracks.firstIndex(where: { $0.id == id }) else { return }
        change(&tracks[position])
    }

    // MARK: ListenQueueSource

    func tracks(after id: UUID) -> [ListenTrack] {
        guard let position = tracks.firstIndex(where: { $0.id == id }) else { return [] }
        return Array(tracks[(position + 1)...])
    }

    var canLoadMore: Bool { hasMore && phase == .loaded }

    func loadNextPage() async { await loadMore() }
}

/// A creator pushed inside Listen (profile "Play tracks", @username).
struct ListenCreatorRoute: Hashable {
    let id: UUID
    let username: String?
}

enum ListenEntry: Equatable {
    case browse
    case creator(UUID, username: String?)
}

struct ListenLikeChange: Equatable {
    let liked: Bool
    let count: Int
}

/// What Listen changed that the host's own lists should show once it closes: likes, and the
/// posts reported and creators blocked inside Listen (removed as the feed's own Report and
/// Block remove them).
struct ListenCloseChanges: Equatable {
    var likes: [UUID: ListenLikeChange] = [:]
    var reported: Set<UUID> = []
    var blockedCreators: Set<UUID> = []

    var isEmpty: Bool { likes.isEmpty && reported.isEmpty && blockedCreators.isEmpty }
}

/// The owner's "Listen" post sheet, shown by the host it was opened from.
struct ListenPostTarget: Identifiable {
    let host: String
    let video: Video
    var id: UUID { video.id }
}

/// The one Listen per app (docs/listen.md 3.4): its player, navigation, which host presents
/// the cover, and the likes made while it was open. Shared like `AISongCenter.shared`.
@MainActor
final class ListenPresence: ObservableObject {
    static let shared = ListenPresence()
    static let modeDefaultsKey = "listenLastMode"

    @Published private(set) var isPresented = false
    @Published private(set) var hostID: String?
    @Published var path: [ListenCreatorRoute] = []
    /// The segment shown; the last one is remembered on this device.
    @Published var mode: ListenMode {
        didSet { defaults.set(mode.rawValue, forKey: Self.modeDefaultsKey) }
    }
    @Published var showsPlayer = false
    /// `LISTEN_OFF`: the switch went off while Listen was open.
    @Published private(set) var isOff = false
    @Published var postTarget: ListenPostTarget?
    @Published var settingsHost: String?
    /// The host showing the one-time notice.
    @Published var noticeHost: String?
    @Published private(set) var viewer: UUID?

    let player: ListenPlayer
    let service: ListenServicing
    let pageSize: Int
    /// The client gate (`listen.enabled`); entry points only show when it is on.
    var isEnabled: () -> Bool

    private let defaults: UserDefaults
    private var lists: [ListenListKey: ListenList] = [:]
    private(set) var likeChanges: [UUID: ListenLikeChange] = [:]
    private(set) var reportedIDs = Set<UUID>()
    private(set) var blockedCreators = Set<UUID>()
    private var afterDismiss: [() -> Void] = []
    private var dismissing = false
    private var dismissToken = UUID()
    private var pendingLikes = Set<UUID>()
    private var noticeChecking = false

    init(service: ListenServicing? = nil, makeEngine: (() -> ListenPlaybackEngine)? = nil,
         defaults: UserDefaults = .standard, pageSize: Int = RemoteConfig.launchFeedPageSize) {
        var chosenService: ListenServicing = service ?? ListenLiveService()
        var chosenEngine: () -> ListenPlaybackEngine = makeEngine ?? { ListenAVEngine() }
        #if DEBUG
        if service == nil, let fixture = ListenFixtureService.fromEnvironment() {
            chosenService = fixture
            if makeEngine == nil { chosenEngine = { FixturePlaybackEngine(autoTick: true) } }
        }
        #endif
        self.service = chosenService
        isEnabled = { RemoteConfig.shared.listenEnabled }
        self.defaults = defaults
        self.pageSize = max(1, min(30, pageSize))
        let stored = defaults.string(forKey: Self.modeDefaultsKey).flatMap(ListenMode.init(rawValue:))
        mode = stored.map { ListenMode.segments.contains($0) ? $0 : .top } ?? .top
        player = ListenPlayer(makeEngine: chosenEngine)
        player.onGone = { [weak self] id in
            self?.removeFromLists { $0.id == id }
        }
        player.onTrackChange = { track in
            guard UIAccessibility.isVoiceOverRunning else { return }
            UIAccessibility.post(notification: .announcement, argument: ListenText.nowPlaying(track))
        }
    }

    // MARK: Lists

    func list(_ key: ListenListKey) -> ListenList {
        if let existing = lists[key] { return existing }
        let made = ListenList(key: key, service: service, pageSize: pageSize, viewer: { [weak self] in self?.viewer })
        made.onOff = { [weak self] in self?.markOff() }
        lists[key] = made
        return made
    }

    /// Tapping a row: the queue becomes a snapshot of that list.
    func play(_ track: ListenTrack, in list: ListenList) {
        guard let start = list.tracks.firstIndex(where: { $0.id == track.id }) else { return }
        player.play(list.tracks, at: start, source: list)
    }

    // MARK: Presenting

    /// Opens Listen from `host`. While it is open, a creator is pushed onto the open instance.
    func open(_ entry: ListenEntry = .browse, host: String, viewer: UUID?) {
        guard isEnabled() else { return }
        setViewer(viewer)
        if isPresented {
            if case .creator(let id, let username) = entry { push(id, username: username) }
            return
        }
        // The cover is still animating out: presenting again now could be dropped by SwiftUI and
        // leave Listen marked open with nothing on screen. The close finishes within 1.5 s.
        guard !dismissing else { return }
        hostID = host
        isOff = false
        showsPlayer = false
        afterDismiss = []
        lists = [:]
        if case .creator(let id, let username) = entry {
            path = [ListenCreatorRoute(id: id, username: username)]
        } else {
            path = []
        }
        player.startObservingSession()
        isPresented = true
    }

    func push(_ id: UUID, username: String?) {
        showsPlayer = false
        if path.last?.id != id { path.append(ListenCreatorRoute(id: id, username: username)) }
    }

    /// Stops playback and dismisses the cover.
    func close() {
        guard isPresented else { return }
        player.stop()
        player.stopObservingSession()
        showsPlayer = false
        dismissing = true
        isPresented = false
        // The cover's onDismiss normally finishes the close; this covers a host that went away.
        let token = UUID()
        dismissToken = token
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            guard let self, self.dismissToken == token else { return }
            self.coverDidDismiss()
        }
    }

    /// The routing escape (docs/listen.md 3.4): when Listen is open it closes, then `action` runs
    /// once the cover is gone. Returns false, doing nothing, when Listen isn't open.
    @discardableResult
    func closeThen(_ action: @escaping () -> Void) -> Bool {
        guard isPresented else { return false }
        afterDismiss.append(action)
        close()
        return true
    }

    /// The cover went away.
    func coverDidDismiss() {
        guard dismissing else { return }
        dismissing = false
        dismissToken = UUID()
        hostID = nil
        path = []
        lists = [:]
        isOff = false
        let actions = afterDismiss
        afterDismiss = []
        for action in actions { action() }
    }

    func markOff() {
        isOff = true
        showsPlayer = false
        // A pushed creator screen would stay on top of the off state; go back to the root.
        path = []
        player.stop()
    }

    func setViewer(_ id: UUID?) {
        guard viewer != id else { return }
        viewer = id
        // Lists are per viewer (Following, liked_by_me); they load again.
        lists = [:]
    }

    // MARK: Like sync

    func takeLikeChanges() -> [UUID: ListenLikeChange] {
        let changes = likeChanges
        likeChanges = [:]
        return changes
    }

    /// Everything the host should apply when Listen closes; cleared once taken.
    func takeCloseChanges() -> ListenCloseChanges {
        let changes = ListenCloseChanges(likes: takeLikeChanges(), reported: reportedIDs, blockedCreators: blockedCreators)
        reportedIDs = []
        blockedCreators = []
        return changes
    }

    /// Same write as the feed; the change is kept for the host to apply when Listen closes.
    func toggleLike(_ track: ListenTrack) async throws {
        guard let user = viewer else { throw ListenError.signedOut }
        guard pendingLikes.insert(track.id).inserted else { return }
        defer { pendingLikes.remove(track.id) }
        let latest = player.queue.first(where: { $0.id == track.id }) ?? track
        let liked = !latest.likedByMe
        let count = max(0, latest.likeCount + (liked ? 1 : -1))
        apply(track.id, liked: liked, count: count)
        do {
            try await service.setLiked(liked, video: track.id, user: user)
            likeChanges[track.id] = ListenLikeChange(liked: liked, count: count)
        } catch {
            apply(track.id, liked: latest.likedByMe, count: latest.likeCount)
            throw error
        }
    }

    private func apply(_ id: UUID, liked: Bool, count: Int) {
        let change: (inout ListenTrack) -> Void = { track in
            track.likedByMe = liked
            track.likeCount = count
        }
        player.update(id, change)
        for list in lists.values { list.update(id, change) }
    }

    // MARK: Report and block

    func report(_ track: ListenTrack, reason: FeedService.ReportReason) async throws {
        guard let user = viewer else { throw ListenError.signedOut }
        try await service.report(track.id, reason: reason, user: user)
        reportedIDs.insert(track.id)
        removeEverywhere { $0.id == track.id }
    }

    func block(_ track: ListenTrack) async throws {
        guard let user = viewer else { throw ListenError.signedOut }
        try await service.block(track.userId, user: user)
        let creator = track.userId
        blockedCreators.insert(creator)
        removeEverywhere { $0.userId == creator }
    }

    /// The row leaves every loaded list and the queue; playback skips if it was playing.
    func removeEverywhere(_ match: (ListenTrack) -> Bool) {
        removeFromLists(match)
        player.remove(where: match)
    }

    private func removeFromLists(_ match: (ListenTrack) -> Bool) {
        for list in lists.values { list.remove(where: match) }
    }

    // MARK: Creator controls

    func openPostSheet(_ video: Video, host: String) {
        postTarget = ListenPostTarget(host: host, video: video)
    }

    func openSettings(host: String) {
        settingsHost = host
    }

    // MARK: One-time notice (docs/listen.md 3.2)

    /// Asks a host at a calm moment whether to show "Your posts are in Listen". Sets `noticeHost`
    /// (and remembers it for this user on this device) when every condition holds. Only asks the
    /// server whether the user has posts once the local conditions pass.
    func considerNotice(host: String, user: UUID?) async {
        guard noticeHost == nil, !noticeChecking, let user,
              ListenNotice.shouldShow(enabled: isEnabled(), signedIn: true, hasPosts: true,
                                      shownForUser: ListenNotice.wasShown(user: user, defaults: defaults),
                                      capturing: false) else { return }
        noticeChecking = true
        defer { noticeChecking = false }
        let hasPosts = await service.hasPosts(user: user) ?? false
        guard !Task.isCancelled, noticeHost == nil,
              ListenNotice.shouldShow(enabled: isEnabled(), signedIn: true, hasPosts: hasPosts,
                                      shownForUser: ListenNotice.wasShown(user: user, defaults: defaults),
                                      capturing: false) else { return }
        ListenNotice.markShown(user: user, defaults: defaults)
        noticeHost = host
    }
}
