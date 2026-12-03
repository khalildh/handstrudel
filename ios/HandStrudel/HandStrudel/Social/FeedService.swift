import Foundation
import Supabase

/// Reads the public feed and performs the social actions on it.
/// Social writes act as the caller; public view reports use an anonymous receipt.
enum FeedService {
    /// Posts per page (`feed.page_size`), fixed at launch so paging stays consistent.
    static let pageSize = RemoteConfig.launchFeedPageSize
    static let commentPageSize = 20
    static let activityPageSize = 25

    private struct VideoTarget: Encodable { let target_video: UUID }

    static func engagement(for video: UUID) async throws -> VideoEngagement? {
        func load(_ rpc: String) async throws -> VideoEngagement? {
            let rows: [VideoEngagement] = try await supabase.rpc(rpc, params: VideoTarget(target_video: video)).execute().value
            return rows.first
        }
        do { return try await load("video_engagement_v2") }
        catch let error as PostgrestError where isMissingFunction(error) { return try await load("video_engagement") }
    }

    static func setReposted(_ repost: Bool, video: UUID) async throws -> VideoEngagement? {
        struct Parameters: Encodable { let target_video: UUID; let repost: Bool }
        do {
            let rows: [VideoEngagement] = try await supabase.rpc("set_video_repost", params: Parameters(target_video: video, repost: repost))
                .execute().value
            return rows.first
        } catch let error as PostgrestError where isMissingFunction(error) { throw Unavailable.reposts }
    }

    static func recordShare(for video: UUID) async throws {
        try await supabase.rpc("record_video_share", params: VideoTarget(target_video: video)).execute()
    }

    static func recordView(video: UUID, receipt: UUID) async throws -> Int? {
        struct ViewReport: Encodable {
            let target_video: UUID
            let watch_receipt: UUID
        }
        return try await supabase.rpc("record_video_view", params: ViewReport(target_video: video, watch_receipt: receipt))
            .execute().value
    }

    enum Unavailable: LocalizedError {
        case bookmarks, activity, reposts

        var errorDescription: String? {
            switch self {
            case .bookmarks: return "Saving posts isn't available yet."
            case .activity: return "Notifications aren't available yet."
            case .reposts: return "Reposting isn't available yet."
            }
        }
    }

    static func activity(after last: CreatorActivity? = nil,
                         from: (String) -> PostgrestQueryBuilder = supabase.from) async throws -> [CreatorActivity] {
        func load(_ view: String) async throws -> [CreatorActivity] {
            let query = from(view).select()
            if let last {
                let date = last.timestamp
                _ = query.or("created_at.lt.\(date),and(created_at.eq.\(date),id.lt.\(last.id.uuidString.lowercased()))")
            }
            return try await query.order("created_at", ascending: false).order("id", ascending: false)
                .limit(activityPageSize).execute().value
        }
        do {
            return try await load("activity_inbox_v2")
        } catch let error as PostgrestError where isMissingView(error) {
            do { return try await load("activity_inbox") }
            catch let legacyError as PostgrestError where isMissingView(legacyError) { throw Unavailable.activity }
        }
    }

    static func hasUnreadActivity() async throws -> Bool {
        struct Item: Decodable { let id: UUID }
        func check(_ view: String) async throws -> Bool {
            let items: [Item] = try await supabase.from(view).select("id")
                .is("read_at", value: nil).limit(1).execute().value
            return !items.isEmpty
        }
        do { return try await check("activity_inbox_v2") }
        catch let error as PostgrestError where isMissingView(error) { return try await check("activity_inbox") }
    }

    static func markActivityRead(_ item: CreatorActivity) async throws {
        struct Parameters: Encodable { let target_item: UUID; var seen_at: String? = nil }
        let rpc = item.kind.isLike ? "mark_like_activity_read" : "mark_creator_activity_read"
        try await supabase.rpc(rpc, params: Parameters(target_item: item.id, seen_at: item.kind.isLike ? item.timestamp : nil)).execute()
    }

    static func creator(id: UUID, from: (String) -> PostgrestQueryBuilder = supabase.from) async throws -> PublicCreator? {
        do {
            let profiles: [PublicCreator] = try await from("public_creators").select()
                .eq("id", value: id).limit(1).execute().value
            return profiles.first
        } catch let error as PostgrestError where isMissingView(error) {
            // Older deployments only expose creator identity on visible feed rows.
            let videos: [Video] = try await from("feed_videos").select()
                .eq("user_id", value: id).order("created_at", ascending: false)
                .limit(1).execute().value
            return videos.first.flatMap(PublicCreator.init(visibleVideo:))
        }
    }

