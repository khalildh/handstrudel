import Foundation

// AI songs (docs/ai-songs.md): the server's answers, the copy players see, and the link.
// Nothing here talks to the network. "Song" alone means Learn mode songs in this app, so every
// name here says AISong and every string says "AI song".

enum AISongContract {
    static let version = 1
}

// MARK: - Dates

enum AISongDates {
    private static let fractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
    private static let plain: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter
    }()

    static func parse(_ text: String) -> Date? {
        fractional.date(from: text) ?? plain.date(from: text)
    }

    static func string(_ date: Date) -> String { fractional.string(from: date) }

    /// The decoder every AI song answer goes through: UTC timestamps with milliseconds.
    static func decoder() -> JSONDecoder {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let container = try decoder.singleValueContainer()
            let text = try container.decode(String.self)
            guard let date = AISongDates.parse(text) else {
                throw DecodingError.dataCorruptedError(in: container, debugDescription: "Not a timestamp: \(text)")
            }
            return date
        }
        return decoder
    }
}

// MARK: - Lenient parts (4.2: one bad item or key never drops its neighbours)

/// An array decoded item by item: an element that doesn't decode is dropped, the rest are kept.
/// The value itself must still be an array.
struct AISongLossyArray<Element: Decodable>: Decodable {
    var items: [Element]

    private struct Skip: Decodable {
        init(from decoder: Decoder) throws {}
    }

    init(from decoder: Decoder) throws {
        var c = try decoder.unkeyedContainer()
        var items: [Element] = []
        while !c.isAtEnd {
            if let item = try? c.decode(Element.self) {
                items.append(item)
            } else if (try? c.decode(Skip.self)) == nil {
                break
            }
        }
        self.items = items
    }
}

/// An object of strings decoded key by key: a value that is not a non-blank string is left out,
/// so only that key falls back (2.1).
struct AISongLossyStrings: Decodable {
    var values: [String: String]

    private struct Key: CodingKey {
        var stringValue: String
        var intValue: Int? { nil }
        init?(stringValue: String) { self.stringValue = stringValue }
        init?(intValue: Int) { return nil }
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Key.self)
        var values: [String: String] = [:]
        for key in c.allKeys {
            if let value = try? c.decode(String.self, forKey: key),
               !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                values[key.stringValue] = value
            }
        }
        self.values = values
    }
}

// MARK: - Status (`ai_song_status`)

enum AISongSourceFormat: String, Codable, Equatable {
    case wav, m4a

    var contentType: String { self == .wav ? "audio/wav" : "audio/mp4" }
    var fileExtension: String { rawValue }
}

struct AISongSourceLimits: Decodable, Equatable {
    var format: AISongSourceFormat
    var contentType: String
    var minSeconds: Double
    var maxSeconds: Double
    var maxBytes: Int

    enum CodingKeys: String, CodingKey {
        case format, contentType = "content_type", minSeconds = "min_seconds", maxSeconds = "max_seconds"
        case maxBytes = "max_bytes"
    }
}

struct AISongConsentLink: Decodable, Equatable, Hashable {
    var label: String
    var url: String

    /// Only https links are opened.
    var openableURL: URL? {
        guard let url = URL(string: url), url.scheme?.lowercased() == "https", url.host != nil else { return nil }
        return url
    }
}

struct AISongConsent: Decodable, Equatable {
    static let defaultTitle = "Before you make an AI song"
    static let defaultAgree = "I'm 18 or older. Send my takes to Suno"

    var version: Int
    var accepted: Bool
    var acceptedAt: Date?
    var title: String
    var body: [String]
    var agree: String
    var links: [AISongConsentLink]

    enum CodingKeys: String, CodingKey {
        case version, accepted, acceptedAt = "accepted_at", title, body, agree, links
    }

    init(version: Int, accepted: Bool, acceptedAt: Date?, title: String, body: [String], agree: String,
         links: [AISongConsentLink]) {
        self.version = version
        self.accepted = accepted
        self.acceptedAt = acceptedAt
        self.title = title
        self.body = body
        self.agree = agree
        self.links = links
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = try c.decode(Int.self, forKey: .version)
        accepted = try c.decode(Bool.self, forKey: .accepted)
        acceptedAt = try? c.decodeIfPresent(Date.self, forKey: .acceptedAt)
        title = (try? c.decode(String.self, forKey: .title)) ?? ""
        // The disclosure itself: without one non-blank paragraph there is nothing to agree to,
        // so the consent does not decode and the feature reads as unavailable (4.2).
        let paragraphs = try c.decode([String].self, forKey: .body)
        guard paragraphs.contains(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) else {
            throw DecodingError.dataCorruptedError(forKey: .body, in: c, debugDescription: "consent body has no text")
        }
        body = paragraphs
        agree = (try? c.decode(String.self, forKey: .agree)) ?? ""
        // A link without a string `label` or `url` is dropped on its own (4.2).
        links = (try? c.decode(AISongLossyArray<AISongConsentLink>.self, forKey: .links))?.items ?? []
    }

    var displayTitle: String { title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? Self.defaultTitle : title }
    var displayAgree: String { agree.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? Self.defaultAgree : agree }
}

struct AISongAllowance: Decodable, Equatable {
    var limit: Int
    var used: Int
    var remaining: Int
    var resetsAt: Date

    enum CodingKeys: String, CodingKey { case limit, used, remaining, resetsAt = "resets_at" }
}

struct AISongActiveJob: Decodable, Equatable {
    var id: UUID
    var sourceID: UUID?
    /// nil when the server left it out or it isn't a timestamp (4.2).
    var createdAt: Date?

    enum CodingKeys: String, CodingKey { case id, sourceID = "source_id", createdAt = "created_at" }

    init(id: UUID, sourceID: UUID?, createdAt: Date?) {
        self.id = id
        self.sourceID = sourceID
        self.createdAt = createdAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        sourceID = try? c.decodeIfPresent(UUID.self, forKey: .sourceID)
        createdAt = try? c.decodeIfPresent(Date.self, forKey: .createdAt)
    }
}

struct AISongPreset: Decodable, Equatable, Identifiable, Hashable {
    var id: String
    var label: String
}

struct AISongStyleOptions: Decodable, Equatable {
    static let defaultTextMin = 3
    static let defaultTextMax = 120

