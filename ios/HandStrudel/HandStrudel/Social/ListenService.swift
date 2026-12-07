import Foundation
import Supabase

// Listen (docs/listen.md): an audio feed of posted public videos. Creators are included by
// default and can opt out (L4, owner decision 2026-12-07).
// Everything here is off unless `listen.enabled` (or, for the creator settings only,
// `listen.creator_controls`) is on, and the server refuses `listen_tracks` while it is off.

/// The UI text, pinned by `shared/listen/contract.json` (`strings`).
enum ListenText {
    static let openButtonLabel = "Listen"
    static let title = "Listen"
    static let close = "Close"
    static let modeTop = "Top"
    static let modeLatest = "Latest"
    static let modeFollowing = "Following"
    static let fallbackTitle = "Performance"
    static let noSound = "No sound"
    static let emptyTitle = "Nothing to listen to yet"
    static let emptyBody = "Posts show up here as people share them."
    static let emptyTopTitle = "Nothing in Top this month"
    static let seeLatest = "See Latest"
    static let followingNoneBody = "Follow creators to hear their new posts here."
    static let emptyFollowingTitle = "No tracks from people you follow yet"
    static let browseTop = "Browse Top"
    static let signedOutFollowing = "Sign in to hear people you follow."
    static let signIn = "Sign in"
    static let errorTitle = "Couldn't load tracks"
    static let errorBody = "Check your connection and try again."
    static let tryAgain = "Try again"
    static let playFailed = "Couldn't play these tracks."
    static let offTitle = "Listen isn't available right now."
    static let creatorEmpty = "No tracks yet"
    static let creatorEmptyOwn = "Your posts aren't in Listen"
    static let openSettings = "Listen settings"
    static let follow = "Follow"
    static let followingButton = "Following"
    static let play = "Play"
    static let pause = "Pause"
    static let next = "Next track"
    static let previous = "Previous track"
    static let openPlayerHint = "Opens the player"
    static let viewPost = "View post"
    static let like = "Like"
    static let unlike = "Unlike"
    static let playTracks = "Play tracks"
    static let postMenuItem = "Listen"
    static let postToggle = "Include this post in Listen"
    static let postPlayAlong = "Play-alongs aren't included in Listen."
    static let postAccountOff = "Your posts aren't in Listen. Turn it on in Settings → Listen."
    static let settingsRow = "Listen"
    static let settingsTitle = "Listen"
    static let settingsToggle = "Include my posts in Listen"
    static let settingsFooter = "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound."
    static let saveFailed = "Couldn't save. Try again."
    static let noticeTitle = "Your posts are in Listen"
    static let noticeBody = "Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, or for one post from its menu."
    static let noticeSettings = "Settings"
    static let noticeOK = "OK"
    // App strings reused in Listen (not in the contract).
    static let settingsSignedOut = "Sign in to include your posts in Listen."
    static let followSignInReason = "Sign in to follow this creator."

    /// Every string by its contract id, for the contract test.
    static let all: [String: String] = [
        "open_button_label": openButtonLabel, "title": title, "close": close,
        "mode_top": modeTop, "mode_latest": modeLatest, "mode_following": modeFollowing,
        "fallback_title": fallbackTitle, "no_sound": noSound,
        "empty_title": emptyTitle, "empty_body": emptyBody,
        "empty_top_title": emptyTopTitle, "see_latest": seeLatest,
        "following_none_body": followingNoneBody,
        "empty_following_title": emptyFollowingTitle, "browse_top": browseTop,
        "signed_out_following": signedOutFollowing, "sign_in": signIn,
        "error_title": errorTitle, "error_body": errorBody, "try_again": tryAgain,
        "play_failed": playFailed, "off_title": offTitle,
        "creator_empty": creatorEmpty, "creator_empty_own": creatorEmptyOwn, "open_settings": openSettings,
        "follow": follow, "following_button": followingButton,
        "play": play, "pause": pause, "next": next, "previous": previous, "open_player_hint": openPlayerHint,
        "view_post": viewPost, "like": like, "unlike": unlike, "play_tracks": playTracks,
        "post_menu_item": postMenuItem, "post_toggle": postToggle,
        "post_play_along": postPlayAlong, "post_account_off": postAccountOff,
        "settings_row": settingsRow, "settings_title": settingsTitle, "settings_toggle": settingsToggle,
        "settings_footer": settingsFooter,
        "save_failed": saveFailed,
        "notice_title": noticeTitle, "notice_body": noticeBody,
        "notice_settings": noticeSettings, "notice_ok": noticeOK,
    ]

