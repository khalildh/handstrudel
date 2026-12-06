import Foundation

struct Profile: Codable, Equatable, Identifiable {
    let id: UUID
    var username: String?
    var displayName: String?
    var avatarKey: String?
    var acceptedTermsAt: Date?

    enum CodingKeys: String, CodingKey {
        case id, username
        case displayName = "display_name"
        case avatarKey = "avatar_key"
        case acceptedTermsAt = "accepted_terms_at"
    }

    /// Lowercase letters, digits and underscores, 3–20 characters (matches the DB check).
    static func isValidUsername(_ s: String) -> Bool {
        s.range(of: "^[a-z0-9_]{3,20}$", options: .regularExpression) != nil
    }

    /// Normalizes what the user typed into a candidate username.
    static func normalizeUsername(_ s: String) -> String {
        String(s.lowercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_") }.prefix(20))
    }
}

struct VideoEngagement: Decodable, Equatable {
    let saves: Int
    let shares: Int
    let remixes: Int
    let reposts: Int?
    let repostedByMe: Bool?

    enum CodingKeys: String, CodingKey {
        case saves, shares, remixes, reposts
        case repostedByMe = "reposted_by_me"
    }
}

struct Video: Codable, Equatable, Identifiable {
    let id: UUID
    let userId: UUID
    let videoKey: String
    let thumbKey: String
    var caption: String
    var instrument: String?
    var mode: String?
    var durationS: Double?
    var width: Int?
    var height: Int?
    var likeCount: Int
    var viewCount: Int?
    var hidden: Bool?
    let createdAt: Date
    private var rawCreatedAt: String?
    // Joined in the `feed_videos` view only.
    var username: String?
    var displayName: String?
    var avatarKey: String?
    var likedByMe: Bool?
    var soundSetup: SoundSetup?
    var commentsEnabled: Bool?
    var commentCount: Int?
    var backingEnabled: Bool?
    var sourceVideoId: UUID?
    var sourceUsername: String?
    var savedAt: Date?
    var activityAt: String?
    var repostedBy: String?
    var repostedByID: UUID?
    /// Whether the post saved its notes for "Learn to play" (nil when the source didn't say).
    var hasNoteTrack: Bool?
    /// The visible post this take answers ("Reply to @handle"), and how many visible takes answer this one.
    var replyToId: UUID?
    var replyToUsername: String?
    var replyCount: Int?
    /// The instrument the take was played on: the chip's details. The file itself is fetched
    /// only when a viewer plays, saves or remixes it.
    var postInstrument: PostInstrumentSummary?

    enum CodingKeys: String, CodingKey {
        case id, caption, instrument, mode, width, height, hidden, username
        case userId = "user_id"
        case videoKey = "video_key"
        case thumbKey = "thumb_key"
        case durationS = "duration_s"
        case likeCount = "like_count"
        case viewCount = "view_count"
        case createdAt = "created_at"
        case likedByMe = "liked_by_me"
        case displayName = "display_name"
        case avatarKey = "avatar_key"
        case soundSetup = "sound_setup"
        case commentsEnabled = "comments_enabled"
        case commentCount = "comment_count"
        case backingEnabled = "backing_enabled"
        case sourceVideoId = "source_video_id"
        case sourceUsername = "source_username"
        case savedAt = "saved_at"
        case activityAt = "activity_at"
        case repostedBy = "reposted_by"
        case repostedByID = "reposted_by_id"
        case hasNoteTrack = "has_note_track"
        case replyToId = "reply_to_id"
        case replyToUsername = "reply_to_username"
        case replyCount = "reply_count"
    }

    /// Read-only keys that aren't part of the stored video row model.
    private enum ExtraKeys: String, CodingKey { case noteTrack = "note_track" }