    var textMin: Int
    var textMax: Int
    var presets: [AISongPreset]

    enum CodingKeys: String, CodingKey { case textMin = "text_min", textMax = "text_max", presets }
}

extension AISongStyleOptions {
    /// 4.2: `presets` must be an array (a preset without a string `id` or `label` is dropped);
    /// a missing `text_min` or `text_max` is 3 or 120.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        textMin = (try? c.decode(Int.self, forKey: .textMin)) ?? Self.defaultTextMin
        textMax = (try? c.decode(Int.self, forKey: .textMax)) ?? Self.defaultTextMax
        presets = try c.decode(AISongLossyArray<AISongPreset>.self, forKey: .presets).items
    }
}

/// The strings of section 2.1, from the server with a built-in fallback for each key.
struct AISongCopy: Equatable {
    enum Key: String, CaseIterable {
        case label, shareText = "share_text", fileSuffix = "file_suffix", buttonNote = "button_note"
        case sendNote = "send_note", createNote = "create_note", vocalsNote = "vocals_note"
        case waitingNote = "waiting_note", rightsNote = "rights_note", plusNote = "plus_note"

        var fallback: String {
            switch self {
            case .label: return "AI-generated · Made with Suno"
            case .shareText: return "AI-generated song made with HandStrudel and Suno."
            case .fileSuffix: return "Made with Suno"
            case .buttonNote: return "AI-generated with Suno"
            case .sendNote: return "Sends this take's sound to Suno."
            case .createNote:
                return "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions."
            case .vocalsNote: return "Off makes an instrumental. On, the AI version can include sung vocals."
            case .waitingNote: return "Suno is working on it. This usually takes a few minutes."
            case .rightsNote: return "For personal use. AI songs are generated by Suno and can differ from what you played."
            case .plusNote:
                return "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."
            }
        }
    }

    var values: [String: String] = [:]

    subscript(_ key: Key) -> String {
        if let value = values[key.rawValue], !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return value }
        return key.fallback
    }

    static let fallback = AISongCopy()
}

/// The last successful answer of `ai_song_status`, after the decoding rules of section 4.2.
struct AISongStatus: Equatable {
    var contract: Int
    var available: Bool
    var signedIn: Bool
    var library: Bool
    var requiresPlus: Bool = true
    /// Free AI songs this account can still make without HandStrudel+ (4.2, 15.12). Missing, null
    /// or not a non-negative integer reads as 0 (an older server, or a signed-out answer).
    var freeRemaining: Int = 0
    /// Whether the answer carried a usable `free_remaining`, so the app can tell "you've used
    /// your free AI song" from a server that has no free creations at all.
    var freeRemainingKnown = false
    /// The server's newest HandStrudel+ lookup found a membership. Display only: never gate on it.
    var plusActive = false
    var consent: AISongConsent?
    var allowance: AISongAllowance?
    var dailyCapacityFull = false
    var dailyResetsAt: Date?
    var activeJob: AISongActiveJob?
    var vocals = false
    var save = false
    var share = false
    var source: AISongSourceLimits?
    var style: AISongStyleOptions?
    var copy = AISongCopy()
    var pollSeconds: Double = 5

    /// Seconds between `get` calls while a job is watched, clamped to 3...30.
    var pollInterval: Double { min(30, max(3, pollSeconds)) }

    private struct Raw: Decodable {
        var contract: Int?
        var available: Bool?
        var signedIn: Bool?
        var library: Bool?
        var requiresPlus: Bool?
        var freeRemaining: Int?
        var plusActive: Bool?
        var consent: AISongConsent?
        var allowance: AISongAllowance?
        var dailyCapacity: String?
        var dailyResetsAt: Date?
        var activeJob: AISongActiveJob?
        var vocals: Bool?
        var save: Bool?
        var share: Bool?
        var source: AISongSourceLimits?
        var style: AISongStyleOptions?
        var copy: [String: String]?
        var pollSeconds: Double?

        enum CodingKeys: String, CodingKey {
            case contract, available, signedIn = "signed_in", library, requiresPlus = "requires_plus", consent
            case freeRemaining = "free_remaining", plusActive = "plus_active"
            case allowance, dailyCapacity = "daily_capacity", dailyResetsAt = "daily_resets_at"
            case activeJob = "active_job", vocals, save, share, source, style, copy, pollSeconds = "poll_seconds"
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            contract = try? c.decode(Int.self, forKey: .contract)
            available = try? c.decode(Bool.self, forKey: .available)
            signedIn = try? c.decode(Bool.self, forKey: .signedIn)
            library = try? c.decode(Bool.self, forKey: .library)
            requiresPlus = try? c.decode(Bool.self, forKey: .requiresPlus)
            // Lenient (4.2): a wrong type, a fraction or a negative number is "missing".
            if let free = try? c.decode(Int.self, forKey: .freeRemaining), free >= 0 { freeRemaining = free }
            plusActive = try? c.decode(Bool.self, forKey: .plusActive)
            consent = try? c.decode(AISongConsent.self, forKey: .consent)
            allowance = try? c.decode(AISongAllowance.self, forKey: .allowance)
            dailyCapacity = try? c.decode(String.self, forKey: .dailyCapacity)
            dailyResetsAt = try? c.decode(Date.self, forKey: .dailyResetsAt)
            activeJob = try? c.decode(AISongActiveJob.self, forKey: .activeJob)
            vocals = try? c.decode(Bool.self, forKey: .vocals)
            save = try? c.decode(Bool.self, forKey: .save)
            share = try? c.decode(Bool.self, forKey: .share)
            source = try? c.decode(AISongSourceLimits.self, forKey: .source)
            style = try? c.decode(AISongStyleOptions.self, forKey: .style)
            copy = (try? c.decode(AISongLossyStrings.self, forKey: .copy))?.values
            pollSeconds = try? c.decode(Double.self, forKey: .pollSeconds)
        }
    }