    /// "Now playing <title> by @username", announced on a track change made with VoiceOver.
    static func nowPlaying(_ track: ListenTrack) -> String {
        "Now playing \(track.title) by @\(track.username)"
    }
}

/// The one-time "Your posts are in Listen" notice (docs/listen.md 3.2, contract `notice`).
enum ListenNotice {
    /// Whether to show it now. `capturing` covers the engine, recording and anything over the feed.
    static func shouldShow(enabled: Bool, signedIn: Bool, hasPosts: Bool, shownForUser: Bool, capturing: Bool) -> Bool {
        enabled && signedIn && hasPosts && !shownForUser && !capturing
    }

    /// Remembered per signed-in user id on this device.
    static func defaultsKey(user: UUID) -> String {
        "listen.notice_shown.\(user.uuidString.lowercased())"
    }

    static func wasShown(user: UUID, defaults: UserDefaults) -> Bool {
        defaults.bool(forKey: defaultsKey(user: user))
    }

    static func markShown(user: UUID, defaults: UserDefaults) {
        defaults.set(true, forKey: defaultsKey(user: user))
    }
}

enum ListenMode: String, CaseIterable, Codable, Hashable {
    case top, latest, following, creator

    /// The segments of the Listen screen (creator mode has none).
    static let segments: [ListenMode] = [.top, .latest, .following]

    var title: String {
        switch self {
        case .top: return ListenText.modeTop
        case .latest: return ListenText.modeLatest
        case .following: return ListenText.modeFollowing
        case .creator: return ListenText.title
        }
    }
}

/// One row of `listen_tracks`.
struct ListenTrack: Codable, Equatable, Hashable, Identifiable {
    let id: UUID
    let userId: UUID
    var username: String
    var displayName: String?
    var avatarKey: String?
    let videoKey: String
    var thumbKey: String?
    var caption: String?
    var instrument: String?
    var instrumentSpecName: String?
    var durationS: Double?
    var likeCount: Int
    var likedByMe: Bool
    /// Kept as sent, so the keyset cursor matches the server's timestamp exactly.
    let createdAt: String

    enum CodingKeys: String, CodingKey {
        case id, username, caption, instrument
        case userId = "user_id"
        case displayName = "display_name"
        case avatarKey = "avatar_key"
        case videoKey = "video_key"
        case thumbKey = "thumb_key"
        case instrumentSpecName = "instrument_spec_name"
        case durationS = "duration_s"
        case likeCount = "like_count"
        case likedByMe = "liked_by_me"
        case createdAt = "created_at"
    }

    /// The app's title rule: caption, else the instrument file's name, else the instrument,
    /// else "Performance".
    var title: String {
        for candidate in [caption, instrumentSpecName, instrument] {
            let text = candidate?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !text.isEmpty { return text }
        }
        return ListenText.fallbackTitle
    }

    /// The instrument line under the title in the full player.
    var instrumentName: String? {
        for candidate in [instrumentSpecName, instrument] {
            let text = candidate?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !text.isEmpty { return text }
        }
        return nil
    }

    var mediaURL: URL { SocialConfig.mediaURL(videoKey) }
    var thumbURL: URL? { thumbKey.flatMap { $0.isEmpty ? nil : SocialConfig.mediaURL($0) } }

    /// "0:42", or nil when the server doesn't know the length.
    var durationText: String? { durationS.map(ListenFormat.time) }

    /// VoiceOver label of a row: "<title>, by @username, 0:42" (+ ", Playing" / ", No sound").
    func rowLabel(playing: Bool = false, noSound: Bool = false) -> String {
        var parts = ["\(title)", "by @\(username)"]
        if let durationText { parts.append(durationText) }
        if noSound { parts.append(ListenText.noSound) } else if playing { parts.append("Playing") }
        return parts.joined(separator: ", ")
    }
}