    static func comment(id: UUID, video: UUID) async throws -> VideoComment? {
        let rows: [VideoComment] = try await supabase.from("video_comments").select()
            .eq("id", value: id).eq("video_id", value: video).limit(1).execute().value
        return rows.first
    }

    static func video(id: UUID) async throws -> Video? {
        let rows: [Video] = try await supabase.from("feed_videos").select()
            .eq("id", value: id).limit(1).execute().value
        return rows.first
    }

    /// The notes behind "Learn to play", read only when a viewer opens it.
    static func noteTrack(for video: UUID) async throws -> NoteTrack? {
        struct Row: Decodable { let note_track: NoteTrack? }
        let rows: [Row] = try await supabase.from("videos").select("note_track")
            .eq("id", value: video).limit(1).execute().value
        return rows.first?.note_track.flatMap { $0.isValid ? $0 : nil }
    }

    static func bookmarks(after last: Video? = nil,
                          from: (String) -> PostgrestQueryBuilder = supabase.from) async throws -> [Video] {
        let query = from("saved_videos").select()
        if let last, let date = last.savedAt {
            let ts = ISO8601DateFormatter.feed.string(from: date)
            _ = query.or("saved_at.lt.\(ts),and(saved_at.eq.\(ts),id.lt.\(last.id.uuidString.lowercased()))")
        }
        do {
            return try await query.order("saved_at", ascending: false).order("id", ascending: false)
                .limit(pageSize).execute().value
        } catch let error as PostgrestError where isMissingView(error) {
            throw Unavailable.bookmarks
        }
    }

    static func savedVideoIDs(_ ids: [UUID]) async throws -> Set<UUID> {
        guard !ids.isEmpty else { return [] }
        struct Row: Decodable { let video_id: UUID }
        let rows: [Row] = try await supabase.from("video_bookmarks").select("video_id")
            .in("video_id", values: ids.map { $0.uuidString.lowercased() }).execute().value
        return Set(rows.map(\.video_id))
    }

    static func setBookmark(_ saved: Bool, video: UUID, user: UUID,
                            client: PostgrestClient = supabase.schema("public")) async throws {
        struct Parameters: Encodable { let target_video: UUID; let save: Bool }
        do {
            try await client.rpc("set_video_bookmark", params: Parameters(target_video: video, save: saved)).execute()
            return
        } catch let error as PostgrestError where error.code == "PGRST202" {}
        do {
            if saved {
                struct Row: Encodable { let video_id: UUID }
                try await client.from("video_bookmarks").insert(Row(video_id: video), returning: .minimal).execute()
            } else {
                try await client.from("video_bookmarks").delete()
                    .eq("user_id", value: user).eq("video_id", value: video).execute()
            }
        } catch let error as PostgrestError where saved && error.code == "23505" {
            // An existing bookmark is already saved.
        } catch let error as PostgrestError where isMissingView(error) {
            throw Unavailable.bookmarks
        }
    }

    static func audioDownloadsAllowed(_ ids: [UUID]) async throws -> Set<UUID> {
        guard !ids.isEmpty else { return [] }
        struct Row: Decodable { let video_id: UUID }
        let rows: [Row] = try await supabase.from("video_audio_downloads").select("video_id")
            .in("video_id", values: ids.map { $0.uuidString.lowercased() }).execute().value
        return Set(rows.map(\.video_id))
    }

    static func setAudioDownloadsAllowed(_ allowed: Bool, video: UUID) async throws {
        if allowed {
            struct Row: Encodable { let video_id: UUID }
            do {
                try await supabase.from("video_audio_downloads").insert(Row(video_id: video), returning: .minimal).execute()
            } catch let error as PostgrestError where error.code == "23505" {}
        } else {
            try await supabase.from("video_audio_downloads").delete().eq("video_id", value: video).execute()
        }
    }

    static func weeklyChallenge() async throws -> WeeklyChallenge? {
        let rows: [WeeklyChallenge] = try await supabase.from("weekly_challenges").select()
            .limit(1).execute().value
        return rows.first
    }

    static func comments(video: UUID, parent: UUID? = nil, offset: Int = 0) async throws -> [VideoComment] {
        let thread = supabase.from("video_comments").select().eq("video_id", value: video)
        let query = parent.map { thread.eq("parent_id", value: $0) } ?? thread.is("parent_id", value: nil)
        return try await query.order("created_at", ascending: parent != nil)
            .order("id", ascending: parent != nil)
            .range(from: offset, to: offset + commentPageSize - 1).execute().value
    }