    /// nil is "no answer": the body isn't JSON, or a required key is missing.
    static func decode(_ data: Data) -> AISongStatus? {
        guard let raw = try? AISongDates.decoder().decode(Raw.self, from: data),
              let contract = raw.contract, let available = raw.available,
              let signedIn = raw.signedIn, let library = raw.library else { return nil }
        var status = AISongStatus(contract: contract, available: available, signedIn: signedIn, library: library)
        status.requiresPlus = raw.requiresPlus ?? true
        status.freeRemaining = raw.freeRemaining ?? 0
        status.freeRemainingKnown = raw.freeRemaining != nil
        status.plusActive = raw.plusActive ?? false
        status.consent = raw.consent
        status.allowance = raw.allowance
        status.dailyCapacityFull = raw.dailyCapacity == "full"
        status.dailyResetsAt = raw.dailyResetsAt
        status.activeJob = raw.activeJob
        status.vocals = raw.vocals ?? false
        status.save = raw.save ?? false
        status.share = raw.share ?? false
        status.source = raw.source
        status.style = raw.style
        status.copy = AISongCopy(values: raw.copy ?? [:])
        if let poll = raw.pollSeconds, poll.isFinite, poll > 0 { status.pollSeconds = poll }
        if status.available {
            let capacityKnown = raw.dailyCapacity == "open" || raw.dailyCapacity == "full"
            let usable = contract == AISongContract.version && raw.source != nil
                && (!signedIn || (raw.consent != nil && raw.allowance != nil && raw.style != nil && capacityKnown))
            if !usable { status.available = false }
        }
        return status
    }
}

// MARK: - Jobs

enum AISongJobStatus: String, Equatable {
    case awaitingUpload = "awaiting_upload", queued, generating, ready, failed

    var isActive: Bool { self == .queued || self == .generating }
}

/// How a version plays (4.5, additive in 1.0.3, 15.10). A version without `playback` is a 1.0.2
/// answer and plays from its file; anything this build can't use reads as `unavailable`.
enum AISongPlayback: Equatable {
    /// The file at `url` (the 1.0.2 path): play, save and share work on a downloaded copy.
    case audio
    /// Suno's own player in a web view. `nil` when the server gave no link (a reported version)
    /// or the link is not exactly `https://suno.com/embed/<uuid>`.
    case embed(URL?)
    /// A kind this build doesn't know, or a `playback` that isn't an object with a string `kind`.
    case unavailable

    var isAudio: Bool { self == .audio }

    var isEmbed: Bool {
        if case .embed = self { return true }
        return false
    }

    var embedURL: URL? {
        if case .embed(let url) = self { return url }
        return nil
    }

    private struct Raw: Decodable {
        var kind: String
        var embedURL: String?

        enum CodingKeys: String, CodingKey { case kind, embedURL = "embed_url" }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            kind = try c.decode(String.self, forKey: .kind)
            embedURL = try? c.decodeIfPresent(String.self, forKey: .embedURL)
        }
    }

    /// The value at `playback`: missing or null is a 1.0.2 answer (`audio`).
    static func decode<K: CodingKey>(_ c: KeyedDecodingContainer<K>, forKey key: K) -> AISongPlayback {
        guard c.contains(key), (try? c.decodeNil(forKey: key)) != true else { return .audio }
        guard let raw = try? c.decode(Raw.self, forKey: key) else { return .unavailable }
        switch raw.kind {
        case "audio": return .audio
        case "embed": return .embed(SunoLinks.embedURL(raw.embedURL))
        default: return .unavailable
        }
    }
}

/// The only Suno addresses the apps take from the server (4.5, 15.10). Each one is rebuilt from
/// its parts, so what the app opens is exactly the shape checked here.
enum SunoLinks {
    static let host = "suno.com"

    /// A Suno clip id (a UUID), lowercased.
    static func clipID(_ text: String?) -> String? {
        guard let text, text.count == 36, let uuid = UUID(uuidString: text) else { return nil }
        return uuid.uuidString.lowercased()
    }

    /// Exactly `https://suno.com/<kind>/<uuid>`, rebuilt with the id lowercased.
    private static func suno(_ text: String?, kind: String) -> URL? {
        guard let id = clipID(text, kind: kind) else { return nil }
        return URL(string: "https://\(host)/\(kind)/\(id)")
    }

    /// The clip id (lowercased) of exactly `https://suno.com/<kind>/<uuid>`: lowercase scheme and
    /// host, no port, credentials, trailing slash, query or fragment (the id's hex digits may be
    /// in either case), else nil. The same rule as Android's `AISongEmbed.clipId`.
    static func clipID(_ text: String?, kind: String) -> String? {
        let prefix = "https://\(host)/\(kind)/"
        guard let text, text.hasPrefix(prefix) else { return nil }
        return clipID(String(text.dropFirst(prefix.count)))
    }

    /// Suno's embed player for one clip: `https://suno.com/embed/<uuid>`.
    static func embedURL(_ text: String?) -> URL? { suno(text, kind: "embed") }

    /// The song's public page, for Share only: `https://suno.com/song/<uuid>`.
    static func songURL(_ text: String?) -> URL? { suno(text, kind: "song") }

    /// A cover image over https on Suno's own hosts (`suno.ai`, `suno.com` and their subdomains,
    /// as the server checks): default port, no credentials, query or fragment, and a path other
    /// than `/`. The same rule as Android's `AISongEmbed.isCoverUrl`.
    static func coverImageURL(_ text: String?) -> URL? {
        guard let text, let parts = URLComponents(string: text), parts.scheme == "https",
              let host = parts.host?.lowercased(), parts.port == nil, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, !parts.path.isEmpty, parts.path != "/"
        else { return nil }
        let allowed = ["suno.ai", "suno.com"].contains { host == $0 || host.hasSuffix(".\($0)") }
        return allowed ? parts.url : nil
    }
}

struct AISongVersion: Decodable, Equatable, Identifiable {
    var n: Int
    var contentType: String
    var ext: String
    var bytes: Int?
    var seconds: Double?
    var reported: Bool
    var url: URL?
    var urlExpiresAt: Date?
    /// 15.10: how this version plays; the fields below come with Suno versions.
    var playback: AISongPlayback = .audio
    var clipID: String?
    var title: String?
    var style: String?
    var songURL: URL?
    var coverImageURL: URL?

    var id: Int { n }

    /// Play, Save and Share as a file need the version's file; embed versions have none.
    var hasFile: Bool { playback.isAudio }

    /// The extension of saved, shared and cached files (2.1): `ext` with only ASCII letters and
    /// digits; when that is empty it follows `content_type`, else `bin`.
    static func fileExtension(ext: String?, contentType: String) -> String {
        let clean = (ext ?? "").filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        if !clean.isEmpty { return clean }
        let type = contentType.split(separator: ";").first.map { String($0) } ?? ""
        switch type.trimmingCharacters(in: .whitespaces).lowercased() {
        case "audio/mpeg": return "mp3"
        case "audio/wav": return "wav"
        case "audio/mp4": return "m4a"
        default: return "bin"
        }
    }

