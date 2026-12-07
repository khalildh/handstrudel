import AVFoundation
import Foundation
import Supabase

/// Everything the app asks the backend about AI songs (docs/ai-songs.md section 4). The app never
/// talks to Suno: these are HandStrudel's own RPCs, its `ai-songs` function and its storage.
@MainActor
protocol AISongService: AnyObject {
    /// False in a build without a backend: nothing is asked and nothing is shown.
    var isConfigured: Bool { get }
    /// `ai_song_status`. nil is "no answer" (section 4.2).
    func status(_ request: AISongStatusRequest, accountID: UUID?) async -> AISongStatus?
    func acceptTerms(version: Int, accountID: UUID) async throws -> AISongConsentResult
    func withdrawConsent(accountID: UUID) async throws
    func create(_ request: AISongCreateRequest, accountID: UUID) async throws -> AISongCreateResponse
    /// PUTs the file with exactly the signed headers. Returns the storage's HTTP status.
    func upload(file: URL, to upload: AISongUpload) async throws -> Int
    func submit(_ jobID: UUID, accountID: UUID) async throws -> AISongJob
    func get(_ jobID: UUID, accountID: UUID) async throws -> AISongJob
    func list(before: String?, limit: Int, accountID: UUID) async throws -> AISongPage
    func delete(_ jobID: UUID, accountID: UUID) async throws
    func report(_ jobID: UUID, version: Int, reason: String, note: String?, accountID: UUID) async throws
    /// Downloads a version's file (a fresh link from `get`) to `destination`.
    func download(_ url: URL, to destination: URL) async throws
}

// MARK: - Live

/// Calls Supabase over plain HTTPS so every status code and error body is seen as sent.
@MainActor
final class AISongLiveService: AISongService {
    private let session: URLSession

    init(session: URLSession = .shared) {
        self.session = session
    }

    var isConfigured: Bool { SocialConfig.isConfigured }

    private struct PostgrestError: Decodable { let code: String?; let message: String? }
    private struct FunctionError: Decodable { let error: String?; let code: String? }

    /// The caller's access token; refuses when the session belongs to another account.
    private func accessToken(for accountID: UUID) async throws -> String {
        guard let current = try? await supabase.auth.session, current.user.id == accountID else {
            throw AISongError.signedOut
        }
        return current.accessToken
    }

    private func request(path: String, token: String?, body: Data, timeout: TimeInterval = 30) -> URLRequest {
        var request = URLRequest(url: SocialConfig.supabaseURL.appending(path: path))
        request.httpMethod = "POST"
        request.timeoutInterval = timeout
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(SocialConfig.supabaseAnonKey, forHTTPHeaderField: "apikey")
        request.setValue("Bearer " + (token ?? SocialConfig.supabaseAnonKey), forHTTPHeaderField: "Authorization")
        request.httpBody = body
        return request
    }