    static func addComment(video: UUID, parent: UUID?, text: String) async throws {
        struct Row: Encodable { let video_id: UUID; let parent_id: UUID?; let body: String }
        do {
            try await supabase.from("comments")
                .insert(Row(video_id: video, parent_id: parent, body: text), returning: .minimal).execute()
        } catch let error as PostgrestError {
            switch error.message {
            case "COMMENT_FILTERED": throw SocialError.message("This comment was filtered. Remove links or harmful language and try again.")
            case "COMMENT_RATE_LIMITED": throw SocialError.message("You're commenting quickly. Wait a minute and try again.")
            case "COMMENT_THREAD_UNAVAILABLE": throw SocialError.message("This reply thread is no longer available.")
            case "ACCOUNT_BANNED": throw SocialError.message("Your account can't comment because it broke the community guidelines. Contact support if you think this is a mistake.")
            default:
                if error.code == "42501" { throw SocialError.message("You can't comment on this video right now.") }
                throw error
            }
        }
    }

    static func deleteComment(_ id: UUID) async throws {
        struct Params: Encodable { let target_comment: UUID }
        try await supabase.rpc("delete_video_comment", params: Params(target_comment: id)).execute()
    }

    static func setCommentLiked(_ liked: Bool, comment: UUID, user: UUID,
                                from: (String) -> PostgrestQueryBuilder = supabase.from) async throws {
        let table = from("comment_likes")
        do {
            if liked {
                struct Like: Encodable { let comment_id: UUID }
                try await table.insert(Like(comment_id: comment), returning: .minimal).execute()
            } else {
                try await table.delete().eq("comment_id", value: comment).eq("user_id", value: user).execute()
            }
        } catch let error as PostgrestError where liked && error.code == "23505" {
            // An existing reaction already matches the requested state.
        } catch let error as PostgrestError where isMissingView(error) {
            throw SocialError.message("Comment likes aren't available yet.")
        } catch let error as PostgrestError where error.code == "42501" || error.code == "23503" {
            throw SocialError.message("You can't like this comment right now.")
        }
    }

    static func reportComment(_ id: UUID, reason: CommentReportReason) async throws {
        struct Row: Encodable { let comment_id: UUID; let reason: String }
        do {
            try await supabase.from("comment_reports")
                .insert(Row(comment_id: id, reason: reason.rawValue), returning: .minimal).execute()
        } catch let error as PostgrestError where error.code == "23505" {}
    }

    static func setCommentsEnabled(_ enabled: Bool, video: UUID, user: UUID) async throws {
        struct Update: Encodable { let comments_enabled: Bool }
        try await supabase.from("videos").update(Update(comments_enabled: enabled))
            .eq("id", value: video).eq("user_id", value: user).execute()
    }

    static func stopAllowingBacking(video: UUID) async throws {
        struct Update: Encodable { let backing_enabled = false }
        try await supabase.from("videos").update(Update()).eq("id", value: video).execute()
    }

    /// Newest-first page of `feed_videos` (hidden posts and blocked users are
    /// already excluded by the view). Pass the last item of the previous page.
    static func page(after last: Video? = nil, creator: UUID? = nil,
                     challenge: UUID? = nil, search: PostSearch? = nil, limit: Int = pageSize) async throws -> [Video] {
        let table = challenge == nil ? "feed_videos" : "weekly_challenge_entries"
        return try await orderedPage(
            supabase.from(table).select(), after: last, creator: creator, challenge: challenge, search: search, limit: limit
        )
    }

    static func remixes(of source: UUID, after last: Video? = nil) async throws -> [Video] {
        try await orderedPage(supabase.from("feed_videos").select().eq("source_video_id", value: source), after: last)
    }

    struct FollowingPage {
        let videos: [Video]
        var confirmedNoFollows = false
    }

    static func followingPage(user: UUID, after last: Video? = nil,
                              from: (String) -> PostgrestQueryBuilder = supabase.from) async throws -> FollowingPage {
        struct Follow: Decodable { let followee_id: UUID }
        func followsQuery() -> PostgrestFilterBuilder {
            from("follows").select("followee_id").eq("follower_id", value: user.uuidString.lowercased())
        }

        let page: [Video]
        do {
            page = try await orderedPage(from("following_activity_videos").select(), after: last, dateColumn: "activity_at")
        } catch let error as PostgrestError where isMissingView(error) {
            return try await legacyFollowingPage(after: last, from: from, followsQuery: followsQuery)
        }
        guard last == nil, page.isEmpty else { return FollowingPage(videos: page) }
        let follows: [Follow]? = try? await followsQuery().limit(1).execute().value
        return FollowingPage(videos: page, confirmedNoFollows: follows?.isEmpty == true)
    }