    enum CodingKeys: String, CodingKey {
        case n, contentType = "content_type", ext, bytes, seconds, reported, url, urlExpiresAt = "url_expires_at"
        case playback, clipID = "clip_id", title, style, songURL = "song_url", coverImageURL = "cover_image_url"
    }

    init(n: Int, contentType: String, ext: String, bytes: Int?, seconds: Double?, reported: Bool,
         url: URL?, urlExpiresAt: Date?, playback: AISongPlayback = .audio, clipID: String? = nil,
         title: String? = nil, style: String? = nil, songURL: URL? = nil, coverImageURL: URL? = nil) {
        self.n = n
        self.contentType = contentType
        self.ext = ext
        self.bytes = bytes
        self.seconds = seconds
        self.reported = reported
        self.url = url
        self.urlExpiresAt = urlExpiresAt
        self.playback = playback
        self.clipID = clipID
        self.title = title
        self.style = style
        self.songURL = songURL
        self.coverImageURL = coverImageURL
    }

    /// A display string: a non-blank string with its ends trimmed (at most `limit` characters),
    /// else nil.
    static func displayText(_ value: String?, limit: Int = 200) -> String? {
        guard let value else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(limit))
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        n = try c.decode(Int.self, forKey: .n)
        contentType = (try? c.decode(String.self, forKey: .contentType)) ?? "application/octet-stream"
        ext = Self.fileExtension(ext: try? c.decode(String.self, forKey: .ext), contentType: contentType)
        bytes = try? c.decodeIfPresent(Int.self, forKey: .bytes)
        seconds = try? c.decodeIfPresent(Double.self, forKey: .seconds)
        reported = (try? c.decode(Bool.self, forKey: .reported)) ?? false
        playback = AISongPlayback.decode(c, forKey: .playback)
        // Only audio versions carry a file link (4.5); one on any other kind is ignored.
        if playback.isAudio {
            url = (try? c.decodeIfPresent(String.self, forKey: .url)).flatMap { URL(string: $0) }
            urlExpiresAt = try? c.decodeIfPresent(Date.self, forKey: .urlExpiresAt)
        } else {
            url = nil
            urlExpiresAt = nil
        }
        clipID = SunoLinks.clipID(try? c.decodeIfPresent(String.self, forKey: .clipID))
        title = Self.displayText(try? c.decodeIfPresent(String.self, forKey: .title))
        style = Self.displayText(try? c.decodeIfPresent(String.self, forKey: .style), limit: 300)
        songURL = SunoLinks.songURL(try? c.decodeIfPresent(String.self, forKey: .songURL))
        coverImageURL = SunoLinks.coverImageURL(try? c.decodeIfPresent(String.self, forKey: .coverImageURL))
        if reported { hideReported() }
    }

    /// Marks the version reported and drops what a reported version must not show (2.11): no
    /// player, song page, clip id, cover, title or style; the card shows only "Version n" and the
    /// reported line.
    mutating func hideReported() {
        reported = true
        if playback.isEmbed { playback = .embed(nil) }
        songURL = nil
        clipID = nil
        coverImageURL = nil
        title = nil
        style = nil
    }
}

struct AISongJobStyle: Decodable, Equatable {
    /// The label of own text, and of a style the server left out (4.5).
    static let ownLabel = "Your own"
    static let unknown = AISongJobStyle(preset: nil, label: ownLabel, text: nil)

    var preset: String?
    var label: String
    var text: String?

    /// What a list row shows: the preset's label, or the player's own words.
    var display: String {
        if preset == nil, let text, !text.isEmpty { return text }
        return label
    }

    enum CodingKeys: String, CodingKey { case preset, label, text }
}

extension AISongJobStyle {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        preset = try? c.decodeIfPresent(String.self, forKey: .preset)
        label = (try? c.decode(String.self, forKey: .label)) ?? Self.ownLabel
        text = try? c.decodeIfPresent(String.self, forKey: .text)
    }
}

struct AISongJobSource: Decodable, Equatable {
    var kind: String
    var id: UUID?
    var seconds: Double?

    init(kind: String, id: UUID?, seconds: Double?) {
        self.kind = kind
        self.id = id
        self.seconds = seconds
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        kind = (try? c.decode(String.self, forKey: .kind)) ?? "draft"
        id = try? c.decodeIfPresent(UUID.self, forKey: .id)
        seconds = try? c.decodeIfPresent(Double.self, forKey: .seconds)
    }

    enum CodingKeys: String, CodingKey { case kind, id, seconds }
}

struct AISongJob: Decodable, Equatable, Identifiable {
    var id: UUID
    /// The status as the server spelled it; an unknown value reads as failed (section 4.1).
    var rawStatus: String
    var failure: String?
    var provider: String
    /// nil when the server left it out or it isn't a timestamp (4.2).
    var createdAt: Date?
    var finishedAt: Date?
    var style: AISongJobStyle
    var instrumental: Bool
    var source: AISongJobSource
    var versions: [AISongVersion]

    var status: AISongJobStatus { AISongJobStatus(rawValue: rawStatus) ?? .failed }
    var isFake: Bool { provider == "fake" }

    enum CodingKeys: String, CodingKey {
        case id, rawStatus = "status", failure, provider, createdAt = "created_at", finishedAt = "finished_at"
        case style, instrumental, source, versions
    }

    init(id: UUID, rawStatus: String, failure: String?, provider: String, createdAt: Date?, finishedAt: Date?,
         style: AISongJobStyle, instrumental: Bool, source: AISongJobSource, versions: [AISongVersion]) {
        self.id = id
        self.rawStatus = rawStatus
        self.failure = failure
        self.provider = provider
        self.createdAt = createdAt
        self.finishedAt = finishedAt
        self.style = style
        self.instrumental = instrumental
        self.source = source
        self.versions = versions
    }