    private func send(_ request: URLRequest) async throws -> (Data, Int) {
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw AISongError.transport }
            return (data, http.statusCode)
        } catch let error as AISongError {
            throw error
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw AISongError.transport
        }
    }

    private func rpc(_ name: String, body: Data, accountID: UUID?) async throws -> Data {
        var token: String?
        if let accountID { token = try await accessToken(for: accountID) }
        let (data, status) = try await send(request(path: "rest/v1/rpc/\(name)", token: token, body: body))
        guard (200..<300).contains(status) else {
            if let error = try? JSONDecoder().decode(PostgrestError.self, from: data), let message = error.message {
                throw AISongError.server(code: message, message: message, httpStatus: status)
            }
            throw AISongError.http(status)
        }
        return data
    }

    private func function<Body: Encodable>(_ body: Body, accountID: UUID) async throws -> Data {
        let token = try await accessToken(for: accountID)
        let encoded = try JSONEncoder().encode(body)
        let (data, status) = try await send(request(path: "functions/v1/ai-songs", token: token, body: encoded))
        guard (200..<300).contains(status) else {
            if let error = try? JSONDecoder().decode(FunctionError.self, from: data), let code = error.code, !code.isEmpty {
                throw AISongError.server(code: code, message: error.error ?? "", httpStatus: status)
            }
            throw AISongError.http(status)
        }
        return data
    }

    private func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        do { return try AISongDates.decoder().decode(type, from: data) } catch { throw AISongError.decoding }
    }

    func status(_ request: AISongStatusRequest, accountID: UUID?) async -> AISongStatus? {
        guard isConfigured, let body = try? JSONEncoder().encode(request),
              let data = try? await rpc("ai_song_status", body: body, accountID: accountID) else { return nil }
        return AISongStatus.decode(data)
    }

    func acceptTerms(version: Int, accountID: UUID) async throws -> AISongConsentResult {
        struct Params: Encodable { let p_version: Int; let p_platform: String }
        let data = try await rpc("ai_song_accept_terms",
                                 body: try JSONEncoder().encode(Params(p_version: version, p_platform: "ios")),
                                 accountID: accountID)
        return try decode(AISongConsentResult.self, data)
    }

    func withdrawConsent(accountID: UUID) async throws {
        _ = try await rpc("ai_song_withdraw_consent", body: Data("{}".utf8), accountID: accountID)
    }

    func create(_ request: AISongCreateRequest, accountID: UUID) async throws -> AISongCreateResponse {
        try decode(AISongCreateResponse.self, try await function(request, accountID: accountID))
    }

    func upload(file: URL, to upload: AISongUpload) async throws -> Int {
        var request = URLRequest(url: upload.url)
        request.httpMethod = upload.method.isEmpty ? "PUT" : upload.method
        // The headers are part of the signature: send exactly these.
        for (name, value) in upload.headers { request.setValue(value, forHTTPHeaderField: name) }
        request.timeoutInterval = 120
        do {
            let (_, response) = try await session.upload(for: request, fromFile: file)
            return (response as? HTTPURLResponse)?.statusCode ?? 0
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw AISongError.transport
        }
    }

    func submit(_ jobID: UUID, accountID: UUID) async throws -> AISongJob {
        try decode(AISongJobResponse.self, try await function(AISongAction.submit(jobID), accountID: accountID)).job
    }

    func get(_ jobID: UUID, accountID: UUID) async throws -> AISongJob {
        try decode(AISongJobResponse.self, try await function(AISongAction.get(jobID), accountID: accountID)).job
    }

    func list(before: String?, limit: Int, accountID: UUID) async throws -> AISongPage {
        try decode(AISongPage.self, try await function(AISongAction.list(limit: limit, before: before), accountID: accountID))
    }

    func delete(_ jobID: UUID, accountID: UUID) async throws {
        _ = try await function(AISongAction.delete(jobID), accountID: accountID)
    }

    func report(_ jobID: UUID, version: Int, reason: String, note: String?, accountID: UUID) async throws {
        _ = try await function(AISongAction.report(jobID, version: version, reason: reason, note: note),
                               accountID: accountID)
    }

    func download(_ url: URL, to destination: URL) async throws {
        do {
            let (temporary, response) = try await session.download(from: url)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
                try? FileManager.default.removeItem(at: temporary)
                throw AISongError.http((response as? HTTPURLResponse)?.statusCode ?? 0)
            }
            try? FileManager.default.removeItem(at: destination)
            try FileManager.default.moveItem(at: temporary, to: destination)
        } catch let error as AISongError {
            throw error
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw AISongError.transport
        }
    }
}

#if DEBUG
// MARK: - In-process fake (DEBUG only)

/// `--uitest-ai-songs=<scenario>`: the screens run against this fake instead of a backend.
/// No argument, or `off`, keeps the real service (which cannot reach a backend in CI).
enum AISongUITestScenario: String {
    /// `embed`: the library holds one ready Suno song played in Suno's embed player (15.11); the
    /// player loads a local stand-in page, never suno.com.
    /// `free`, `free-used`, `free-stale` (15.12): HandStrudel+ is required, consent is given, and
    /// the account has its free AI song left, has used it, or is told it has one by a status that
    /// `create` then contradicts with `PLUS_REQUIRED`.
    case off, library, create, embed
    case free, freeUsed = "free-used", freeStale = "free-stale"

    static var current: AISongUITestScenario? {
        let prefix = "--uitest-ai-songs="
        guard let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix(prefix) }) else { return nil }
        return AISongUITestScenario(rawValue: String(argument.dropFirst(prefix.count)))
    }

    /// Scenarios that open a sample take the app makes itself (the simulator can't record one).
    var opensSampleTake: Bool {
        switch self {
        case .off, .create, .free, .freeUsed, .freeStale: return true
        case .library, .embed: return false
        }
    }

    static let fakeAccount = UUID(uuidString: "00000000-0000-4000-8000-00000000a150")!

    /// An 8-second AAC take with a soft tone, written with AVAudioFile.
    static func makeSampleTake(seconds: Double = 8) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "ai-song-sample-\(UUID().uuidString).m4a")
        try AISongFakeService.writeTone(to: url, seconds: seconds, aac: true)
        return url
    }
}