    init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: CodingKeys.self)
        postInstrument = try? PostInstrumentSummary(from: decoder)
        id = try row.decode(UUID.self, forKey: .id)
        userId = try row.decode(UUID.self, forKey: .userId)
        videoKey = try row.decode(String.self, forKey: .videoKey)
        thumbKey = try row.decode(String.self, forKey: .thumbKey)
        caption = try row.decode(String.self, forKey: .caption)
        instrument = try row.decodeIfPresent(String.self, forKey: .instrument)
        mode = try row.decodeIfPresent(String.self, forKey: .mode)
        durationS = try row.decodeIfPresent(Double.self, forKey: .durationS)
        width = try row.decodeIfPresent(Int.self, forKey: .width)
        height = try row.decodeIfPresent(Int.self, forKey: .height)
        likeCount = try row.decode(Int.self, forKey: .likeCount)
        viewCount = try row.decodeIfPresent(Int.self, forKey: .viewCount)
        hidden = try row.decodeIfPresent(Bool.self, forKey: .hidden)
        createdAt = try row.decode(Date.self, forKey: .createdAt)
        rawCreatedAt = try? row.decode(String.self, forKey: .createdAt)
        username = try row.decodeIfPresent(String.self, forKey: .username)
        displayName = try row.decodeIfPresent(String.self, forKey: .displayName)
        avatarKey = try row.decodeIfPresent(String.self, forKey: .avatarKey)
        likedByMe = try row.decodeIfPresent(Bool.self, forKey: .likedByMe)
        let setup = try? row.decode(SoundSetup.self, forKey: .soundSetup)
        soundSetup = setup?.isValid == true ? setup : nil
        commentsEnabled = try row.decodeIfPresent(Bool.self, forKey: .commentsEnabled)
        commentCount = try row.decodeIfPresent(Int.self, forKey: .commentCount)
        backingEnabled = try row.decodeIfPresent(Bool.self, forKey: .backingEnabled)
        sourceVideoId = try row.decodeIfPresent(UUID.self, forKey: .sourceVideoId)
        sourceUsername = try row.decodeIfPresent(String.self, forKey: .sourceUsername)
        savedAt = try row.decodeIfPresent(Date.self, forKey: .savedAt)
        activityAt = try row.decodeIfPresent(String.self, forKey: .activityAt)
        repostedBy = try row.decodeIfPresent(String.self, forKey: .repostedBy)
        repostedByID = try row.decodeIfPresent(UUID.self, forKey: .repostedByID)
        replyToId = try row.decodeIfPresent(UUID.self, forKey: .replyToId)
        replyToUsername = try row.decodeIfPresent(String.self, forKey: .replyToUsername)
        replyCount = try row.decodeIfPresent(Int.self, forKey: .replyCount)
        if let flag = try? row.decodeIfPresent(Bool.self, forKey: .hasNoteTrack) {
            hasNoteTrack = flag
        } else if let extra = try? decoder.container(keyedBy: ExtraKeys.self), extra.contains(.noteTrack) {
            // Rows read straight from `videos` carry the track itself.
            hasNoteTrack = (try? extra.decodeNil(forKey: .noteTrack)) == false
        }
    }
    var videoURL: URL { SocialConfig.mediaURL(videoKey) }
    var feedCursorTimestamp: String { rawCreatedAt ?? ISO8601DateFormatter.feed.string(from: createdAt) }
    var thumbURL: URL { SocialConfig.mediaURL(thumbKey) }
    var watchURL: URL {
        var url = URLComponents(url: SocialConfig.watchURL, resolvingAgainstBaseURL: false)!
        url.queryItems = [URLQueryItem(name: "v", value: id.uuidString.lowercased())]
        return url.url ?? videoURL
    }
}

/// Post details sent after the video and thumbnail upload to private storage.
struct VideoPostFields: Codable, Equatable {
    let caption: String
    let instrument: String?
    let mode: String?
    let durationS: Double
    let width: Int
    let height: Int
    var soundSetup: SoundSetup? = nil
    var noteTrack: NoteTrack? = nil
    var commentsEnabled: Bool? = nil
    var backingEnabled: Bool? = nil
    var sourceVideoId: UUID? = nil
    var replyToId: UUID? = nil
    /// The instrument file (structure only; the sound is `soundSetup`), shared with or without it.
    var instrumentSpec: InstrumentDocument? = nil
    /// The post the instrument came from; the server decides copy or remix and credits it.
    var instrumentSourceId: UUID? = nil
    var instrumentRemixesAllowed: Bool? = nil
    var instrumentAIGenerated: Bool? = nil

    enum CodingKeys: String, CodingKey {
        case caption, instrument, mode, width, height
        case replyToId = "reply_to_id"
        case durationS = "duration_s"
        case soundSetup = "sound_setup"
        case noteTrack = "note_track"
        case instrumentSpec = "instrument_spec"
        case instrumentSourceId = "instrument_source_id"
        case instrumentRemixesAllowed = "instrument_remixes_allowed"
        case instrumentAIGenerated = "instrument_ai_generated"
        case commentsEnabled = "comments_enabled"
        case backingEnabled = "backing_enabled"
        case sourceVideoId = "source_video_id"
    }
}

extension VideoPostFields {
    /// Add the take's instrument: the file, its source post for credit, "Allow remixes" and the AI flag.
    mutating func attach(_ played: PostedInstrument?, allowRemixes: Bool) {
        instrumentSpec = played?.document
        instrumentSourceId = played?.sourceVideoID
        instrumentRemixesAllowed = played == nil ? nil : allowRemixes
        instrumentAIGenerated = played?.document.isAIGenerated == true ? true : nil
    }
}