    /// 4.2: only `id` is required. A missing status reads as failed, a missing style as
    /// "Your own", and each version decodes on its own (one without `n` is dropped).
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        rawStatus = (try? c.decode(String.self, forKey: .rawStatus)) ?? ""
        failure = try? c.decodeIfPresent(String.self, forKey: .failure)
        provider = (try? c.decode(String.self, forKey: .provider)) ?? "suno"
        createdAt = try? c.decodeIfPresent(Date.self, forKey: .createdAt)
        finishedAt = try? c.decodeIfPresent(Date.self, forKey: .finishedAt)
        style = (try? c.decode(AISongJobStyle.self, forKey: .style)) ?? .unknown
        instrumental = (try? c.decode(Bool.self, forKey: .instrumental)) ?? true
        source = (try? c.decode(AISongJobSource.self, forKey: .source)) ?? AISongJobSource(kind: "draft", id: nil, seconds: nil)
        versions = ((try? c.decode(AISongLossyArray<AISongVersion>.self, forKey: .versions))?.items ?? [])
            .sorted { $0.n < $1.n }
    }
}

struct AISongUpload: Decodable, Equatable {
    var method: String
    var url: URL
    var headers: [String: String]
    /// nil when the server left it out: the link is then not treated as expired.
    var expiresAt: Date?

    enum CodingKeys: String, CodingKey { case method, url, headers, expiresAt = "expires_at" }
}

extension AISongUpload {
    /// 4.2: `url` is required; `method` defaults to PUT and a header that isn't a string is left out.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        method = (try? c.decode(String.self, forKey: .method)) ?? "PUT"
        url = try c.decode(URL.self, forKey: .url)
        headers = (try? c.decode(AISongLossyStrings.self, forKey: .headers))?.values ?? [:]
        expiresAt = try? c.decodeIfPresent(Date.self, forKey: .expiresAt)
    }
}

struct AISongCreateResponse: Decodable, Equatable {
    var job: AISongJob
    var upload: AISongUpload?

    enum CodingKeys: String, CodingKey { case job, upload }
}

extension AISongCreateResponse {
    /// An `upload` that doesn't decode reads as none (4.2).
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        job = try c.decode(AISongJob.self, forKey: .job)
        upload = try? c.decodeIfPresent(AISongUpload.self, forKey: .upload)
    }
}

struct AISongJobResponse: Decodable, Equatable {
    var job: AISongJob
}

struct AISongPage: Decodable, Equatable {
    var jobs: [AISongJob]
    var next: String?

    enum CodingKeys: String, CodingKey { case jobs, next }
}

extension AISongPage {
    /// 4.2: `jobs` must be an array; a job that doesn't decode is dropped and the rest kept.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        jobs = try c.decode(AISongLossyArray<AISongJob>.self, forKey: .jobs).items
        next = try? c.decodeIfPresent(String.self, forKey: .next)
    }
}

struct AISongConsentResult: Decodable, Equatable {
    var version: Int
    var accepted: Bool
    var acceptedAt: Date?

    enum CodingKeys: String, CodingKey { case version, accepted, acceptedAt = "accepted_at" }
}

// MARK: - Requests

/// The arguments of `ai_song_status`.
struct AISongStatusRequest: Encodable, Equatable {
    var platform = "ios"
    var build: Int
    var contract = AISongContract.version
    var region: String?

    enum CodingKeys: String, CodingKey { case platform = "p_platform", build = "p_build", contract = "p_contract", region = "p_region" }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(platform, forKey: .platform)
        try c.encode(build, forKey: .build)
        try c.encode(contract, forKey: .contract)
        try c.encode(region, forKey: .region)
    }
}

enum AISongStyleChoice: Equatable {
    case preset(String)
    case text(String)
}

/// The body of the `create` action (section 4.6).
struct AISongCreateRequest: Encodable, Equatable {
    var requestID: UUID
    var platform = "ios"
    var build: Int
    var region: String?
    var style: AISongStyleChoice
    var instrumental: Bool
    var sourceID: UUID?
    var format: AISongSourceFormat
    var bytes: Int
    var seconds: Double

    private enum Keys: String, CodingKey {
        case v, action, requestID = "request_id", platform, build, region, style, instrumental, source
    }
    private enum StyleKeys: String, CodingKey { case preset, text }
    private enum SourceKeys: String, CodingKey { case kind, id, format, bytes, seconds }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(AISongContract.version, forKey: .v)
        try c.encode("create", forKey: .action)
        try c.encode(requestID.uuidString.lowercased(), forKey: .requestID)
        try c.encode(platform, forKey: .platform)
        try c.encode(build, forKey: .build)
        try c.encode(region, forKey: .region)
        var styleContainer = c.nestedContainer(keyedBy: StyleKeys.self, forKey: .style)
        switch style {
        case .preset(let id): try styleContainer.encode(id, forKey: .preset)
        case .text(let text): try styleContainer.encode(text, forKey: .text)
        }
        try c.encode(instrumental, forKey: .instrumental)
        var source = c.nestedContainer(keyedBy: SourceKeys.self, forKey: .source)
        try source.encode("draft", forKey: .kind)
        try source.encode(sourceID?.uuidString.lowercased(), forKey: .id)
        try source.encode(format.rawValue, forKey: .format)
        try source.encode(bytes, forKey: .bytes)
        try source.encode(seconds, forKey: .seconds)
    }
}

/// The bodies of `submit`, `get`, `delete`, `list` and `report`.
enum AISongAction: Encodable, Equatable {
    case submit(UUID), get(UUID), delete(UUID)
    case list(limit: Int, before: String?)
    case report(UUID, version: Int, reason: String, note: String?)

    var name: String {
        switch self {
        case .submit: return "submit"
        case .get: return "get"
        case .delete: return "delete"
        case .list: return "list"
        case .report: return "report"
        }
    }

    private enum Keys: String, CodingKey { case v, action, id, limit, before, version, reason, note }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(AISongContract.version, forKey: .v)
        try c.encode(name, forKey: .action)
        switch self {
        case .submit(let id), .get(let id), .delete(let id):
            try c.encode(id.uuidString.lowercased(), forKey: .id)
        case .list(let limit, let before):
            try c.encode(limit, forKey: .limit)
            try c.encode(before, forKey: .before)
        case .report(let id, let version, let reason, let note):
            try c.encode(id.uuidString.lowercased(), forKey: .id)
            try c.encode(version, forKey: .version)
            try c.encode(reason, forKey: .reason)
            try c.encode(note, forKey: .note)
        }
    }
}