    private static func legacyFollowingPage(after last: Video?, from: (String) -> PostgrestQueryBuilder,
                                            followsQuery: () -> PostgrestFilterBuilder) async throws -> FollowingPage {
        struct Follow: Decodable { let followee_id: UUID }
        let page: [Video]
        do {
            page = try await orderedPage(from("following_videos").select(), after: last)
        } catch let error as PostgrestError where isMissingView(error) {
            // Query visible feed rows in bounded batches on deployments without the joined view.
            let batchSize = 100
            var afterAuthor: UUID?
            var newest: [Video] = []
            var hasFollows = false
            repeat {
                try Task.checkCancellation()
                var query = followsQuery()
                if let afterAuthor { query = query.gt("followee_id", value: afterAuthor.uuidString.lowercased()) }
                let follows: [Follow] = try await query.order("followee_id", ascending: true)
                    .limit(batchSize).execute().value
                guard !follows.isEmpty else { break }
                hasFollows = true
                let videos = from("feed_videos").select()
                    .in("user_id", values: follows.map { $0.followee_id.uuidString.lowercased() })
                newest = newestFollowedPosts(newest, try await orderedPage(videos, after: last))
                afterAuthor = follows.count == batchSize ? follows.last?.followee_id : nil
            } while afterAuthor != nil
            return FollowingPage(videos: newest, confirmedNoFollows: last == nil && !hasFollows)
        }
        guard last == nil, page.isEmpty else { return FollowingPage(videos: page) }
        // An empty view can also mean followed creators have no visible posts.
        // A failed metadata lookup doesn't turn a successful feed into an error.
        let follows: [Follow]? = try? await followsQuery().limit(1).execute().value
        return FollowingPage(videos: page, confirmedNoFollows: follows?.isEmpty == true)
    }

    private static func newestFollowedPosts(_ first: [Video], _ second: [Video]) -> [Video] {
        Array((first + second).sorted { a, b in
            a.createdAt == b.createdAt ? a.id.uuidString > b.id.uuidString : a.createdAt > b.createdAt
        }.prefix(pageSize))
    }

    private static func isMissingView(_ error: PostgrestError) -> Bool {
        error.code == "PGRST205" || error.code == "42P01"
    }

    private static func isMissingFunction(_ error: PostgrestError) -> Bool {
        error.code == "PGRST202" || error.code == "42883"
    }

    private static func orderedPage(_ base: PostgrestFilterBuilder, after last: Video?, creator: UUID? = nil,
                                    challenge: UUID? = nil, search: PostSearch? = nil, limit: Int = pageSize,
                                    dateColumn: String = "created_at") async throws -> [Video] {
        var query = base
        if let creator { query = query.eq("user_id", value: creator) }
        if let challenge { query = query.eq("challenge_id", value: challenge) }
        let cursor = last.map { last in
            // Keyset pagination on (created_at, id), matching videos_feed_idx.
            let ts = (dateColumn == "activity_at" ? last.activityAt : nil) ?? last.feedCursorTimestamp
            return "\(dateColumn).lt.\(ts),and(\(dateColumn).eq.\(ts),id.lt.\(last.id.uuidString.lowercased()))"
        }
        if let search { query = query.or(search.filter(after: cursor)) }
        else if let cursor { query = query.or(cursor) }
        return try await query
            .order(dateColumn, ascending: false)
            .order("id", ascending: false)
            .limit(limit)
            .execute().value
    }

    static func setLiked(_ liked: Bool, video: UUID, user: UUID) async throws {
        struct Row: Encodable { let user_id: UUID; let video_id: UUID }
        if liked {
            try await supabase.from("likes").insert(Row(user_id: user, video_id: video)).execute()
        } else {
            try await supabase.from("likes").delete()
                .eq("user_id", value: user).eq("video_id", value: video).execute()
        }
    }

    static func isFollowing(_ target: UUID, user: UUID) async -> Bool {
        let rows: [[String: UUID]] = (try? await supabase.from("follows").select("followee_id")
            .eq("follower_id", value: user).eq("followee_id", value: target)
            .execute().value) ?? []
        return !rows.isEmpty
    }

    struct ProfileCounts {
        let posts: Int?
        let followers: Int?
        let following: Int?
        let likesReceived: Int?
        let viewsReceived: Int?
    }