/// An in-process stand-in for the backend. It records every call so tests can see that nothing
/// but status is asked before the player agrees.
@MainActor
final class AISongFakeService: AISongService {
    private(set) var calls: [String] = []
    var onCall: (() -> Void)?
    var isConfigured: Bool { true }
    var consentAccepted: Bool
    var library: Bool
    var activeJob: AISongJob?
    var jobs: [AISongJob]
    var statusOverride: AISongStatus?
    var failStatus = false
    /// What the upload answers (section 4.7).
    var uploadStatuses: [Int] = []
    /// `requires_plus` (15.12).
    var requiresPlus = false
    /// `free_remaining`; nil leaves the key out, like a server before 20261207000200.
    var freeRemaining: Int?
    /// `create` answers `PLUS_REQUIRED` once and the free AI song reads as used from then on
    /// (the status the app held was stale).
    var refuseCreateAsPlusRequired = false
    private var toneURL: URL?

    init(consentAccepted: Bool = true, library: Bool = false, jobs: [AISongJob] = []) {
        self.consentAccepted = consentAccepted
        self.library = library
        self.jobs = jobs
    }

    static func make(_ scenario: AISongUITestScenario) -> AISongFakeService {
        switch scenario {
        case .library:
            return AISongFakeService(consentAccepted: true, library: true, jobs: [readyJob()])
        case .embed:
            return AISongFakeService(consentAccepted: true, library: true, jobs: [readyEmbedJob()])
        case .create, .off:
            return AISongFakeService(consentAccepted: false, library: false, jobs: [])
        case .free, .freeUsed, .freeStale:
            let fake = AISongFakeService(consentAccepted: true, library: false, jobs: [])
            fake.requiresPlus = true
            fake.freeRemaining = scenario == .freeUsed ? 0 : 1
            fake.refuseCreateAsPlusRequired = scenario == .freeStale
            return fake
        }
    }

    private func record(_ name: String) {
        calls.append(name)
        onCall?()
    }

    static let presets: [[String: String]] = [
        ["id": "lofi", "label": "Lo-fi"], ["id": "pop", "label": "Pop"], ["id": "rock", "label": "Rock"],
        ["id": "house", "label": "House"], ["id": "synthwave", "label": "Synthwave"],
        ["id": "acoustic", "label": "Acoustic"], ["id": "cinematic", "label": "Cinematic"],
        ["id": "ambient", "label": "Ambient"],
    ]