// MARK: - Errors

enum AISongCode {
    static let signedOut = "SIGNED_OUT", profileRequired = "PROFILE_REQUIRED", consentRequired = "CONSENT_REQUIRED"
    static let plusRequired = "PLUS_REQUIRED", plusCheckFailed = "PLUS_CHECK_FAILED"
    static let unavailable = "AI_SONG_UNAVAILABLE", updateRequired = "UPDATE_REQUIRED"
    static let anotherInProgress = "ANOTHER_IN_PROGRESS", stillInProgress = "STILL_IN_PROGRESS"
    static let allowanceUsed = "ALLOWANCE_USED", dailyCap = "DAILY_CAP", rateLimited = "RATE_LIMITED"
    static let styleInvalid = "STYLE_INVALID", styleBlocked = "STYLE_BLOCKED", vocalsUnavailable = "VOCALS_UNAVAILABLE"
    static let sourceTooShort = "SOURCE_TOO_SHORT", sourceTooLong = "SOURCE_TOO_LONG"
    static let sourceTooLarge = "SOURCE_TOO_LARGE", sourceFormat = "SOURCE_FORMAT"
    static let uploadMissing = "UPLOAD_MISSING", notFound = "NOT_FOUND", tryAgain = "TRY_AGAIN"
    static let internalError = "INTERNAL", badRequest = "BAD_REQUEST"
    /// From the consent RPC (section 4.3).
    static let consentVersion = "CONSENT_VERSION"

    /// Every code of section 4.9.
    static let all = [signedOut, profileRequired, consentRequired, plusRequired, plusCheckFailed, unavailable,
                      updateRequired, anotherInProgress, stillInProgress, allowanceUsed, dailyCap, rateLimited,
                      styleInvalid, styleBlocked, vocalsUnavailable, sourceTooShort, sourceTooLong, sourceTooLarge,
                      sourceFormat, uploadMissing, notFound, tryAgain, internalError, badRequest]
}

enum AISongError: Error, Equatable {
    /// A refusal with a machine code (section 4.9).
    case server(code: String, message: String, httpStatus: Int)
    /// A non-2xx answer that carried no code.
    case http(Int)
    /// No answer: offline, timed out, refused connection.
    case transport
    /// An answer that didn't decode.
    case decoding
    /// The session belongs to another account, or there is none.
    case signedOut

    var code: String? {
        if case .server(let code, _, _) = self { return code }
        if case .signedOut = self { return AISongCode.signedOut }
        return nil
    }

    /// Worth repeating with the same request id (section 4.11 step 2).
    var isRetryableTransport: Bool {
        switch self {
        case .transport: return true
        case .http(let status): return status >= 500
        default: return false
        }
    }
}

// MARK: - The push link

enum AISongLink {
    static let url = URL(string: "handstrudel://ai-songs")!

    /// Exactly `handstrudel://ai-songs`: no path, query or fragment.
    static func matches(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "handstrudel" && parts.host?.lowercased() == "ai-songs"
            && (parts.path.isEmpty || parts.path == "/") && parts.query == nil && parts.fragment == nil
            && parts.user == nil && parts.password == nil && parts.port == nil
    }
}

// MARK: - Style text (section 2.8, the same rule as the server's style.ts)

enum AISongStyleRule {
    static let allowedPunctuation: Set<Unicode.Scalar> = Set(" ,.'’-&/+#()!".unicodeScalars)

    /// Every run of whitespace becomes one space; the ends are trimmed.
    static func normalize(_ text: String) -> String {
        var scalars = String.UnicodeScalarView()
        var pendingSpace = false
        for scalar in text.unicodeScalars {
            if scalar.properties.isWhitespace {
                pendingSpace = true
                continue
            }
            if pendingSpace && !scalars.isEmpty { scalars.append(" ") }
            pendingSpace = false
            scalars.append(scalar)
        }
        return String(scalars)
    }

    static func codePoints(_ text: String) -> Int { text.unicodeScalars.count }

    private static func isAllowed(_ scalar: Unicode.Scalar) -> Bool {
        if allowedPunctuation.contains(scalar) { return true }
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
             .nonspacingMark, .spacingMark, .enclosingMark, .decimalNumber:
            return true
        default:
            return false
        }
    }

    /// The normalized text when it can be sent, else nil.
    static func validated(_ text: String, min: Int = 3, max: Int = 120) -> String? {
        let normalized = normalize(text)
        let count = codePoints(normalized)
        guard count >= min, count <= max, normalized.unicodeScalars.allSatisfy(isAllowed) else { return nil }
        return normalized
    }

    /// Keeps typing within `max` code points.
    static func limited(_ text: String, max: Int) -> String {
        guard text.unicodeScalars.count > max else { return text }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: text.unicodeScalars.prefix(max))
        return String(view)
    }
}

// MARK: - Copy players see (section 2)

enum AISongText {
    static let alertTitle = "AI song"
    static let generic = "Something went wrong. Try again."
    static let couldNotPrepare = "This take's audio couldn't be prepared. Try another take."
    static let uploadFailed = "The upload didn't finish. Check your connection and try again."
    static let interrupted = "Preparing was interrupted. Try again."
    static let noAnswer = "Couldn't check AI songs right now. Check your connection and try again."
    static let linkNoAnswer = "Couldn't load your AI songs. Check your connection and try again."
    static let alreadyMaking = "You already have an AI song in the making. You can start another when it's done."
    static let plusNotLinked = "Your HandStrudel+ membership isn't linked to this account yet. Open HandStrudel+ and tap Restore purchases, then try again."
    static let consentSaveFailed = "Couldn't save your choice. Try again."
    static let downloadFailed = "Couldn't load this version. Try again."
    /// An embed version (15.10): Suno's player plays it, so there is no file to save or reuse.
    static let playsFromSuno = "Plays from Suno"
    /// A version whose playback this build can't use (an unknown kind, or an embed without a link).
    static let cannotPlay = "This version can't be played here. Updating HandStrudel may help."
    static let embedLoading = "Loading the Suno player…"
    static let embedOffline = "You're offline. Connect to the internet to play this version."
    static let embedFailed = "Couldn't load the Suno player."
    static let embedRetry = "Try again"
    /// Suno answered the player with a final error (the clip is private, deleted or unpublished).
    static let embedGone = "This version isn't available on Suno anymore."