enum DraftPostSubmission: Codable, Equatable {
    case pending(id: UUID, fields: VideoPostFields)
    case published(id: UUID)

    var isPending: Bool {
        if case .pending = self { return true }
        return false
    }
}

struct SignUploadRequest: Encodable {
    let videoBytes: Int
    let thumbBytes: Int
    let moderationVersion = 2
}

struct VideoComment: Codable, Equatable, Identifiable {
    let id: UUID
    let videoId: UUID
    let userId: UUID
    let parentId: UUID?
    let body: String
    let createdAt: Date
    let username: String
    let replyCount: Int
    var likeCount: Int?
    var likedByMe: Bool?

    static let maxLength = 300

    mutating func applyLike(_ liked: Bool) {
        guard let count = likeCount, (likedByMe == true) != liked else { return }
        likeCount = max(0, count + (liked ? 1 : -1))
        likedByMe = liked
    }

    static func trimmed(_ input: String) -> String {
        input.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func isValidBody(_ input: String) -> Bool {
        (1...maxLength).contains(trimmed(input).unicodeScalars.count)
    }

    enum CodingKeys: String, CodingKey {
        case id, body, username
        case videoId = "video_id"
        case userId = "user_id"
        case parentId = "parent_id"
        case createdAt = "created_at"
        case replyCount = "reply_count"
        case likeCount = "like_count"
        case likedByMe = "liked_by_me"
    }
}

enum CommentReportReason: String, CaseIterable, Identifiable {
    case harassment, sexual, violence, spam, other
    var id: Self { self }

    var title: String {
        switch self {
        case .harassment: return "Hate or harassment"
        case .sexual: return "Sexual content"
        case .violence: return "Violence or self-harm"
        case .spam: return "Spam or scam"
        case .other: return "Something else"
        }
    }
}

struct CreatorActivity: Decodable, Identifiable {
    let id: UUID
    let videoId: UUID
    let commentId: UUID?
    let kind: Kind
    let createdAt: Date
    let timestamp: String
    var readAt: Date?
    let username: String
    let body: String
    let likeCount: Int?

    enum Kind: String, Decodable {
        case comment, reply
        case videoLike = "video_like"
        case commentLike = "comment_like"
        case replyLike = "reply_like"

        var isLike: Bool { self != .comment && self != .reply }

        var icon: String {
            switch self {
            case .comment: return "bubble.left"
            case .reply: return "arrowshape.turn.up.left"
            default: return "heart.fill"
            }
        }

        var commentAction: String {
            self == .reply || self == .replyLike ? "View reply" : "View comment"
        }
    }

    var title: String {
        let actor = "@\(username)"
        let others = max(0, (likeCount ?? 1) - 1)
        let who = others == 0 ? actor : "\(actor) and \(others) \(others == 1 ? "other" : "others")"
        switch kind {
        case .comment: return "\(actor) commented on your video"
        case .reply: return "\(actor) replied to you"
        case .videoLike: return "\(who) liked your video"
        case .commentLike: return "\(who) liked your comment"
        case .replyLike: return "\(who) liked your reply"
        }
    }

    enum CodingKeys: String, CodingKey {
        case id, kind, username, body
        case videoId = "video_id"
        case commentId = "comment_id"
        case createdAt = "created_at"
        case readAt = "read_at"
        case likeCount = "like_count"
    }

    init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: CodingKeys.self)
        id = try row.decode(UUID.self, forKey: .id)
        videoId = try row.decode(UUID.self, forKey: .videoId)
        commentId = try row.decodeIfPresent(UUID.self, forKey: .commentId)
        kind = try row.decode(Kind.self, forKey: .kind)
        createdAt = try row.decode(Date.self, forKey: .createdAt)
        timestamp = (try? row.decode(String.self, forKey: .createdAt)) ?? ISO8601DateFormatter.feed.string(from: createdAt)
        readAt = try row.decodeIfPresent(Date.self, forKey: .readAt)
        username = try row.decode(String.self, forKey: .username)
        body = try row.decode(String.self, forKey: .body)
        likeCount = try row.decodeIfPresent(Int.self, forKey: .likeCount)
    }
}

struct PublicCreator: Decodable, Identifiable {
    let id: UUID
    let username: String
    let displayName: String?
    let avatarKey: String?
    let likesReceived: Int?
    let viewsReceived: Int?
    enum CodingKeys: String, CodingKey {
        case id, username
        case displayName = "display_name"
        case avatarKey = "avatar_key"
        case likesReceived = "likes_received"
        case viewsReceived = "views_received"
    }