extension ListenTrack {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        userId = try c.decode(UUID.self, forKey: .userId)
        username = try c.decodeIfPresent(String.self, forKey: .username) ?? ""
        displayName = try c.decodeIfPresent(String.self, forKey: .displayName)
        avatarKey = try c.decodeIfPresent(String.self, forKey: .avatarKey)
        videoKey = try c.decode(String.self, forKey: .videoKey)
        thumbKey = try c.decodeIfPresent(String.self, forKey: .thumbKey)
        caption = try c.decodeIfPresent(String.self, forKey: .caption)
        instrument = try c.decodeIfPresent(String.self, forKey: .instrument)
        instrumentSpecName = try c.decodeIfPresent(String.self, forKey: .instrumentSpecName)
        durationS = try c.decodeIfPresent(Double.self, forKey: .durationS)
        likeCount = try c.decodeIfPresent(Int.self, forKey: .likeCount) ?? 0
        likedByMe = try c.decodeIfPresent(Bool.self, forKey: .likedByMe) ?? false
        createdAt = try c.decode(String.self, forKey: .createdAt)
    }
}

enum ListenFormat {
    /// `m:ss`, rounded half up (42.5 s is 0:43).
    static func time(_ seconds: Double) -> String {
        let total = seconds.isFinite ? max(0, Int((seconds).rounded(.toNearestOrAwayFromZero))) : 0
        return "\(total / 60):" + String(format: "%02d", total % 60)
    }
}

/// The keyset cursor after a row: Top pages by (likes, created_at, id), the others by (created_at, id).
struct ListenCursor: Equatable {
    var likes: Int?
    var createdAt: String
    var id: UUID

    init(likes: Int?, createdAt: String, id: UUID) {
        self.likes = likes
        self.createdAt = createdAt
        self.id = id
    }

    init(after track: ListenTrack, mode: ListenMode) {
        self.init(likes: mode == .top ? track.likeCount : nil, createdAt: track.createdAt, id: track.id)
    }
}

/// The parameters of `listen_tracks`. Absent values are left out, so the function's defaults apply.
struct ListenTracksParams: Encodable, Equatable {
    let p_platform: String
    let p_app_version: String
    let p_mode: String
    var p_creator: UUID?
    var p_after_likes: Int?
    var p_after_created_at: String?
    var p_after_id: UUID?
    let p_limit: Int

    init(mode: ListenMode, creator: UUID?, after cursor: ListenCursor?, limit: Int,
         appVersion: String = RemoteConfig.bundleVersion) {
        p_platform = RemoteConfig.platform
        p_app_version = appVersion
        p_mode = mode.rawValue
        p_creator = mode == .creator ? creator : nil
        if let cursor {
            p_after_likes = mode == .top ? cursor.likes : nil
            p_after_created_at = cursor.createdAt
            p_after_id = cursor.id
        }
        p_limit = min(30, max(1, limit))
    }
}

struct ListenPageRequest: Equatable {
    var mode: ListenMode
    var creator: UUID?
    var after: ListenCursor?
    var limit: Int
}

/// A post's Listen state, read by the owner's post sheet.
struct ListenPostState: Equatable {
    var excluded: Bool
    var isPlayAlong: Bool
}

enum ListenError: Error, Equatable {
    /// `LISTEN_OFF`: the server switch is off for this platform and version.
    case off
    case badRequest
    case signedOut
    /// The post is gone (404/410 or no row).
    case gone
    /// A write changed nothing or failed.
    case saveFailed
    case network

    /// Maps a PostgREST error body's message.
    static func fromServer(message: String?) -> ListenError {
        let text = message ?? ""
        if text.contains("LISTEN_OFF") { return .off }
        if text.contains("LISTEN_BAD_REQUEST") { return .badRequest }
        return .network
    }

    static func from(_ error: Error) -> ListenError {
        if let error = error as? ListenError { return error }
        if let error = error as? PostgrestError { return fromServer(message: error.message) }
        return .network
    }
}