    static func embedLabel(title: String) -> String { "Suno player for \(title)" }
    static let styleHint = "Describe the sound and mood. No artist or song names."
    static let styleInvalidHint = "Use 3 to 120 letters, numbers and simple punctuation."
    static let stylePlaceholder = "Describe the sound, like dreamy synth pop with soft drums"
    static let longWait = "This is taking longer than usual. You can close this; it keeps going."
    static let closeWithPush = "You can close this. We'll send a notification when it's done."
    static let closeWithoutPush = "You can close this. Your AI song will be waiting under AI songs on the Music tab."
    static let cantCheck = "Can't check on it right now. It's still being made; we'll keep trying."
    static let reportedVersion = "You reported this version. It's hidden while we take a look."
    static let libraryEmpty = "No AI songs yet."
    static let libraryEmptyHint = "Open a take in Private drafts and tap Make an AI song."
    static let libraryFailed = "Couldn't load your AI songs. Pull to try again."
    static let reportThanks = "Thanks. We'll take a look."
    static let saved = "Saved."

    static let fakeLabel = "AI-generated · Test song (not made by Suno)"
    static let fakeShareText = "Test song from HandStrudel."
    static let fakeFileSuffix = "test"

    // Eligibility (section 2.4)
    static let noSound = "This take has no sound, so there's nothing to turn into an AI song."
    static let unknownMicrophone = "This take was recorded before HandStrudel kept track of the microphone, so it can't be turned into an AI song. Record a new take."
    static let learnMode = "Takes recorded in Learn mode follow an existing tune, so they can't be turned into AI songs."
    static let playAlong = "Play-along takes include another creator's sound, so they can't be turned into AI songs."
    static let microphoneOn = "This take was recorded with the microphone on. To keep voices private, only takes recorded with “Include microphone” off can be turned into AI songs."
    static let jam = "Takes recorded in a jam include your friends' playing, so they can't be turned into AI songs."

    static func tooShort(min: Double) -> String {
        "AI songs need at least \(wholeSeconds(min)) seconds of music. Record a longer take or widen the trim."
    }

    static func tooLong(max: Double) -> String {
        "AI songs can use up to \(wholeSeconds(max)) seconds. Trim this take first."
    }

    static func wholeSeconds(_ value: Double) -> Int { Int(value.rounded()) }

    static func shortTime(_ date: Date) -> String { date.formatted(date: .omitted, time: .shortened) }

    static func mediumDate(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        return formatter.string(from: date)
    }

    static func dailyFull(resetsAt: Date?, time: (Date) -> String = AISongText.shortTime) -> String {
        guard let resetsAt else { return "Today's AI songs are all taken. Try again tomorrow." }
        return "Today's AI songs are all taken. New ones open at \(time(resetsAt))."
    }

    /// The allowance line of 2.8.
    static func allowanceLine(_ allowance: AISongAllowance, date: (Date) -> String = AISongText.mediumDate) -> String {
        if allowance.remaining > 0 {
            return "\(allowance.remaining) of \(allowance.limit) AI songs left this month"
        }
        if allowance.used >= allowance.limit {
            return "You've made your \(allowance.limit) AI songs for this month. You can make more from \(date(allowance.resetsAt))."
        }
        return "You've used this month's tries. You can try again from \(date(allowance.resetsAt))."
    }

    // MARK: One free AI song, then HandStrudel+ (2.3, 2.7, 2.8, 15.12)

    /// Next to the entry button's title while a free AI song is left.
    static func freeBadge(remaining: Int) -> String {
        remaining == 1 ? "1 free AI song" : "\(remaining) free AI songs"
    }

    /// The create page's line (in place of the allowance line) while a free AI song is left.
    static func freeNote(remaining: Int) -> String {
        if remaining == 1 {
            return "Your first AI song is free. After that, AI songs come with HandStrudel+."
        }
        return "Your next \(remaining) AI songs are free. After that, AI songs come with HandStrudel+."
    }

    static let plusPageTitle = "AI songs come with HandStrudel+"
    static let freeUsed = "You've used your free AI song."
    static let plusBadge = "PLUS"
    static let plusBadgeLabel = "Needs HandStrudel+"