    /// The status the fake answers right now, built as JSON so it goes through the real decoder.
    func currentStatus() -> AISongStatus? {
        if let statusOverride { return statusOverride }
        let used = jobs.filter { $0.status != .failed }.count
        var acceptedAt: Any = NSNull()
        if consentAccepted { acceptedAt = "2026-12-10T18:03:11.000Z" }
        var object: [String: Any] = [
            "contract": 1, "available": true, "signed_in": true, "library": library || !jobs.isEmpty,
            "requires_plus": requiresPlus,
            "plus_active": false,
            "consent": [
                "version": 1, "accepted": consentAccepted, "accepted_at": acceptedAt,
                "title": "Before you make an AI song",
                "body": ["AI songs are made by Suno, a separate company that makes music with AI.",
                         "This is a test build: nothing is sent anywhere."],
                "agree": "I'm 18 or older. Send my takes to Suno",
                "links": [["label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"]],
            ] as [String: Any],
            "allowance": ["limit": 3, "used": used, "remaining": max(0, 3 - used),
                          "resets_at": "2027-01-01T00:00:00.000Z"] as [String: Any],
            "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z",
            "vocals": false, "save": true, "share": true,
            "source": ["format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60,
                       "max_bytes": 12_582_912] as [String: Any],
            "style": ["text_min": 3, "text_max": 120, "presets": Self.presets] as [String: Any],
            "copy": [String: String](),
            "poll_seconds": 5,
        ]
        if let activeJob, activeJob.status.isActive {
            var sourceID: Any = NSNull()
            if let id = activeJob.source.id { sourceID = id.uuidString.lowercased() }
            object["active_job"] = ["id": activeJob.id.uuidString.lowercased(), "source_id": sourceID,
                                    "created_at": AISongDates.string(activeJob.createdAt ?? Date())] as [String: Any]
        } else {
            object["active_job"] = NSNull()
        }
        if let freeRemaining { object["free_remaining"] = freeRemaining }
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return nil }
        return AISongStatus.decode(data)
    }

    func status(_ request: AISongStatusRequest, accountID: UUID?) async -> AISongStatus? {
        record("status")
        return failStatus ? nil : currentStatus()
    }

    func acceptTerms(version: Int, accountID: UUID) async throws -> AISongConsentResult {
        record("accept_terms")
        consentAccepted = true
        return AISongConsentResult(version: version, accepted: true, acceptedAt: Date())
    }

    func withdrawConsent(accountID: UUID) async throws {
        record("withdraw_consent")
        consentAccepted = false
    }

    func create(_ request: AISongCreateRequest, accountID: UUID) async throws -> AISongCreateResponse {
        record("create")
        if refuseCreateAsPlusRequired {
            refuseCreateAsPlusRequired = false
            freeRemaining = 0
            throw AISongError.server(code: AISongCode.plusRequired, message: "", httpStatus: 403)
        }
        let replayID = Self.jobID(for: request.requestID)
        if let existing = jobs.first(where: { $0.id == replayID }) ?? (activeJob?.id == replayID ? activeJob : nil) {
            return AISongCreateResponse(job: existing,
                                        upload: existing.status == .awaitingUpload ? Self.upload(for: existing, request) : nil)
        }
        let label: String
        let preset: String?
        let text: String?
        switch request.style {
        case .preset(let id):
            preset = id
            label = Self.presets.first { $0["id"] == id }?["label"] ?? id
            text = nil
        case .text(let words):
            preset = nil
            label = "Your own"
            text = words
        }
        let job = AISongJob(id: Self.jobID(for: request.requestID), rawStatus: "awaiting_upload", failure: nil,
                            provider: "fake", createdAt: Date(), finishedAt: nil,
                            style: AISongJobStyle(preset: preset, label: label, text: text),
                            instrumental: request.instrumental,
                            source: AISongJobSource(kind: "draft", id: request.sourceID, seconds: request.seconds),
                            versions: [])
        activeJob = job
        return AISongCreateResponse(job: job, upload: Self.upload(for: job, request))
    }

    private static func upload(for job: AISongJob, _ request: AISongCreateRequest) -> AISongUpload {
        AISongUpload(method: "PUT",
                     url: URL(string: "https://storage.invalid/ai-songs/\(job.id.uuidString.lowercased())/source.wav")!,
                     headers: ["Content-Type": request.format.contentType,
                               "Content-Length": String(request.bytes), "If-None-Match": "*"],
                     expiresAt: Date().addingTimeInterval(600))
    }

    /// The same request id always names the same job, as on the server.
    nonisolated static func jobID(for requestID: UUID) -> UUID {
        var bytes = requestID.uuid
        bytes.0 ^= 0x5a
        return UUID(uuid: bytes)
    }

    func upload(file: URL, to upload: AISongUpload) async throws -> Int {
        record("upload")
        guard FileManager.default.fileExists(atPath: file.path) else { return 400 }
        return uploadStatuses.isEmpty ? 200 : uploadStatuses.removeFirst()
    }

    func submit(_ jobID: UUID, accountID: UUID) async throws -> AISongJob {
        record("submit")
        guard var job = activeJob, job.id == jobID else {
            throw AISongError.server(code: AISongCode.notFound, message: "", httpStatus: 404)
        }
        job.rawStatus = "queued"
        if let free = freeRemaining, requiresPlus { freeRemaining = max(0, free - 1) }
        activeJob = job
        jobs.insert(job, at: 0)
        return job
    }

    func get(_ jobID: UUID, accountID: UUID) async throws -> AISongJob {
        record("get")
        guard let index = jobs.firstIndex(where: { $0.id == jobID }) else {
            throw AISongError.server(code: AISongCode.notFound, message: "", httpStatus: 404)
        }
        var job = jobs[index]
        if job.status.isActive {
            job.rawStatus = "generating"
            jobs[index] = job
        }
        if job.status == .ready {
            let tone = try toneFile()
            job.versions = job.versions.map { version in
                var copy = version
                if !copy.reported && copy.hasFile {
                    copy.url = tone
                    copy.urlExpiresAt = Date().addingTimeInterval(900)
                }
                return copy
            }
        }
        return job
    }

    func list(before: String?, limit: Int, accountID: UUID) async throws -> AISongPage {
        record("list")
        return AISongPage(jobs: before == nil ? jobs : [], next: nil)
    }

    func delete(_ jobID: UUID, accountID: UUID) async throws {
        record("delete")
        if let job = jobs.first(where: { $0.id == jobID }), job.status.isActive {
            throw AISongError.server(code: AISongCode.stillInProgress, message: "", httpStatus: 409)
        }
        jobs.removeAll { $0.id == jobID }
        if activeJob?.id == jobID { activeJob = nil }
    }

    func report(_ jobID: UUID, version: Int, reason: String, note: String?, accountID: UUID) async throws {
        record("report")
        guard let index = jobs.firstIndex(where: { $0.id == jobID }) else {
            throw AISongError.server(code: AISongCode.notFound, message: "", httpStatus: 404)
        }
        if reason != "other" {
            jobs[index].versions = jobs[index].versions.map { item in
                var copy = item
                if copy.n == version { copy.hideReported() }
                return copy
            }
        }
    }

    func download(_ url: URL, to destination: URL) async throws {
        record("download")
        try? FileManager.default.removeItem(at: destination)
        try FileManager.default.copyItem(at: url, to: destination)
    }

    private func toneFile() throws -> URL {
        if let toneURL, FileManager.default.fileExists(atPath: toneURL.path) { return toneURL }
        let url = FileManager.default.temporaryDirectory.appending(path: "ai-song-fake-version.wav")
        try Self.writeTone(to: url, seconds: 4, aac: false)
        toneURL = url
        return url
    }

    static func readyJob() -> AISongJob {
        AISongJob(id: UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")!, rawStatus: "ready", failure: nil,
                  provider: "suno", createdAt: Date().addingTimeInterval(-3600), finishedAt: Date().addingTimeInterval(-3400),
                  style: AISongJobStyle(preset: "lofi", label: "Lo-fi", text: nil), instrumental: true,
                  source: AISongJobSource(kind: "draft", id: nil, seconds: 42.5),
                  versions: [
                    AISongVersion(n: 1, contentType: "audio/wav", ext: "wav", bytes: 352_844, seconds: 4,
                                  reported: false, url: nil, urlExpiresAt: nil),
                    AISongVersion(n: 2, contentType: "audio/wav", ext: "wav", bytes: 352_844, seconds: 4,
                                  reported: false, url: nil, urlExpiresAt: nil),
                  ])
    }

    /// A ready Suno song with two embed versions, shaped like `get_response_ready_embed`
    /// (Appendix A) but with the backend fake's clip ids (`fake-embed`, 6.6).
    static func readyEmbedJob() -> AISongJob {
        func version(_ n: Int, clip: String, seconds: Double) -> AISongVersion {
            AISongVersion(n: n, contentType: "application/octet-stream", ext: "bin", bytes: nil, seconds: seconds,
                          reported: false, url: nil, urlExpiresAt: nil,
                          playback: .embed(SunoLinks.embedURL("https://suno.com/embed/\(clip)")),
                          clipID: clip, title: "HandStrudel AI song", style: "lo-fi, warm keys",
                          songURL: SunoLinks.songURL("https://suno.com/song/\(clip)"),
                          // No cover: UI tests never reach Suno's servers (the card shows its note).
                          coverImageURL: nil)
        }
        return AISongJob(id: UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")!, rawStatus: "ready",
                         failure: nil, provider: "suno", createdAt: Date().addingTimeInterval(-3600),
                         finishedAt: Date().addingTimeInterval(-3400),
                         style: AISongJobStyle(preset: "lofi", label: "Lo-fi", text: nil), instrumental: true,
                         source: AISongJobSource(kind: "draft", id: nil, seconds: 42.5),
                         versions: [
                            version(1, clip: "00000000-0000-4000-8000-00000000000a", seconds: 55.16),
                            version(2, clip: "00000000-0000-4000-8000-00000000000b", seconds: 137.12),
                         ])
    }

    /// A short sine tone, as WAV or as AAC in MPEG-4.
    nonisolated static func writeTone(to url: URL, seconds: Double, aac: Bool, sampleRate: Double = 44_100,
                          channels: AVAudioChannelCount = 2) throws {
        try? FileManager.default.removeItem(at: url)
        let settings: [String: Any] = aac
            ? [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: sampleRate, AVNumberOfChannelsKey: channels]
            : [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: sampleRate, AVNumberOfChannelsKey: channels,
               AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false,
               AVLinearPCMIsNonInterleaved: false]
        let file = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatFloat32,
                                   interleaved: false)
        let format = file.processingFormat
        let total = AVAudioFrameCount(seconds * sampleRate)
        let chunk: AVAudioFrameCount = 4096
        var written: AVAudioFrameCount = 0
        while written < total {
            let count = min(chunk, total - written)
            guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: count),
                  let channelData = buffer.floatChannelData else { throw AISongError.decoding }
            buffer.frameLength = count
            for frame in 0..<Int(count) {
                let t = Double(Int(written) + frame) / sampleRate
                let sample = Float(0.25 * sin(2 * Double.pi * 440 * t))
                for channel in 0..<Int(format.channelCount) { channelData[channel][frame] = sample }
            }
            try file.write(from: buffer)
            written += count
        }
    }
}
#endif