    init?(visibleVideo: Video) {
        guard let username = visibleVideo.username else { return nil }
        id = visibleVideo.userId
        self.username = username
        displayName = visibleVideo.displayName
        avatarKey = visibleVideo.avatarKey
        likesReceived = nil
        viewsReceived = nil
    }
}

struct PostSearch: Equatable {
    let text: String
    let filter: String
    let isHandleSearch: Bool

    var broaderInput: String? {
        // Removing one @ must not leave another handle-scoped query.
        guard isHandleSearch, !text.hasPrefix("@") else { return nil }
        return text
    }

    init?(_ input: String) {
        let cleaned = input.replacingOccurrences(of: "\0", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        let byHandle = cleaned.hasPrefix("@")
        let text = String((byHandle ? cleaned.dropFirst() : cleaned[...]).prefix(80))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.count >= 2 else { return nil }
        self.text = text
        isHandleSearch = byHandle

        // Escape the literal pattern first, then quote it for PostgREST's logic grammar.
        let metacharacters = "\\.^$|?*+()[]{}"
        let pattern = text.map { metacharacters.contains($0) ? "\\\($0)" : String($0) }.joined()
        let quoted = pattern.replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "\"", with: "\\\"")
        let columns = byHandle ? ["username"] : ["caption", "instrument", "username", "display_name"]
        filter = columns.map { "\($0).imatch.\"\(quoted)\"" }.joined(separator: ",")
    }

    func filter(after cursor: String?) -> String {
        guard let cursor else { return filter }
        return "and(or(\(filter)),or(\(cursor)))"
    }
}

struct BackingCredit: Codable, Equatable {
    let videoId: UUID
    let username: String
}

struct WeeklyChallenge: Decodable, Identifiable {
    let id: UUID
    let sourceVideoID: UUID
    let title: String
    let prompt: String
    let endsAt: Date

    enum CodingKeys: String, CodingKey {
        case id, title, prompt
        case sourceVideoID = "source_video_id"
        case endsAt = "ends_at"
    }
}

enum PerformanceLink: Equatable {
    case watch(UUID), comments(UUID), sound(UUID), playAlong(UUID)
    /// A "Challenge a friend" link: the post, opened with the reply recorder ready.
    case challenge(UUID)

    init?(url: URL) {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.user == nil, parts.password == nil, parts.port == nil else { return nil }
        if parts.scheme == "https", parts.host == SocialConfig.watchURL.host,
           ["/watch", "/watch/"].contains(parts.path) {
            let IDs = parts.queryItems?.filter { $0.name == "v" } ?? []
            guard IDs.count == 1, let value = IDs.first?.value, let id = UUID(uuidString: value) else { return nil }
            let challenged = parts.queryItems?.contains(ChallengeLink.marker) == true
            self = challenged ? .challenge(id) : .watch(id)
            return
        }
        guard parts.scheme == "handstrudel", let kind = parts.host, url.pathComponents.count == 2,
              let id = UUID(uuidString: url.lastPathComponent) else { return nil }
        switch kind {
        case "watch": self = .watch(id)
        case "comments": self = .comments(id)
        case "sound": self = .sound(id)
        case "play": self = .playAlong(id)
        case "reply": self = .challenge(id)
        default: return nil
        }
    }

    var videoID: UUID {
        switch self {
        case .watch(let id), .comments(let id), .sound(let id), .playAlong(let id), .challenge(let id): return id
        }
    }
}

struct SignUploadResponse: Decodable {
    let id: UUID
    let videoUploadUrl: URL
    let thumbUploadUrl: URL
}

struct PublishUploadRequest: Encodable {
    let action: String
    let id: UUID
    var fields: VideoPostFields? = nil
}

struct PublishUploadResponse: Decodable {
    enum Status: String, Decodable { case reserved, checking, published, held, failed }
    let status: Status
}

/// Asks the Music tab to teach a post's notes in Learn mode.
struct LearnToPlayRequest {
    let videoID: UUID
    let setup: SoundSetup
    let title: String

    init?(video: Video) {
        guard video.hasNoteTrack == true, let setup = video.soundSetup else { return nil }
        videoID = video.id
        self.setup = setup
        title = video.username.map { "@\($0)'s part" } ?? "This performance"
    }

    /// Registers the lesson; the caller then opens `setup` the same way as "Play this sound".
    func send() { NotificationCenter.default.post(name: .learnToPlayPost, object: self) }
}

extension Notification.Name {
    static let learnToPlayPost = Notification.Name("learnToPlayPost")
}