/// Everything Listen asks the backend.
@MainActor
protocol ListenServicing: AnyObject {
    func tracks(_ request: ListenPageRequest) async throws -> [ListenTrack]
    /// nil when the probe failed.
    func hasAnyFollows(user: UUID) async -> Bool?
    /// The account setting; true when the creator has no `listen_preferences` row (opt-out).
    func includePosts(user: UUID) async throws -> Bool
    /// Whether the user owns at least one post (for the one-time notice); nil when the probe failed.
    func hasPosts(user: UUID) async -> Bool?
    func setIncludePosts(_ include: Bool) async throws
    func postState(video: UUID) async throws -> ListenPostState
    func setPostIncluded(_ included: Bool, video: UUID) async throws
    func setLiked(_ liked: Bool, video: UUID, user: UUID) async throws
    func report(_ video: UUID, reason: FeedService.ReportReason, user: UUID) async throws
    func block(_ creator: UUID, user: UUID) async throws
    func video(id: UUID) async throws -> Video?
    func isFollowing(_ creator: UUID, user: UUID) async -> Bool
    func setFollowing(_ follow: Bool, creator: UUID, user: UUID) async throws
}

// MARK: - Live

@MainActor
final class ListenLiveService: ListenServicing {
    func tracks(_ request: ListenPageRequest) async throws -> [ListenTrack] {
        let params = ListenTracksParams(mode: request.mode, creator: request.creator, after: request.after, limit: request.limit)
        do {
            return try await supabase.rpc("listen_tracks", params: params).execute().value
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw ListenError.from(error)
        }
    }

    func hasAnyFollows(user: UUID) async -> Bool? {
        struct Row: Decodable { let followee_id: UUID }
        guard let rows: [Row] = try? await supabase.from("follows").select("followee_id")
            .eq("follower_id", value: user.uuidString.lowercased()).limit(1).execute().value else { return nil }
        return !rows.isEmpty
    }

    func includePosts(user: UUID) async throws -> Bool {
        struct Row: Decodable { let include_posts: Bool }
        let rows: [Row] = try await supabase.from("listen_preferences").select("include_posts")
            .eq("user_id", value: user).limit(1).execute().value
        // No row means included (opt-out, L4).
        return rows.first?.include_posts ?? true
    }

    func hasPosts(user: UUID) async -> Bool? {
        struct Row: Decodable { let id: UUID }
        guard let rows: [Row] = try? await supabase.from("videos").select("id")
            .eq("user_id", value: user).limit(1).execute().value else { return nil }
        return !rows.isEmpty
    }

    func setIncludePosts(_ include: Bool) async throws {
        // Only the setting: user_id defaults to the caller on the server and is never sent.
        struct Body: Encodable { let include_posts: Bool }
        try await supabase.from("listen_preferences").upsert(Body(include_posts: include), onConflict: "user_id").execute()
    }

    func postState(video: UUID) async throws -> ListenPostState {
        struct Row: Decodable { let listen_excluded: Bool?; let is_play_along: Bool? }
        let rows: [Row] = try await supabase.from("videos").select("listen_excluded,is_play_along")
            .eq("id", value: video).limit(1).execute().value
        guard let row = rows.first else { throw ListenError.gone }
        return ListenPostState(excluded: row.listen_excluded ?? false, isPlayAlong: row.is_play_along ?? false)
    }

    func setPostIncluded(_ included: Bool, video: UUID) async throws {
        struct Body: Encodable { let listen_excluded: Bool }
        struct Row: Decodable { let id: UUID }
        let rows: [Row]
        do {
            rows = try await supabase.from("videos").update(Body(listen_excluded: !included), returning: .representation)
                .eq("id", value: video).execute().value
        } catch {
            throw ListenError.saveFailed
        }
        // The owner policy matches only the caller's own post; 0 rows changed is a failure.
        guard !rows.isEmpty else { throw ListenError.saveFailed }
    }

    func setLiked(_ liked: Bool, video: UUID, user: UUID) async throws {
        try await FeedService.setLiked(liked, video: video, user: user)
    }