    static func profileCounts(for id: UUID, owner: Bool = false) async -> ProfileCounts {
        async let posts = try? supabase.from(owner ? "videos" : "feed_videos")
            .select("id", head: true, count: .exact).eq("user_id", value: id).execute().count
        async let followers = try? supabase.from("follows")
            .select("follower_id", head: true, count: .exact).eq("followee_id", value: id).execute().count
        async let following = try? supabase.from("follows")
            .select("followee_id", head: true, count: .exact).eq("follower_id", value: id).execute().count
        async let engagement: PublicCreator? = owner ? (try? await creator(id: id)) : nil
        let totals = await engagement
        return await ProfileCounts(posts: posts, followers: followers, following: following,
                                   likesReceived: totals?.likesReceived, viewsReceived: totals?.viewsReceived)
    }

    static func myReposts(after last: Video? = nil) async throws -> [Video] {
        do {
            return try await orderedPage(supabase.from("my_reposted_videos").select(), after: last, dateColumn: "activity_at")
        } catch let error as PostgrestError where isMissingView(error) {
            throw Unavailable.reposts
        }
    }

    static func ownerPage(user: UUID, after last: Video? = nil) async throws -> [Video] {
        try await orderedPage(supabase.from("videos").select(), after: last, creator: user)
    }

    static func followedAuthors(_ authors: Set<UUID>, user: UUID) async throws -> Set<UUID> {
        guard !authors.isEmpty else { return [] }
        struct Follow: Decodable { let followee_id: UUID }
        let rows: [Follow] = try await supabase.from("follows").select("followee_id")
            .eq("follower_id", value: user)
            .in("followee_id", values: authors.map { $0.uuidString.lowercased() }).execute().value
        return Set(rows.map(\.followee_id))
    }

    static func setFollowing(_ follow: Bool, target: UUID, user: UUID) async throws {
        struct Row: Encodable { let follower_id: UUID; let followee_id: UUID }
        if follow {
            try await supabase.from("follows").insert(Row(follower_id: user, followee_id: target)).execute()
            PushManager.shared.askAfterMilestone()
        } else {
            try await supabase.from("follows").delete()
                .eq("follower_id", value: user).eq("followee_id", value: target).execute()
        }
    }

    enum ReportReason: String, CaseIterable, Identifiable {
        case sexual = "Nudity or sexual content"
        case hate = "Hate or harassment"
        case violence = "Violence or self-harm"
        case spam = "Spam or scam"
        case stolen = "Not their content"
        case other = "Something else"
        var id: String { rawValue }
    }

    /// Reports a post. Three reports hide it automatically (DB trigger).
    static func report(_ video: UUID, reason: ReportReason, user: UUID) async throws {
        struct Row: Encodable { let reporter_id: UUID; let video_id: UUID; let reason: String }
        do {
            try await supabase.from("reports")
                .insert(Row(reporter_id: user, video_id: video, reason: reason.rawValue)).execute()
        } catch let e as PostgrestError where e.code == "23505" {
            // Already reported by this user; treat as success.
        }
    }

    /// Blocks a user: neither side sees the other's posts afterwards.
    static func block(_ target: UUID, user: UUID) async throws {
        struct Row: Encodable { let blocker_id: UUID; let blocked_id: UUID }
        do {
            try await supabase.from("blocks").insert(Row(blocker_id: user, blocked_id: target)).execute()
        } catch let e as PostgrestError where e.code == "23505" {}
        try? await setFollowing(false, target: target, user: user)
    }

    static func unblock(_ target: UUID, user: UUID) async throws {
        try await supabase.from("blocks").delete()
            .eq("blocker_id", value: user).eq("blocked_id", value: target).execute()
    }

    struct BlockedUser: Decodable, Identifiable {
        let blockedId: UUID
        let profile: Profile?
        var id: UUID { blockedId }
        enum CodingKeys: String, CodingKey { case blockedId = "blocked_id"; case profile = "profiles" }
    }

    static func blockedUsers(user: UUID) async throws -> [BlockedUser] {
        try await supabase.from("blocks")
            .select("blocked_id, profiles!blocks_blocked_id_fkey(id, username)")
            .eq("blocker_id", value: user).execute().value
    }

    static func deleteVideo(_ video: UUID) async throws {
        struct Body: Encodable { let videoId: UUID }
        try await supabase.functions.invoke("delete-video", options: FunctionInvokeOptions(body: Body(videoId: video)))
    }
}

extension ISO8601DateFormatter {
    /// Postgres timestamptz with fractional seconds, for keyset cursors.
    static let feed: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
}