    /// The HandStrudel+ page's text: the server's `plus_note` when it sent one (with `{limit}`
    /// replaced), else "HandStrudel+ includes {limit} AI songs a month."
    static func plusPageNote(_ copy: AISongCopy, limit: Int?) -> String {
        if let sent = copy.values[AISongCopy.Key.plusNote.rawValue],
           !sent.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return plusNote(copy, limit: limit)
        }
        guard let limit else { return "HandStrudel+ includes AI songs every month." }
        return "HandStrudel+ includes \(limit) AI songs a month."
    }

    /// The HandStrudel+ page's text under its title: "You've used your free AI song." first when
    /// the server said the free one is gone.
    static func plusPageBody(_ copy: AISongCopy, limit: Int?, usedFree: Bool) -> String {
        let note = plusPageNote(copy, limit: limit)
        return usedFree ? "\(freeUsed) \(note)" : note
    }

    static func plusNote(_ copy: AISongCopy, limit: Int?) -> String {
        let text = copy[.plusNote]
        if let limit { return text.replacingOccurrences(of: "{limit}", with: String(limit)) }
        return withoutLimitSentence(text)
    }

    /// `plus_note` with no known limit (2.1): each sentence holding `{limit}` is left out, from
    /// just after the previous ". " (or the start) to just after the next ". " (or the end).
    static func withoutLimitSentence(_ text: String) -> String {
        var result = text
        while let marker = result.range(of: "{limit}") {
            let start = result[..<marker.lowerBound].range(of: ". ", options: .backwards)?.upperBound ?? result.startIndex
            let end = result[marker.upperBound...].range(of: ". ")?.upperBound ?? result.endIndex
            result = (String(result[..<start]) + String(result[end...])).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return result
    }

    /// The copy of 2.15 for a refusal. nil where the code is handled without text
    /// (sign-in, consent, a new upload).
    static func error(code: String?, message: String? = nil, status: AISongStatus?,
                      time: (Date) -> String = AISongText.shortTime, date: (Date) -> String = AISongText.mediumDate) -> String? {
        switch code ?? "" {
        case AISongCode.signedOut, AISongCode.profileRequired, AISongCode.consentRequired, AISongCode.uploadMissing:
            return nil
        case AISongCode.plusRequired: return plusNotLinked
        case AISongCode.plusCheckFailed: return "Couldn't check your HandStrudel+ membership. Try again in a moment."
        case AISongCode.unavailable: return "AI songs aren't available right now."
        case AISongCode.updateRequired: return "Update HandStrudel to make AI songs."
        case AISongCode.anotherInProgress: return alreadyMaking
        case AISongCode.stillInProgress: return "This AI song is still being made. You can delete it when it's done."
        case AISongCode.allowanceUsed:
            if let allowance = status?.allowance { return allowanceLine(allowance, date: date) }
            return "You've made your AI songs for this month."
        case AISongCode.dailyCap: return dailyFull(resetsAt: status?.dailyResetsAt, time: time)
        case AISongCode.rateLimited: return "Too many tries. Try again in about an hour."
        case AISongCode.styleInvalid: return "Use 3 to 120 letters, numbers and simple punctuation to describe the style."
        case AISongCode.styleBlocked:
            return "That description can't be used. Describe the sound and mood, without names, links or offensive words."
        case AISongCode.vocalsUnavailable: return "Vocals aren't available right now. Make an instrumental instead."
        case AISongCode.sourceTooShort: return tooShort(min: status?.source?.minSeconds ?? 6)
        case AISongCode.sourceTooLong: return tooLong(max: status?.source?.maxSeconds ?? 60)
        case AISongCode.sourceTooLarge, AISongCode.sourceFormat: return couldNotPrepare
        case AISongCode.notFound: return "This AI song is no longer available."
        case AISongCode.tryAgain, AISongCode.internalError, AISongCode.badRequest, "": return generic
        default:
            if let message, !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return message }
            return generic
        }
    }

    /// Codes after which `status` is refreshed (2.15).
    static func refreshesStatus(_ code: String?) -> Bool {
        switch code ?? "" {
        case AISongCode.unavailable, AISongCode.updateRequired, AISongCode.anotherInProgress,
             AISongCode.allowanceUsed, AISongCode.dailyCap, AISongCode.vocalsUnavailable,
             AISongCode.sourceTooLarge, AISongCode.sourceFormat, AISongCode.consentRequired:
            return true
        default:
            return false
        }
    }

    /// A failed job's text (2.15). Only failures that never reached the provider say nothing was used.
    static func failure(_ failure: String?, provider: String) -> String {
        switch failure ?? "" {
        case "rejected":
            let who = provider == "fake" ? "The test provider" : "Suno"
            return "\(who) couldn't use this take or style. Try a different style or another take."
        case "provider_error": return "Something went wrong while this AI song was being made."
        case "timeout": return "This AI song took too long and was stopped."
        case "source_invalid": return "This take's audio couldn't be read. It didn't use one of your AI songs. Try another take."
        case "daily_cap":
            return "Today's AI songs were all taken before this one could start. It didn't use one of your AI songs."
        case "unavailable": return "AI songs were paused before this one could start. It didn't use one of your AI songs."
        case "canceled", "upload_expired": return "This AI song was stopped before it started. It didn't use one of your AI songs."
        default: return "This AI song didn't finish."
        }
    }

    static func vocalsLine(instrumental: Bool) -> String { instrumental ? "Instrumental" : "With vocals" }

    static func minutesSeconds(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0 else { return "0:00" }
        let total = Int(seconds.rounded())
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    static func rowSubtitle(_ job: AISongJob, copy: AISongCopy) -> String {
        switch job.status {
        case .queued, .generating, .awaitingUpload: return "In the making…"
        case .failed: return "Didn't work"
        case .ready:
            let count = job.versions.count
            return "\(AISongLabels(provider: job.provider, copy: copy).label) · \(count) \(count == 1 ? "version" : "versions")"
        }
    }
}

/// The label, share text and file suffix for a job's provider (section 2.1).
struct AISongLabels: Equatable {
    let label: String
    let shareText: String
    let fileSuffix: String

    init(provider: String, copy: AISongCopy) {
        if provider == "fake" {
            label = AISongText.fakeLabel
            shareText = AISongText.fakeShareText
            fileSuffix = AISongText.fakeFileSuffix
        } else {
            label = copy[.label]
            shareText = copy[.shareText]
            fileSuffix = copy[.fileSuffix]
        }
    }

    /// `HandStrudel AI song - <style label> - v<n> (<file suffix>).<ext>`, with anything outside
    /// letters, digits, space, `-`, `(` and `)` replaced by `-`.
    func fileName(styleLabel: String, version: Int, ext: String) -> String {
        let base = "HandStrudel AI song - \(styleLabel) - v\(version) (\(fileSuffix))"
        let safe = String(String.UnicodeScalarView(base.unicodeScalars.map { scalar -> Unicode.Scalar in
            let ok = scalar == " " || scalar == "-" || scalar == "(" || scalar == ")"
                || CharacterSet.alphanumerics.contains(scalar)
            return ok ? scalar : "-"
        }))
        let cleanExt = ext.filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        return "\(safe).\(cleanExt.isEmpty ? "bin" : cleanExt)"
    }
}

// MARK: - Visibility (section 2.2)

enum AISongVisibility {
    /// Create entry points: only after an answer that said available.
    static func showsCreate(_ status: AISongStatus?) -> Bool { status?.available == true }

    /// Library entry points: the answer's `library`, or while there's no answer yet, what this
    /// device remembers for the account.
    static func showsLibrary(_ status: AISongStatus?, remembered: Bool) -> Bool {
        if let status { return status.library }
        return remembered
    }

    static func rememberKey(_ account: UUID) -> String { "aiSongs.library.\(account.uuidString.lowercased())" }
}

/// Where the app gets the arguments of `ai_song_status`.
enum AISongClientInfo {
    static var build: Int {
        Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") ?? 0
    }

    static var region: String? {
        normalizedRegion(Locale.current.region?.identifier)
    }

    static func normalizedRegion(_ value: String?) -> String? {
        guard let value else { return nil }
        let upper = value.uppercased()
        guard upper.count == 2, upper.unicodeScalars.allSatisfy({ $0.value >= 65 && $0.value <= 90 }) else { return nil }
        return upper
    }

    static func statusRequest() -> AISongStatusRequest {
        AISongStatusRequest(build: build, region: region)
    }
}