    func report(_ video: UUID, reason: FeedService.ReportReason, user: UUID) async throws {
        try await FeedService.report(video, reason: reason, user: user)
    }

    func block(_ creator: UUID, user: UUID) async throws {
        try await FeedService.block(creator, user: user)
    }

    func video(id: UUID) async throws -> Video? {
        try await FeedService.video(id: id)
    }

    func isFollowing(_ creator: UUID, user: UUID) async -> Bool {
        await FeedService.isFollowing(creator, user: user)
    }

    func setFollowing(_ follow: Bool, creator: UUID, user: UUID) async throws {
        try await FeedService.setFollowing(follow, target: creator, user: user)
    }
}

#if DEBUG
// MARK: - Fixture (DEBUG only)

/// `HANDSTRUDEL_LISTEN_FIXTURE`: a JSON array of tracks (the contract's `sample_page`), or `off`.
/// UI tests and unit tests run Listen against this instead of a backend.
@MainActor
final class ListenFixtureService: ListenServicing {
    static let environmentKey = "HANDSTRUDEL_LISTEN_FIXTURE"

    var pages: [ListenTrack]
    var off: Bool
    var follows = false
    /// No row: included (opt-out).
    var includePostsValue = true
    var hasPostsValue: Bool? = false
    var postStates: [UUID: ListenPostState] = [:]
    var failWrites = false
    private(set) var calls: [String] = []
    /// The cursors next-page requests were sent with.
    private(set) var cursors: [ListenCursor] = []

    init(tracks: [ListenTrack], off: Bool = false) {
        pages = tracks
        self.off = off
    }

    static func fromEnvironment(_ environment: [String: String] = ProcessInfo.processInfo.environment) -> ListenFixtureService? {
        guard let value = environment[environmentKey]?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else {
            return nil
        }
        if value == "off" { return ListenFixtureService(tracks: [], off: true) }
        let tracks = (try? JSONDecoder().decode([ListenTrack].self, from: Data(value.utf8))) ?? []
        return ListenFixtureService(tracks: tracks)
    }

    func tracks(_ request: ListenPageRequest) async throws -> [ListenTrack] {
        calls.append("tracks:\(request.mode.rawValue)\(request.after == nil ? "" : ":after")")
        if let after = request.after { cursors.append(after) }
        if off { throw ListenError.off }
        // One page: everything after the first page is empty.
        guard request.after == nil else { return [] }
        if request.mode == .creator { return pages.filter { $0.userId == request.creator } }
        return Array(pages.prefix(request.limit))
    }

    func hasAnyFollows(user: UUID) async -> Bool? { follows }

    func includePosts(user: UUID) async throws -> Bool {
        if off { throw ListenError.network }
        return includePostsValue
    }

    func hasPosts(user: UUID) async -> Bool? {
        calls.append("hasPosts")
        return hasPostsValue
    }

    func setIncludePosts(_ include: Bool) async throws {
        calls.append("setIncludePosts:\(include)")
        if failWrites { throw ListenError.saveFailed }
        includePostsValue = include
    }

    func postState(video: UUID) async throws -> ListenPostState {
        postStates[video] ?? ListenPostState(excluded: false, isPlayAlong: false)
    }

    func setPostIncluded(_ included: Bool, video: UUID) async throws {
        calls.append("setPostIncluded:\(included)")
        if failWrites { throw ListenError.saveFailed }
        var state = postStates[video] ?? ListenPostState(excluded: false, isPlayAlong: false)
        state.excluded = !included
        postStates[video] = state
    }

    func setLiked(_ liked: Bool, video: UUID, user: UUID) async throws {
        calls.append("like:\(liked)")
        if failWrites { throw ListenError.network }
    }

    func report(_ video: UUID, reason: FeedService.ReportReason, user: UUID) async throws {
        calls.append("report")
    }

    func block(_ creator: UUID, user: UUID) async throws {
        calls.append("block")
    }

    func video(id: UUID) async throws -> Video? { nil }

    func isFollowing(_ creator: UUID, user: UUID) async -> Bool { false }

    func setFollowing(_ follow: Bool, creator: UUID, user: UUID) async throws {
        calls.append("follow:\(follow)")
    }
}
#endif
